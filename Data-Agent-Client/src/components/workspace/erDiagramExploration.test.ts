import { describe, expect, it } from 'vitest';
import type { ErNeighbors, ErRelation, ErTable } from '../../services/table.service';
import {
  ER_EXPANSION_BATCH_SIZE,
  explorationNeighbors,
  includeExplorationTables,
  mergeExplorationMetadata,
  newExploration,
  prepareErExpansion,
  projectExploration,
  removeExplorationTable,
  type ErExpansionRequest,
} from './erDiagramExploration';
import { reconcileExplorationNodes } from './erDiagramExplorationLayout';
import { CARD_WIDTH } from './erDiagramLayout';
import { filterTablesByIds, tableId } from './erDiagramRelations';

function table(name: string, schema = 'shop', catalog = 'erp'): ErTable {
  return {
    name, schema, catalog, comment: '', external: schema !== 'shop' || catalog !== 'erp',
    columns: [{ name: 'id', primaryKey: true, typeName: 'int', comment: '' }],
  };
}

function relation(from: ErTable, to: ErTable, name = 'fk', columns = ['id']): ErRelation {
  return {
    name, fromCatalog: from.catalog, fromSchema: from.schema, fromTable: from.name,
    fromColumns: columns, fromColumn: columns[0], toCatalog: to.catalog, toSchema: to.schema,
    toTable: to.name, toColumns: columns, toColumn: columns[0], cardinality: 'ONE_TO_MANY',
  };
}

function response(tables: ErTable[], relations: ErRelation[], warnings: Partial<ErNeighbors> = {}): ErNeighbors {
  return { tables, relations, truncated: false, metadataIncomplete: false, ...warnings };
}

const orders = table('orders');
const items = table('items');
const payments = table('payments');
const shopUsers = table('users');
const accountUsers = table('users', 'accounts');

describe('ER business subgraph', () => {
  it('repairs partial table metadata on retry without losing scope or downgrading healthy tables', () => {
    const partial = { ...orders, columns: [], metadataIncomplete: true };
    const graph = includeExplorationTables(
      mergeExplorationMetadata(newExploration(partial), response([items], [relation(items, orders)])),
      [tableId(items)], tableId(orders),
    );
    const repaired = mergeExplorationMetadata(graph, response([orders], []));
    expect(repaired.tables.get(tableId(orders))).toBe(orders);
    expect(repaired.scope).toBe(graph.scope);
    expect(repaired.relations).toEqual(graph.relations);
    expect(repaired.anchorId).toBe(graph.anchorId);
    const degraded = mergeExplorationMetadata(repaired, response([partial], [], { metadataIncomplete: true }));
    expect(degraded.tables.get(tableId(orders))).toBe(orders);
  });

  it('starts from the exact table and walks real directed foreign keys across scopes', () => {
    const graph = newExploration(orders);
    expect(projectExploration(graph).tables).toEqual([orders]);
    const edges = [
      relation(items, orders), relation(orders, shopUsers), relation(shopUsers, accountUsers),
      relation(payments, items), relation(orders, orders),
      { ...relation(orders, payments), cardinality: 'MANY_TO_MANY' as const, viaTable: 'items' },
    ];
    const merged = mergeExplorationMetadata(graph, response([orders, items, payments, shopUsers, accountUsers], edges));
    const neighbors = (direction: ErExpansionRequest['direction'], depth: 1 | 2) =>
      explorationNeighbors(merged, { table: orders, direction, depth });
    expect(neighbors('both', 1)).toEqual([tableId(items), tableId(shopUsers)]);
    expect(neighbors('incoming', 2)).toEqual([tableId(items), tableId(payments)]);
    expect(neighbors('outgoing', 2)).toEqual([tableId(shopUsers), tableId(accountUsers)]);
    expect(new Set(neighbors('both', 2))).toEqual(new Set([items, shopUsers, payments, accountUsers].map(tableId)));
    expect(projectExploration(merged).tables).toEqual([orders]);
  });

  it('adds tables and ordered composite relationships only once without merging cross-Schema names', () => {
    const composite = relation(orders, shopUsers, 'fk_users', ['tenant_id', 'user_id']);
    const parallel = relation(orders, shopUsers, 'fk_users_other', ['tenant_id', 'user_id']);
    const sameNameElsewhere = relation(orders, accountUsers, 'fk_users', ['tenant_id', 'user_id']);
    const payload = response([orders, shopUsers, accountUsers], [composite, parallel, sameNameElsewhere]);
    const request = { table: orders, direction: 'both', depth: 1 } as const;
    const first = prepareErExpansion(newExploration(orders), request, payload);
    const graph = includeExplorationTables(first.graph, first.candidates, tableId(orders));
    const repeated = prepareErExpansion(graph, request, payload);
    expect(repeated.candidates).toEqual([]);
    expect(repeated.notice).toBe('already-added');
    expect(projectExploration(repeated.graph).relations).toEqual([composite, parallel, sameNameElsewhere]);
    const removed = removeExplorationTable(repeated.graph, tableId(shopUsers));
    expect(projectExploration(removed).tables).toEqual([orders, accountUsers]);
    expect(projectExploration(removed).relations).toEqual([sameNameElsewhere]);
    expect(removed.tables.has(tableId(shopUsers))).toBe(true);
    expect(prepareErExpansion(removed, request, payload).candidates).toEqual([tableId(shopUsers)]);
    const nowUnavailable = prepareErExpansion(removed, request,
      response([orders, accountUsers], [sameNameElsewhere], { metadataIncomplete: true }));
    expect(nowUnavailable.candidates).toEqual([]);
    expect(nowUnavailable.notice).toBe('incomplete');
  });

  it('keeps external badges relative to the original subgraph, even when expanding an external card', () => {
    const graph = mergeExplorationMetadata(newExploration(orders), response([orders, accountUsers], [relation(orders, accountUsers)]));
    const fromExternal = mergeExplorationMetadata(graph, response(
      [{ ...accountUsers, external: false }, { ...shopUsers, external: true }, { ...table('roles', 'accounts'), external: false }],
      [],
    ));
    expect(fromExternal.tables.get(tableId(accountUsers))?.external).toBe(true);
    expect(fromExternal.tables.get(tableId(shopUsers))?.external).toBe(false);
    expect(fromExternal.tables.get(tableId(table('roles', 'accounts')))?.external).toBe(true);
  });

  it('keeps expansion candidates separate from scope until chosen and distinguishes incomplete from empty', () => {
    const graph = newExploration(orders);
    const request = { table: orders, direction: 'both', depth: 1 } as const;
    expect(prepareErExpansion(graph, request, response([orders], [])).notice).toBe('no-neighbors');
    const partial = prepareErExpansion(graph, request, response([orders], [], { metadataIncomplete: true }));
    expect(partial.notice).toBe('incomplete');
    expect(partial.candidates).toEqual([]);
    expect(projectExploration(graph).tables).toEqual([orders]);
    const candidateTables = Array.from({ length: ER_EXPANSION_BATCH_SIZE + 1 }, (_, index) => table(`child_${index}`));
    const batch = prepareErExpansion(graph, request,
      response([orders, ...candidateTables], candidateTables.map((child) => relation(child, orders))));
    expect(batch.confirm).toBe(true);
    expect(batch.candidates).toHaveLength(ER_EXPANSION_BATCH_SIZE + 1);
    const chosen = includeExplorationTables(batch.graph, batch.candidates.slice(0, 3), tableId(orders));
    expect(projectExploration(chosen).tables).toEqual([orders, ...candidateTables.slice(0, 3)]);
    expect(projectExploration(chosen).relations).toHaveLength(3);
    const capped = prepareErExpansion(graph, request, response([orders, items], [relation(items, orders)], { truncated: true }));
    expect(capped).toMatchObject({ notice: 'truncated', confirm: true, candidates: [tableId(items)] });
  });

  it('places only new cards and keeps the full scope and manual positions across a temporary filter', () => {
    const seed = reconcileExplorationNodes([], [orders], new Map(), new Set())[0];
    const manual = { ...seed, position: { x: -40, y: 145 }, selected: true };
    const firstAddition = reconcileExplorationNodes([manual], [orders, items], new Map(), new Set(), tableId(orders));
    expect(firstAddition[0]).toBe(manual);
    expect(firstAddition[1].position.x).toBeGreaterThanOrEqual(manual.position.x + CARD_WIDTH);
    const grown = reconcileExplorationNodes(firstAddition, [orders, items, payments], new Map(), new Set(), tableId(orders));
    expect(grown[0]).toBe(manual);
    expect(grown[1]).toBe(firstAddition[1]);
    expect(grown[2].position).not.toEqual(grown[1].position);
    const full = response([orders, items, payments], []);
    expect(filterTablesByIds(full, new Set([tableId(items)])).tables).toEqual([items]);
    expect(reconcileExplorationNodes(grown, full.tables, new Map(), new Set())).toBe(grown);
    expect(reconcileExplorationNodes(grown, [orders, payments], new Map(), new Set())).toEqual([manual, grown[2]]);
  });
});
