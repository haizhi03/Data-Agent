import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { tableService, type ErNeighbors, type ErTable, type ErTableRef } from '../../services/table.service';
import {
  ER_EXPANSION_BATCH_SIZE,
  includeExplorationTables,
  mergeExplorationMetadata,
  newExploration,
  prepareErExpansion,
  projectExploration,
  removeExplorationTable,
  type ErExpansionNotice,
  type ErExpansionRequest,
  type ErExplorationGraph,
} from './erDiagramExploration';
import { tableId } from './erDiagramRelations';

interface ExpansionBatch {
  request: ErExpansionRequest;
  response: ErNeighbors;
  candidates: ErTable[];
}

export function useErDiagramExploration(connectionId: number, seed: ErTableRef | undefined, onAdded: () => void) {
  const [graph, setGraph] = useState<ErExplorationGraph | null>(null);
  const [loading, setLoading] = useState(!!seed);
  const [failed, setFailed] = useState(false);
  const [initialRetry, setInitialRetry] = useState(0);
  const [expanding, setExpanding] = useState(false);
  const [notice, setNotice] = useState<ErExpansionNotice | null>(null);
  const [batch, setBatch] = useState<ExpansionBatch | null>(null);
  const [dirty, setDirty] = useState(false);
  const markDirty = useCallback(() => setDirty(true), []);
  const inFlight = useRef<AbortController>();
  const lastRequest = useRef<ErExpansionRequest>();
  const { catalog, schema, name } = seed ?? {};

  useEffect(() => {
    if (!name) return;
    const controller = new AbortController();
    inFlight.current = controller;
    setLoading(true);
    setFailed(false);
    setNotice(null);
    tableService.loadErNeighbors(connectionId, {
      table: { catalog, schema, name }, depth: 0, direction: 'both',
    }, controller.signal).then((response) => {
      if (controller.signal.aborted) return;
      const { tables, metadataIncomplete } = response;
      if (tables.length !== 1) throw new Error('Expected exactly one ER exploration seed');
      const table = metadataIncomplete ? { ...tables[0], metadataIncomplete: true } : tables[0];
      setGraph((current) => current && tableId(current.origin) === tableId(table)
        ? mergeExplorationMetadata(current, { ...response, tables: [table] })
        : newExploration(table));
      setNotice(metadataIncomplete ? 'incomplete' : null);
    }).catch(() => {
      if (!controller.signal.aborted) setFailed(true);
    }).finally(() => {
      if (controller.signal.aborted) return;
      inFlight.current = undefined;
      setLoading(false);
    });
    return () => {
      inFlight.current?.abort();
      inFlight.current = undefined;
    };
  }, [catalog, connectionId, initialRetry, name, schema]);

  const commitExpansion = useCallback((request: ErExpansionRequest, response: ErNeighbors, ids: string[]) => {
    setGraph((current) => current && includeExplorationTables(
      mergeExplorationMetadata(current, response), ids, tableId(request.table),
    ));
    if (ids.length > 0) {
      markDirty();
      onAdded();
    }
  }, [markDirty, onAdded]);

  const expand = useCallback(async (request: ErExpansionRequest) => {
    if (!graph?.scope.has(tableId(request.table)) || inFlight.current || batch) return;
    const controller = new AbortController();
    inFlight.current = controller;
    lastRequest.current = request;
    setExpanding(true);
    setNotice(null);
    try {
      const response = await tableService.loadErNeighbors(connectionId, request, controller.signal);
      if (controller.signal.aborted) return;
      const prepared = prepareErExpansion(graph, request, response);
      setNotice(prepared.notice);
      if (prepared.confirm) {
        setBatch({
          request, response,
          candidates: prepared.candidates.flatMap((id) => {
            const table = prepared.graph.tables.get(id);
            return table ? [table] : [];
          }),
        });
      } else if (!response.truncated && !response.metadataIncomplete) {
        commitExpansion(request, response, prepared.candidates);
      }
    } catch {
      if (!controller.signal.aborted) setNotice('failed');
    } finally {
      if (!controller.signal.aborted) {
        inFlight.current = undefined;
        setExpanding(false);
      }
    }
  }, [batch, commitExpansion, connectionId, graph]);

  const applyBatch = useCallback((ids: ReadonlySet<string>) => {
    if (!batch) return;
    const chosen = batch.candidates.map(tableId).filter((id) => ids.has(id)).slice(0, ER_EXPANSION_BATCH_SIZE);
    if (chosen.length === 0) return;
    commitExpansion(batch.request, batch.response, chosen);
    const added = new Set(chosen);
    const remaining = batch.candidates.filter((table) => !added.has(tableId(table)));
    setBatch(remaining.length ? { ...batch, candidates: remaining } : null);
  }, [batch, commitExpansion]);

  const remove = useCallback((table: ErTableRef) => {
    if (!graph?.scope.has(tableId(table)) || inFlight.current || batch) return false;
    const id = tableId(table);
    setGraph((current) => current && removeExplorationTable(current, id));
    setNotice(null);
    markDirty();
    return true;
  }, [batch, graph, markDirty]);

  const diagram = useMemo(() => graph && projectExploration(graph), [graph]);

  return {
    diagram, anchorId: graph?.anchorId, loading, failed, expanding, notice, dirty, markDirty, batch, expand, remove, applyBatch,
    closeBatch: () => setBatch(null),
    retryInitial: () => setInitialRetry((current) => current + 1),
    retryExpansion: () => {
      if (lastRequest.current) void expand(lastRequest.current);
      else setInitialRetry((current) => current + 1);
    },
  };
}
