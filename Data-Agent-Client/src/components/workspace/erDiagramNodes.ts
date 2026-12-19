import type { ErTable } from '../../services/table.service';
import type { ErColumnDisplay } from './erDiagramColumns';
import type { ErTableNodeType } from './ErDiagramNode';
import { CARD_WIDTH, columnDisplayHeight, shiftOverlappingCardsForResize, toNodeId, type LayoutPoint } from './erDiagramLayout';
import { tableId } from './erDiagramRelations';

export function toFlowNodes(
  tables: ErTable[],
  points: LayoutPoint[],
  previous: ErTableNodeType[],
  selectedIds: ReadonlySet<string>,
  displays: ReadonlyMap<string, ErColumnDisplay>,
): ErTableNodeType[] {
  const byId = new Map(points.map((point) => [point.id, point]));
  const expandedIds = new Set(previous.filter((node) => node.data.expanded).map((node) => node.id));
  return tables.map((table) => {
    const key = tableId(table);
    const id = toNodeId(key);
    const point = byId.get(id);
    const expanded = expandedIds.has(id);
    const columnDisplay = displays.get(key) ?? { columns: table.columns, hiddenCount: 0 };
    return {
      id,
      type: 'erTable',
      position: { x: point?.x ?? 24, y: point?.y ?? 24 },
      width: point?.width ?? CARD_WIDTH,
      height: columnDisplayHeight(columnDisplay, expanded),
      data: { table, expanded, columnDisplay },
      dragHandle: '.er-drag-handle',
      selectable: true,
      selected: selectedIds.has(id),
      deletable: false,
    };
  });
}

export function applyColumnDisplays(
  nodes: ErTableNodeType[], displays: ReadonlyMap<string, ErColumnDisplay>, preservePositions = false,
) {
  const changes = new Map<string, { display: ErColumnDisplay; previousHeight: number }>();
  let cards = nodes.map((node) => {
    const { table, expanded, columnDisplay } = node.data;
    const previousHeight = columnDisplayHeight(columnDisplay, expanded);
    const display = displays.get(tableId(table));
    const changed = display && (display.hiddenCount !== columnDisplay.hiddenCount
      || display.columns.length !== columnDisplay.columns.length
      || display.columns.some((column, index) => column !== columnDisplay.columns[index]));
    if (changed) changes.set(node.id, { display, previousHeight });
    return {
      id: node.id,
      ...node.position,
      width: node.width ?? CARD_WIDTH,
      height: changed ? columnDisplayHeight(display, expanded) : previousHeight,
    };
  });
  if (changes.size === 0) return nodes;

  const previousHeights = new Map([...changes].map(([id, change]) => [id, change.previousHeight]));
  // Keep the canvas in place; only growing cards with a new collision shift neighbours.
  if (!preservePositions) {
    for (const card of [...cards].sort((a, b) => a.y - b.y)) {
      const previousHeight = changes.get(card.id)?.previousHeight;
      if (previousHeight !== undefined && card.height > previousHeight) {
        cards = shiftOverlappingCardsForResize(cards, card.id, previousHeights);
      }
    }
  }
  const byId = new Map(cards.map((card) => [card.id, card]));
  return nodes.map((node) => {
    const { x, y, height } = byId.get(node.id)!;
    const columnDisplay = changes.get(node.id)?.display;
    if (!columnDisplay && x === node.position.x && y === node.position.y) return node;
    return {
      ...node,
      position: { x, y },
      height,
      data: columnDisplay ? { ...node.data, columnDisplay } : node.data,
    };
  });
}
