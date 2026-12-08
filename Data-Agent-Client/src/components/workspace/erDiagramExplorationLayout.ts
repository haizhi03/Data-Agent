import type { ErTable } from '../../services/table.service';
import type { ErColumnDisplay } from './erDiagramColumns';
import type { ErTableNodeType } from './ErDiagramNode';
import { CARD_WIDTH, cardHeight, columnDisplayHeight, toNodeId, type LayoutPoint } from './erDiagramLayout';
import { toFlowNodes } from './erDiagramNodes';
import { tableId } from './erDiagramRelations';

const GAP = 48;
const ORIGIN = 24;
const LANES = 3;

function overlaps(a: LayoutPoint, b: LayoutPoint) {
  return a.x < b.x + b.width + GAP && a.x + a.width + GAP > b.x
    && a.y < b.y + b.height + GAP && a.y + a.height + GAP > b.y;
}

export function reconcileExplorationNodes(
  current: ErTableNodeType[],
  tables: ErTable[],
  displays: ReadonlyMap<string, ErColumnDisplay>,
  selected: ReadonlySet<string>,
  anchorId?: string,
): ErTableNodeType[] {
  const desired = new Set(tables.map((table) => toNodeId(tableId(table))));
  const kept = current.filter((node) => desired.has(node.id));
  const known = new Set(kept.map((node) => node.id));
  const added = tables.filter((table) => !known.has(toNodeId(tableId(table))));
  if (!added.length) return kept.length === current.length ? current : kept;

  const occupied = kept.map((node) => ({
    id: node.id, ...node.position, width: node.width ?? CARD_WIDTH,
    height: node.height ?? columnDisplayHeight(node.data.columnDisplay, node.data.expanded),
  }));
  const anchor = (anchorId ? occupied.find((card) => card.id === toNodeId(anchorId)) : undefined) ?? occupied[0];
  const originX = anchor ? anchor.x + anchor.width + GAP : ORIGIN;
  const originY = anchor?.y ?? ORIGIN;
  const dimensions = added.map((table) => {
    const key = tableId(table);
    const display = displays.get(key);
    return {
      id: toNodeId(key), width: CARD_WIDTH,
      height: display ? columnDisplayHeight(display, false) : cardHeight(table.columns.length),
    };
  });
  const strideY = Math.max(...dimensions.map((card) => card.height)) + GAP;
  let slot = 0;
  const points = dimensions.map((card) => {
    let point: LayoutPoint;
    do {
      point = {
        ...card,
        x: originX + (slot % LANES) * (CARD_WIDTH + GAP),
        y: originY + Math.floor(slot / LANES) * strideY,
      };
      slot += 1;
    } while (occupied.some((other) => overlaps(point, other)));
    occupied.push(point);
    return point;
  });
  return [...kept, ...toFlowNodes(added, points, [], selected, displays)];
}
