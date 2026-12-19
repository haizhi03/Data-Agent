import type { ConstraintMetadata } from '../../services/constraint.service';
import type { ErColumn, ErRelation, ErTable } from '../../services/table.service';
import { columnKey, relationFromId, relationToId, sideColumns, tableId } from './erDiagramRelations';

export type ErColumnMode = 'all' | 'compact';
export type ErTableColumnMode = ErColumnMode | 'inherit';

export interface ErColumnDisplay {
  columns: ErColumn[];
  hiddenCount: number;
}

export function effectiveColumnMode(global: ErColumnMode, override?: ErColumnMode): ErColumnMode {
  return override ?? global;
}

export function relationColumnKeys(relations: ErRelation[] = []) {
  const keys = new Set<string>();
  for (const relation of relations) {
    for (const column of sideColumns(relation, 'from')) keys.add(columnKey(relationFromId(relation), column));
    for (const column of sideColumns(relation, 'to')) keys.add(columnKey(relationToId(relation), column));
  }
  return keys;
}

export function foreignKeyColumns(constraints: ConstraintMetadata[]): ReadonlySet<string> | null {
  // MySQL exposes the full label; DM exposes the dictionary's R code.
  const foreignKeys = constraints.filter((constraint) => constraint.type === 'FOREIGN KEY' || constraint.type === 'R');
  if (foreignKeys.some(({ columns, referencedColumns }) => !columns?.length
    || (referencedColumns?.length ?? 0) > columns.length)) return null;
  return new Set(foreignKeys.flatMap((constraint) => constraint.columns));
}

export function resolveVisibleColumns(
  table: ErTable,
  mode: ErColumnMode,
  linked: ReadonlySet<string>,
  foreignKeys?: ReadonlySet<string> | null,
): ErColumnDisplay {
  // An empty set is verified metadata; missing metadata must not hide a possible FK.
  if (mode === 'all' || table.metadataIncomplete || !foreignKeys) return { columns: table.columns, hiddenCount: 0 };
  const id = tableId(table);
  const columns = table.columns.filter((column) =>
    column.primaryKey || foreignKeys.has(column.name) || linked.has(columnKey(id, column.name)));
  const hiddenCount = table.columns.length - columns.length;
  return { columns: hiddenCount ? columns : table.columns, hiddenCount };
}
