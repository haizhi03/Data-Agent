import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { constraintService } from '../../services/constraint.service';
import type { ErDiagram, ErTable } from '../../services/table.service';
import {
  effectiveColumnMode,
  foreignKeyColumns,
  relationColumnKeys,
  resolveVisibleColumns,
  type ErColumnMode,
  type ErTableColumnMode,
} from './erDiagramColumns';
import { tableId } from './erDiagramRelations';

const CONSTRAINT_REQUESTS = 4;
const EMPTY_TABLES: ErTable[] = [];

type ForeignKeyLookup = {
  scope: ErDiagram | string;
  keys: Map<string, ReadonlySet<string> | null>;
};

export function useErDiagramColumns(
  diagram: ErDiagram | null, shown: ErDiagram | null, connectionId: number, explorationId?: string,
) {
  const [mode, setMode] = useState<ErColumnMode>('all');
  const [overrides, setOverrides] = useState<ReadonlyMap<string, ErColumnMode>>(new Map());
  const [lookup, setLookup] = useState<ForeignKeyLookup>();
  const latestLookup = useRef<ForeignKeyLookup>();
  const [retry, setRetry] = useState(0);
  const lookupScope = explorationId ?? diagram;
  const visibleTables = shown?.tables ?? EMPTY_TABLES;
  const compactTables = useMemo(() => visibleTables.filter((table) =>
    effectiveColumnMode(mode, overrides.get(tableId(table))) === 'compact'), [mode, overrides, visibleTables]);

  useEffect(() => {
    if (!lookupScope || compactTables.length === 0) return;
    const controller = new AbortController();
    const { signal } = controller;
    const keys = latestLookup.current?.scope === lookupScope
      ? new Map(latestLookup.current.keys)
      : new Map<string, ReadonlySet<string> | null>();
    const pending = compactTables.filter((table) => !keys.has(tableId(table)));
    let index = 0;
    // Load only when compact mode is used, without queuing an entire schema at once.
    const loadConstraints = async () => {
      while (!signal.aborted && index < pending.length) {
        const table = pending[index++];
        let columns: ReadonlySet<string> | null = null;
        try {
          const constraints = await constraintService.listConstraints(
            String(connectionId), table.name, table.catalog ?? undefined, table.schema ?? undefined, signal,
          );
          columns = foreignKeyColumns(constraints);
        } catch {
          // Keep the full field list if constraint metadata is unavailable.
        }
        if (signal.aborted) return;
        keys.set(tableId(table), columns);
        const result = { scope: lookupScope, keys: new Map(keys) };
        latestLookup.current = result;
        setLookup(result);
      }
    };
    for (let worker = 0; worker < Math.min(pending.length, CONSTRAINT_REQUESTS); worker += 1) {
      void loadConstraints();
    }
    return () => controller.abort();
  }, [compactTables, connectionId, lookupScope, retry]);

  // A transient filter or folded junction must not remove already-known relationship columns.
  const linked = useMemo(() => relationColumnKeys(diagram?.relations), [diagram]);
  const keys = lookup?.scope === lookupScope ? lookup?.keys : undefined;
  const displays = useMemo(() => new Map(visibleTables.map((table) => {
    const id = tableId(table);
    return [id, resolveVisibleColumns(table, effectiveColumnMode(mode, overrides.get(id)), linked, keys?.get(id))];
  })), [keys, linked, mode, overrides, visibleTables]);

  const setTableMode = useCallback((id: string, value: ErTableColumnMode) => {
    setOverrides((current) => {
      const next = new Map(current);
      if (value === 'inherit') next.delete(id);
      else next.set(id, value);
      return next;
    });
  }, []);
  const retryConstraints = () => {
    if (!lookupScope || latestLookup.current?.scope !== lookupScope) return;
    const keys = new Map([...latestLookup.current.keys].filter(([, value]) => value !== null));
    const next = { scope: lookupScope, keys };
    latestLookup.current = next;
    setLookup(next);
    setRetry((current) => current + 1);
  };

  return {
    mode,
    setMode,
    overrides,
    setTableMode,
    displays,
    pending: compactTables.some((table) => !keys?.has(tableId(table))),
    unavailable: compactTables.filter((table) => keys?.get(tableId(table)) === null).length,
    retryConstraints,
  };
}
