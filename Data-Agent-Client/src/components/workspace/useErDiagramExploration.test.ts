// @vitest-environment jsdom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { tableService, type ErNeighbors, type ErTable } from '../../services/table.service';
import { useErDiagramExploration } from './useErDiagramExploration';
import { tableId } from './erDiagramRelations';
import { resolveVisibleColumns } from './erDiagramColumns';

vi.mock('../../services/table.service', () => ({ tableService: { loadErNeighbors: vi.fn() } }));

const seed = { catalog: 'shop', schema: null, name: 'orders' };
const healthy: ErTable = { ...seed, comment: '', columns: [
  { name: 'id', typeName: 'int', comment: '', primaryKey: true },
  { name: 'notes', typeName: 'text', comment: '', primaryKey: false },
] };
const partial: ErTable = { ...healthy, metadataIncomplete: true,
  columns: healthy.columns.map((column) => ({ ...column, primaryKey: false })) };
const child: ErTable = { ...healthy, name: 'items' };
function response(tables: ErTable[], metadataIncomplete = false): ErNeighbors {
  return { tables, relations: [], truncated: false, metadataIncomplete };
}

describe('ER exploration metadata recovery', () => {
  let root: Root;
  let state: ReturnType<typeof useErDiagramExploration>;
  const onAdded = vi.fn();
  function Harness() {
    state = useErDiagramExploration(1, seed, onAdded);
    return null;
  }
  beforeEach(() => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
    vi.clearAllMocks();
    root = createRoot(document.createElement('div'));
  });
  afterEach(async () => { await act(async () => root.unmount()); });
  const mount = async () => { await act(async () => root.render(createElement(Harness))); };

  it('shows an initial incomplete warning and retries before any expansion', async () => {
    vi.mocked(tableService.loadErNeighbors).mockResolvedValueOnce(response([partial], true))
      .mockResolvedValueOnce(response([healthy]));
    await mount();
    expect(state!.loading).toBe(false);
    expect(state!.failed).toBe(false);
    expect(state!.notice).toBe('incomplete');
    const table = state!.diagram!.tables[0];
    expect(resolveVisibleColumns(table, 'compact', new Set(), new Set()).hiddenCount).toBe(0);
    await act(async () => state!.retryExpansion());
    expect(tableService.loadErNeighbors).toHaveBeenCalledTimes(2);
    expect(vi.mocked(tableService.loadErNeighbors).mock.calls[1][1].depth).toBe(0);
    expect(state!.notice).toBeNull();
    expect(state!.diagram!.tables[0].columns[0].primaryKey).toBe(true);
    expect(onAdded).not.toHaveBeenCalled();
  });

  it('keeps the expanded graph when retrying its incomplete seed', async () => {
    const relation = {
      name: 'fk_items', fromCatalog: 'shop', fromTable: 'items', fromColumn: 'id', fromColumns: ['id'],
      toCatalog: 'shop', toTable: 'orders', toColumn: 'id', toColumns: ['id'], cardinality: 'ONE_TO_MANY' as const,
    };
    vi.mocked(tableService.loadErNeighbors).mockResolvedValueOnce(response([partial], true))
      .mockResolvedValueOnce({ ...response([partial, child], true), relations: [relation] })
      .mockResolvedValueOnce(response([healthy]));
    await mount();
    await act(async () => state!.expand({ table: seed, direction: 'both', depth: 1 }));
    expect(state!.batch).not.toBeNull();
    await act(async () => state!.applyBatch(new Set([tableId(child)])));
    const anchor = state!.anchorId;
    await act(async () => state!.retryInitial());
    expect(state!.diagram!.tables.map(tableId)).toEqual([tableId(healthy), tableId(child)]);
    expect(state!.diagram!.relations).toEqual([relation]);
    expect(state!.anchorId).toBe(anchor);
    expect(state!.dirty).toBe(true);
    expect(state!.diagram!.tables[0].columns[0].primaryKey).toBe(true);
    expect(state!.notice).toBeNull();
    expect(onAdded).toHaveBeenCalledTimes(1);
  });
});

