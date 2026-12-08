import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { I18N_KEYS } from '../../constants/i18nKeys';
import type { ErTable } from '../../services/table.service';
import { Button } from '../ui/Button';
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '../ui/Dialog';
import { ER_EXPANSION_BATCH_SIZE, type ErExpansionNotice } from './erDiagramExploration';
import { tableId } from './erDiagramRelations';

const keys = I18N_KEYS.EXPLORER;

export function ErDiagramExpansionDialog({ candidates, notice, onAdd, onClose }: {
  candidates: ErTable[];
  notice: ErExpansionNotice | null;
  onAdd: (checked: ReadonlySet<string>) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const [checked, setChecked] = useState<Set<string>>(() => new Set());
  const selectionLimit = Math.min(candidates.length, ER_EXPANSION_BATCH_SIZE);
  useEffect(() => setChecked(new Set()), [candidates]);

  const toggle = (id: string) => {
    setChecked((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else if (next.size < ER_EXPANSION_BATCH_SIZE) next.add(id);
      return next;
    });
  };
  const warning = notice === 'incomplete' ? keys.ER_EXPLORE_INCOMPLETE
    : notice === 'truncated' ? keys.ER_EXPLORE_TRUNCATED : null;
  return (
    <Dialog open={candidates.length > 0} onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle className="text-base">{t(keys.ER_EXPLORE_BATCH_TITLE)}</DialogTitle>
          <DialogDescription>
            {t(keys.ER_EXPLORE_BATCH_DESCRIPTION, { count: candidates.length, limit: ER_EXPANSION_BATCH_SIZE })}
          </DialogDescription>
        </DialogHeader>
        {warning && <p className="text-xs text-amber-600 dark:text-amber-400">{t(warning)}</p>}
        <button
          type="button"
          className="w-fit text-xs underline"
          onClick={() => setChecked(new Set(candidates.slice(0, selectionLimit).map(tableId)))}
        >
          {t(keys.ER_EXPLORE_BATCH_FIRST, { count: selectionLimit })}
        </button>
        <div className="h-64 overflow-y-auto rounded border theme-border px-2 py-1">
          {candidates.map((table) => {
            const id = tableId(table);
            const label = [table.catalog, table.schema, table.name].filter(Boolean).join('.');
            return (
              <label key={id} className="flex items-center gap-2 rounded px-1 py-1 text-sm theme-text-primary hover:bg-accent/40">
                <input
                  type="checkbox"
                  className="accent-violet-600"
                  checked={checked.has(id)}
                  disabled={!checked.has(id) && checked.size >= ER_EXPANSION_BATCH_SIZE}
                  onChange={() => toggle(id)}
                />
                <span className="truncate" title={label}>{label}</span>
              </label>
            );
          })}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" onClick={onClose}>{t(keys.ER_EXPLORE_BATCH_DONE)}</Button>
          <Button type="button" disabled={checked.size === 0} onClick={() => onAdd(checked)}>
            {t(keys.ER_EXPLORE_BATCH_ADD, { count: checked.size })}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
