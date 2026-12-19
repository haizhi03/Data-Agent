import type { ErDiagram, ErNeighborRequest, ErNeighbors, ErRelation, ErTable, ErTableRef } from '../../services/table.service';
import { relationFocusKey, splitFocusRelations } from './erDiagramFocus';
import { relationFromId, relationToId, tableId } from './erDiagramRelations';

export const ER_EXPANSION_BATCH_SIZE = 20;

export type ErExpansionRequest = ErNeighborRequest & { depth: 1 | 2 };
export type ErExpansionNotice = 'failed' | 'incomplete' | 'truncated' | 'no-neighbors' | 'already-added';

export interface ErExplorationGraph {
  origin: ErTableRef;
  tables: ReadonlyMap<string, ErTable>;
  relations: ReadonlyMap<string, ErRelation>;
  scope: ReadonlySet<string>;
  anchorId?: string;
}

export function newExploration(seed: ErTable): ErExplorationGraph {
  const id = tableId(seed);
  return { origin: seed, tables: new Map([[id, seed]]), relations: new Map(), scope: new Set([id]) };
}

export function mergeExplorationMetadata(graph: ErExplorationGraph, response: ErDiagram): ErExplorationGraph {
  const tables = new Map(graph.tables);
  const relations = new Map(graph.relations);
  for (const table of response.tables) {
    const id = tableId(table);
    const existing = tables.get(id);
    // A successful retry can repair key metadata without replacing healthy cards
    // or downgrading them after a later partial response.
    if (existing && (!existing.metadataIncomplete || table.metadataIncomplete)) continue;
    // The API marks external tables relative to the expanded card, not the subgraph's original seed.
    const external = (table.catalog ?? '') !== (graph.origin.catalog ?? '') || (table.schema ?? '') !== (graph.origin.schema ?? '');
    tables.set(id, !!table.external === external ? table : { ...table, external });
  }
  for (const relation of response.relations) {
    const key = relationFocusKey(relation);
    if (!relations.has(key)) relations.set(key, relation);
  }
  return { ...graph, tables, relations };
}

export function projectExploration(graph: ErExplorationGraph): ErDiagram {
  return {
    tables: [...graph.scope].flatMap((id) => {
      const table = graph.tables.get(id);
      return table ? [table] : [];
    }),
    relations: [...graph.relations.values()].filter((relation) =>
      graph.scope.has(relationFromId(relation)) && graph.scope.has(relationToId(relation))),
    truncated: false,
  };
}

export function explorationNeighbors(graph: Pick<ErExplorationGraph, 'tables' | 'relations'>, request: ErExpansionRequest) {
  const start = tableId(request.table);
  const seen = new Set([start]);
  const physical = [...graph.relations.values()].filter((relation) => relation.cardinality !== 'MANY_TO_MANY');
  let frontier = new Set([start]);
  for (let hop = 0; hop < request.depth && frontier.size > 0; hop += 1) {
    const next = new Set<string>();
    for (const relation of splitFocusRelations(physical, frontier).outside) {
      const from = relationFromId(relation);
      const to = relationToId(relation);
      const forward = frontier.has(from);
      if (request.direction === (forward ? 'incoming' : 'outgoing')) continue;
      const target = forward ? to : from;
      if (seen.has(target) || !graph.tables.has(target)) continue;
      seen.add(target);
      next.add(target);
    }
    frontier = next;
  }
  seen.delete(start);
  return [...seen];
}

export function prepareErExpansion(graph: ErExplorationGraph, request: ErExpansionRequest, response: ErNeighbors) {
  const merged = mergeExplorationMetadata(graph, response);
  // Only offer candidates verified by this request; previously loaded metadata stays available on the canvas.
  const neighbors = explorationNeighbors({
    tables: new Map(response.tables.map((table) => [tableId(table), table])),
    relations: new Map(response.relations.map((relation) => [relationFocusKey(relation), relation])),
  }, request);
  const candidates = neighbors.filter((id) => !graph.scope.has(id));
  const warning = response.truncated ? 'truncated' : response.metadataIncomplete ? 'incomplete' : null;
  return {
    graph: merged,
    candidates,
    confirm: candidates.length > ER_EXPANSION_BATCH_SIZE || (warning !== null && candidates.length > 0),
    notice: warning ?? (candidates.length ? null : neighbors.length ? 'already-added' : 'no-neighbors'),
  } as const;
}

export function includeExplorationTables(graph: ErExplorationGraph, ids: Iterable<string>, anchorId: string): ErExplorationGraph {
  const scope = new Set(graph.scope);
  for (const id of ids) {
    if (graph.tables.has(id)) scope.add(id);
  }
  return { ...graph, scope, anchorId };
}

export function removeExplorationTable(graph: ErExplorationGraph, id: string): ErExplorationGraph {
  if (!graph.scope.has(id)) return graph;
  const scope = new Set(graph.scope);
  scope.delete(id);
  return { ...graph, scope };
}
