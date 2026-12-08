import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { I18N_KEYS } from '../../constants/i18nKeys';
import { useConfirmDialog } from '../../hooks/useConfirmDialog';
import type { ErTableRef } from '../../services/table.service';
import type { Tab } from '../../store/tabStore';
import type { ErDiagramTabMetadata } from '../../types/tab';
import { createErExplorationTab } from '../explorer/erExplorationTab';
import type { ErExplorationNodeActions } from './ErDiagramExplorationActions';
import { toNodeId } from './erDiagramLayout';
import { relationFromId, relationToId, tableId } from './erDiagramRelations';
import type { useErDiagramExploration } from './useErDiagramExploration';
import type { useErDiagramSelection } from './useErDiagramSelection';

type SelectionSetters = Pick<ReturnType<typeof useErDiagramSelection>, 'setOnlyTableIds' | 'setPinnedLinks' | 'setSelectedNodeIds'>;

export function useErDiagramExplorationActions(
  metadata: ErDiagramTabMetadata,
  { expand, remove, dirty }: ReturnType<typeof useErDiagramExploration>,
  { setOnlyTableIds, setPinnedLinks, setSelectedNodeIds }: SelectionSetters,
  busy: boolean,
  openTab: (tab: Omit<Tab, 'active'>) => void,
) {
  const { t } = useTranslation();
  const { confirm, confirmDialog } = useConfirmDialog();
  const enabled = !!metadata.exploration;
  const restart = useCallback(async (table: ErTableRef) => {
    if (dirty && !await confirm({
      title: t(I18N_KEYS.EXPLORER.ER_EXPLORE_RESTART_TITLE),
      description: t(I18N_KEYS.EXPLORER.ER_EXPLORE_RESTART_DESCRIPTION),
    })) return;
    openTab(createErExplorationTab(metadata, table));
  }, [confirm, dirty, metadata, openTab, t]);

  const removeTable = useCallback((table: ErTableRef) => {
    if (busy || !remove(table)) return;
    const id = tableId(table);
    setSelectedNodeIds((current) => current.filter((node) => node !== toNodeId(id)));
    setOnlyTableIds((current) => {
      const remaining = current?.filter((item) => item !== id);
      return remaining?.length ? remaining : null;
    });
    // Removing the last pinned edge must not exit fixed-link mode.
    setPinnedLinks((current) => current && ({
      selectedKeys: current.selectedKeys.filter((item) => item !== id),
      relations: current.relations.filter((relation) => relationFromId(relation) !== id && relationToId(relation) !== id),
    }));
  }, [busy, remove, setOnlyTableIds, setPinnedLinks, setSelectedNodeIds]);

  const nodeActions = useMemo<ErExplorationNodeActions | undefined>(() => enabled ? ({
    busy,
    expand: (table, direction) => { if (!busy) void expand({ table, direction, depth: 1 }); },
    restart,
    remove: removeTable,
  }) : undefined, [busy, enabled, expand, removeTable, restart]);

  return { confirmDialog, nodeActions, restart };
}
