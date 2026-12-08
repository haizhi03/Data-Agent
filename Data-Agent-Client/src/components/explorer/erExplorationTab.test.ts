import { describe, expect, it, vi } from 'vitest';
import { createErExplorationTab } from './erExplorationTab';

const source = {
  connectionId: 7,
  connectionName: 'Production',
  dbType: 'dm',
  databaseName: 'source_db',
  schemaName: 'source_schema',
  catalog: 'source_db',
  schema: 'source_schema',
};

describe('createErExplorationTab', () => {
  it('keeps the connection and uses the selected table scope instead of the source scope', () => {
    const seed = { catalog: 'target_db', schema: 'target_schema', name: 'Order.Line' };
    const tab = createErExplorationTab(source, seed);

    expect(tab).toMatchObject({
      name: 'ER Order.Line',
      type: 'er',
      content: '',
      metadata: {
        connectionId: source.connectionId,
        connectionName: source.connectionName,
        dbType: source.dbType,
        databaseName: seed.catalog,
        schemaName: seed.schema,
        catalog: seed.catalog,
        schema: seed.schema,
        exploration: { seed },
      },
    });
  });

  it.each([
    { catalog: 'inventory', schema: null, databaseName: 'inventory' },
    { catalog: null, schema: 'SALES', databaseName: 'SALES' },
  ])('preserves a missing qualifier without inheriting it from the source', ({ catalog, schema, databaseName }) => {
    const tab = createErExplorationTab(source, { catalog, schema, name: 'orders' });

    expect(tab.metadata).toMatchObject({
      catalog,
      schema,
      databaseName,
      schemaName: schema,
      exploration: { seed: { catalog, schema, name: 'orders' } },
    });
  });

  it('creates independent tabs when the same seed is opened twice', () => {
    const seed = { catalog: 'inventory', name: 'orders' };
    const first = createErExplorationTab(source, seed);
    const second = createErExplorationTab(source, seed);

    expect(first.id).not.toBe(second.id);
    expect(first.metadata.exploration.id).not.toBe(second.metadata.exploration.id);
    expect(first.metadata.exploration.seed).toEqual(second.metadata.exploration.seed);
  });

  it('still generates distinct IDs without randomUUID on non-secure origins', () => {
    vi.stubGlobal('crypto', {});
    const now = vi.spyOn(Date, 'now').mockReturnValue(123);
    try {
      const seed = { schema: 'SALES', name: 'orders' };
      expect(createErExplorationTab(source, seed).id).not.toBe(createErExplorationTab(source, seed).id);
    } finally {
      now.mockRestore();
      vi.unstubAllGlobals();
    }
  });
});
