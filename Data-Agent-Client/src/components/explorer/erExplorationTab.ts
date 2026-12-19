import type { Tab } from '../../store/tabStore';
import type { ConsoleTabMetadata, ErDiagramTabMetadata, ErExplorationSeed } from '../../types/tab';

type ErExplorationConnection = Pick<ConsoleTabMetadata, 'connectionId' | 'connectionName' | 'dbType'>;

let fallbackExplorationId = 0;

/** Create a fresh ER tab for this table, using its scope rather than the source tab's scope. */
export function createErExplorationTab(
  { connectionId, connectionName, dbType }: ErExplorationConnection,
  seed: ErExplorationSeed,
) {
  const id = globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${++fallbackExplorationId}`;
  const catalog = seed.catalog || null;
  const schema = seed.schema || null;
  const metadata = {
    connectionId,
    connectionName,
    dbType,
    databaseName: catalog ?? schema,
    schemaName: schema,
    catalog,
    schema,
    exploration: { id, seed: { catalog, schema, name: seed.name } },
  } satisfies ErDiagramTabMetadata;

  return {
    id: `er-exploration-${id}`,
    name: `ER ${seed.name}`,
    type: 'er',
    content: '',
    metadata,
  } satisfies Omit<Tab, 'active'>;
}
