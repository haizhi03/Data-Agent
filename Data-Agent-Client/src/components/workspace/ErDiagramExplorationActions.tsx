import type { ReactElement } from 'react';
import { useTranslation } from 'react-i18next';
import { I18N_KEYS } from '../../constants/i18nKeys';
import type { ErNeighborDirection, ErTableRef } from '../../services/table.service';
import {
  ContextMenu,
  ContextMenuContent,
  ContextMenuItem,
  ContextMenuSeparator,
  ContextMenuTrigger,
} from '../ui/ContextMenu';
import type { ErExpansionNotice } from './erDiagramExploration';

const keys = I18N_KEYS.EXPLORER;
const noticeKeys: Record<ErExpansionNotice, string> = {
  failed: keys.ER_EXPLORE_FAILED,
  incomplete: keys.ER_EXPLORE_INCOMPLETE,
  truncated: keys.ER_EXPLORE_TRUNCATED,
  'no-neighbors': keys.ER_EXPLORE_NO_NEIGHBORS,
  'already-added': keys.ER_EXPLORE_ALREADY_ADDED,
};
const directions = [
  ['both', keys.ER_EXPLORE_EXPAND],
  ['incoming', keys.ER_EXPLORE_INCOMING],
  ['outgoing', keys.ER_EXPLORE_OUTGOING],
] as const;

export interface ErExplorationNodeActions {
  busy: boolean;
  expand: (table: ErTableRef, direction: ErNeighborDirection) => void;
  restart: (table: ErTableRef) => void;
  remove: (table: ErTableRef) => void;
}

export function ErExplorationNodeMenu({ table, actions, children }: {
  table: ErTableRef;
  actions: ErExplorationNodeActions;
  children: ReactElement;
}) {
  const { t } = useTranslation();
  return (
    <ContextMenu>
      <ContextMenuTrigger asChild>{children}</ContextMenuTrigger>
      <ContextMenuContent
        onClick={(event) => event.stopPropagation()}
        onDoubleClick={(event) => event.stopPropagation()}
      >
        {directions.map(([direction, key]) => (
          <ContextMenuItem key={direction} disabled={actions.busy} onSelect={() => actions.expand(table, direction)}>
            {t(key)}
          </ContextMenuItem>
        ))}
        <ContextMenuSeparator />
        <ContextMenuItem onSelect={() => actions.restart(table)}>{t(keys.ER_EXPLORE_RESTART)}</ContextMenuItem>
        <ContextMenuItem disabled={actions.busy} onSelect={() => actions.remove(table)}>
          {t(keys.ER_EXPLORE_REMOVE)}
        </ContextMenuItem>
      </ContextMenuContent>
    </ContextMenu>
  );
}

export function ErExplorationToolbarActions({ disabled, hasSelection, onExpand }: {
  disabled: boolean;
  hasSelection: boolean;
  onExpand: (depth: 1 | 2) => void;
}) {
  const { t } = useTranslation();
  return (
    <div className="inline-flex items-center gap-1" title={hasSelection ? undefined : t(keys.ER_EXPLORE_SELECT_ONE)}>
      {([1, 2] as const).map((depth) => (
        <button
          key={depth}
          type="button"
          disabled={disabled || !hasSelection}
          className="rounded border theme-border px-2 py-0.5 theme-text-primary disabled:opacity-40"
          onClick={() => onExpand(depth)}
        >
          {t(depth === 1 ? keys.ER_EXPLORE_ONE_HOP : keys.ER_EXPLORE_TWO_HOPS)}
        </button>
      ))}
    </div>
  );
}

export function ErExplorationStatus({ expanding, notice, onRetry }: {
  expanding: boolean;
  notice: ErExpansionNotice | null;
  onRetry: () => void;
}) {
  const { t } = useTranslation();
  if (!expanding && !notice) return null;
  const message = t(expanding || !notice ? keys.ER_EXPLORE_LOADING : noticeKeys[notice]);
  const retryable = !expanding && (notice === 'failed' || notice === 'incomplete' || notice === 'truncated');
  return (
    <span className="mr-3 inline-flex min-w-0 items-center gap-1">
      <span role="status" title={message} className="truncate">{message}</span>
      {retryable && (
        <button type="button" className="shrink-0 underline" onClick={onRetry}>{t(keys.ER_EXPLORE_RETRY)}</button>
      )}
    </span>
  );
}
