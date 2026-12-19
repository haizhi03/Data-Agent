import { describe, expect, it } from 'vitest';
import type { ConstraintMetadata } from '../../services/constraint.service';
import type { ErRelation, ErTable } from '../../services/table.service';
import { effectiveColumnMode, foreignKeyColumns, relationColumnKeys, resolveVisibleColumns } from './erDiagramColumns';
import { buildDiagramEdges, columnHandleId, overflowHandleId } from './erDiagramEdges';
import { cardHeight, layoutDiagram, toNodeId, visibleColumns } from './erDiagramLayout';
import { applyColumnDisplays, toFlowNodes } from './erDiagramNodes';
import { columnKey, tableId } from './erDiagramRelations';

function table(name: string, names: string[], schema = 'shop'): ErTable {
  return {
    name,
    schema,
    comment: '',
    columns: names.map((column) => ({ name: column, typeName: 'int', comment: '', primaryKey: column === 'id' })),
  };
}

function constraint(type: string, columns: string[]): ConstraintMetadata {
  return {
    type, columns, name: type, tableName: 'orders', enabled: true,
    referencedSchema: null, referencedTable: 'users', referencedColumns: [], checkExpression: null,
  };
}

const relation: ErRelation = {
  name: 'fk_account',
  fromSchema: 'shop',
  fromTable: 'orders',
  fromColumn: 'account_id',
  fromColumns: ['account_id', 'tenant_id'],
  toSchema: 'accounts',
  toTable: 'users',
  toColumn: 'code',
  toColumns: ['code', 'tenant'],
  cardinality: 'ONE_TO_MANY',
};

describe('ER diagram column modes', () => {
  it('uses the table override before the global mode and inherits when it is cleared', () => {
    expect(effectiveColumnMode('all')).toBe('all');
    expect(effectiveColumnMode('compact')).toBe('compact');
    expect(effectiveColumnMode('compact', 'all')).toBe('all');
    expect(effectiveColumnMode('all', 'compact')).toBe('compact');
  });

  it('keeps PKs, both kinds of FK metadata, and all known composite relation columns', () => {
    const orders = table('orders', ['notes', 'id', 'tenant_id', 'account_id', 'address_id', 'address_country', 'other_id', 'status']);
    const users = table('users', ['code', 'tenant', 'name'], 'accounts');
    const sameName = table('users', ['code', 'tenant', 'name'], 'shop');
    const linked = relationColumnKeys([relation]);
    const keys = foreignKeyColumns([
      constraint('FOREIGN KEY', ['address_id', 'address_country']),
      constraint('R', ['other_id']),
      constraint('U', ['notes']),
    ]);
    const compact = resolveVisibleColumns(orders, 'compact', linked, keys);
    expect(compact.columns.map(({ name }) => name)).toEqual([
      'id', 'tenant_id', 'account_id', 'address_id', 'address_country', 'other_id',
    ]);
    expect(compact.hiddenCount).toBe(2);
    expect(orders.columns).toHaveLength(8);
    expect(resolveVisibleColumns(users, 'compact', linked, new Set()).columns.map(({ name }) => name)).toEqual(['code', 'tenant']);
    expect(resolveVisibleColumns(sameName, 'compact', linked, new Set()).columns).toEqual([]);
    expect(resolveVisibleColumns(orders, 'all', linked, keys).columns).toBe(orders.columns);
  });

  it('distinguishes no key fields from pending or unavailable constraints', () => {
    const logs = table('logs', ['message', 'time']);
    const linked = new Set<string>();
    expect(resolveVisibleColumns(logs, 'compact', linked, new Set())).toEqual({ columns: [], hiddenCount: 2 });
    expect(resolveVisibleColumns(logs, 'compact', linked)).toEqual({ columns: logs.columns, hiddenCount: 0 });
    expect(resolveVisibleColumns(logs, 'compact', linked, null)).toEqual({ columns: logs.columns, hiddenCount: 0 });
    expect(foreignKeyColumns([constraint('R', [])])).toBeNull();
    expect(foreignKeyColumns([{ ...constraint('FOREIGN KEY', ['tenant']), referencedColumns: ['tenant', 'id'] }])).toBeNull();
    expect(resolveVisibleColumns(table('empty', []), 'compact', linked, new Set())).toEqual({ columns: [], hiddenCount: 0 });
    expect(cardHeight(0, false, 2)).toBe(cardHeight(0));
  });

  it('uses the eligible row order for anchors and preserves the existing overflow strategy', () => {
    const orders = table('orders', ['notes', 'account_id', 'tenant_id']);
    const users = table('users', [
      ...Array.from({ length: 12 }, (_, index) => `auth_${index}`), 'code', 'tenant', 'name',
    ], 'accounts');
    const linked = relationColumnKeys([relation]);
    const source = resolveVisibleColumns(orders, 'compact', linked, new Set());
    const target = resolveVisibleColumns(users, 'compact', linked,
      new Set(users.columns.slice(0, 12).map(({ name }) => name)));
    const nodes = [orders, users].map((model, index) => ({
      id: toNodeId(tableId(model)),
      tableKey: tableId(model),
      position: { x: index * 400, y: 0 },
      columns: (index ? target : source).columns,
      expanded: false,
    }));
    const otherLinked = new Set(users.columns.slice(0, 12).map(({ name }) => columnKey(tableId(users), name)));
    const edges = buildDiagramEdges(nodes, [relation], null, true, otherLinked);
    expect(edges[0].sourceHandle).toBe(columnHandleId('source', 'right', 'account_id'));
    expect(edges[0].targetHandle).toBe(overflowHandleId('target', 'left'));
    nodes[1].expanded = true;
    expect(buildDiagramEdges(nodes, [relation], null, true, otherLinked)[0].targetHandle)
      .toBe(columnHandleId('target', 'left', 'code'));
    expect(visibleColumns(target.columns, linked, new Set(), tableId(users), true).map(({ name }) => name)).not.toContain('name');
  });

  it('keeps every field when primary-key metadata is incomplete', () => {
    const model = { ...table('orders', ['order_key', 'notes']), metadataIncomplete: true };
    expect(resolveVisibleColumns(model, 'compact', new Set(), new Set()))
      .toEqual({ columns: model.columns, hiddenCount: 0 });
    expect(resolveVisibleColumns({ ...model, metadataIncomplete: false }, 'compact', new Set(), new Set()))
      .toEqual({ columns: [], hiddenCount: 2 });
  });

  it('keeps stacked cards separate when several grow in the same mode change', () => {
    const tables = ['first', 'second', 'third'].map((name) => table(name, ['id', 'a', 'b', 'c', 'd']));
    const compact = new Map(tables.map((model) => [
      tableId(model), resolveVisibleColumns(model, 'compact', new Set(), new Set()),
    ]));
    const full = new Map(tables.map((model) => [tableId(model), resolveVisibleColumns(model, 'all', new Set())]));
    const height = cardHeight(1, false, 4);
    const points = tables.map((model, index) => ({
      id: toNodeId(tableId(model)), x: 0, y: index * (height + 2), width: 260, height,
    }));
    const nodes = toFlowNodes(tables, points, [], new Set([points[1].id]), compact);
    const shifted = applyColumnDisplays(nodes, full);

    expect(shifted[0].position).toEqual(nodes[0].position);
    for (let index = 1; index < shifted.length; index += 1) {
      expect(shifted[index].position.y).toBeGreaterThanOrEqual(
        shifted[index - 1].position.y + shifted[index - 1].height!,
      );
    }
    expect(shifted[1].selected).toBe(true);
    expect(shifted.every((node) => node.position.x === 0)).toBe(true);
    expect(applyColumnDisplays(shifted, full)).toBe(shifted);

    const shrunk = applyColumnDisplays(shifted, compact);
    expect(shrunk.map(({ position }) => position)).toEqual(shifted.map(({ position }) => position));
  });

  it('lays out compact heights and applies mode changes locally without losing node state', async () => {
    const orders = table('orders', ['id', 'account_id', 'tenant_id', 'notes', 'status']);
    const users = table('users', ['code', 'tenant', 'name'], 'accounts');
    const linked = relationColumnKeys([relation]);
    const displays = new Map([orders, users].map((model) => [
      tableId(model), resolveVisibleColumns(model, 'compact', linked, new Set()),
    ]));
    const points = await layoutDiagram([orders, users], [relation], new Set(), displays);
    expect(points.map(({ height }) => height)).toEqual([cardHeight(3, false, 2), cardHeight(2, false, 1)]);
    const nodes = toFlowNodes([orders, users], points, [], new Set([points[0].id]), displays);
    const full = new Map([[tableId(orders), resolveVisibleColumns(orders, 'all', linked)]]);
    const updated = applyColumnDisplays(nodes, full);
    expect(updated.map(({ position }) => position)).toEqual(nodes.map(({ position }) => position));
    expect(updated[0]).toMatchObject({ height: cardHeight(5), selected: true, data: { table: orders, expanded: false } });
    expect(updated[1]).toBe(nodes[1]);
    expect(applyColumnDisplays(updated, full)).toBe(updated);

    nodes[1] = { ...nodes[1], position: { x: nodes[0].position.x + 25, y: nodes[0].position.y + nodes[0].height! + 1 } };
    const distant = { ...nodes[1], id: 'distant', position: { ...nodes[1].position, y: nodes[1].position.y + 600 } };
    const shifted = applyColumnDisplays([...nodes, distant], full);
    expect(shifted[0].position).toEqual(nodes[0].position);
    expect(shifted[1].position.y).toBeGreaterThanOrEqual(shifted[0].position.y + shifted[0].height!);
    expect(shifted[2]).toBe(distant);
  });
});
