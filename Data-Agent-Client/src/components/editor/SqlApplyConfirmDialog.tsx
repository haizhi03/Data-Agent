import { useMemo } from 'react';
import * as DialogPrimitive from '@radix-ui/react-dialog';
import { X } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { Button } from '../ui/Button';
import {
  Dialog,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogOverlay,
  DialogPortal,
  DialogTitle,
} from '../ui/Dialog';
import { I18N_KEYS } from '../../constants/i18nKeys';
import { cn } from '../../lib/utils';

interface SqlApplyConfirmDialogProps {
  open: boolean;
  before: string;
  after: string;
  onOpenChange: (open: boolean) => void;
  onConfirm: () => void;
}

interface DiffRow {
  left: string | null;
  right: string | null;
  changed: boolean;
}

const MAX_DIFF_LINES = 400;

/** Row-aligned line diff so the user can see exactly what the rewrite touches. */
function diffLines(before: string[], after: string[]): DiffRow[] {
  const n = before.length;
  const m = after.length;
  const lcs: number[][] = Array.from({ length: n + 1 }, () => new Array<number>(m + 1).fill(0));
  for (let i = n - 1; i >= 0; i -= 1) {
    for (let j = m - 1; j >= 0; j -= 1) {
      lcs[i][j] = before[i] === after[j]
        ? lcs[i + 1][j + 1] + 1
        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
    }
  }

  const rows: DiffRow[] = [];
  let i = 0;
  let j = 0;
  while (i < n && j < m) {
    if (before[i] === after[j]) {
      rows.push({ left: before[i], right: after[j], changed: false });
      i += 1;
      j += 1;
    } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
      rows.push({ left: before[i], right: null, changed: true });
      i += 1;
    } else {
      rows.push({ left: null, right: after[j], changed: true });
      j += 1;
    }
  }
  while (i < n) rows.push({ left: before[i++], right: null, changed: true });
  while (j < m) rows.push({ left: null, right: after[j++], changed: true });
  return rows;
}

export function SqlApplyConfirmDialog({ open, before, after, onOpenChange, onConfirm }: SqlApplyConfirmDialogProps) {
  const { t } = useTranslation();
  const preview = useMemo(() => {
    const allBefore = before.replace(/\r\n/g, '\n').split('\n');
    const allAfter = after.replace(/\r\n/g, '\n').split('\n');
    return {
      rows: diffLines(allBefore.slice(0, MAX_DIFF_LINES), allAfter.slice(0, MAX_DIFF_LINES)),
      truncated: allBefore.length > MAX_DIFF_LINES || allAfter.length > MAX_DIFF_LINES,
    };
  }, [before, after]);

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogPortal>
        <DialogOverlay className="z-[220]" />
        <DialogPrimitive.Content
          className={cn(
            'fixed left-[50%] top-[50%] z-[221] grid w-full max-w-[880px] translate-x-[-50%] translate-y-[-50%] gap-3 border border-border bg-background p-5 shadow-lg duration-200 sm:rounded-lg',
            'data-[state=open]:animate-in data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=open]:fade-in-0',
            'data-[state=closed]:zoom-out-95 data-[state=open]:zoom-in-95'
          )}
        >
          <DialogHeader>
            <DialogTitle className="text-[14px]">{t(I18N_KEYS.AI.APPLY_CONFIRM_TITLE)}</DialogTitle>
            <DialogDescription className="text-[11px]">{t(I18N_KEYS.AI.APPLY_CONFIRM_DESC)}</DialogDescription>
          </DialogHeader>

          {preview.truncated && (
            <div className="rounded border border-amber-300 bg-amber-50 px-2 py-1 text-[10px] text-amber-700 dark:border-amber-800 dark:bg-amber-900/20 dark:text-amber-300">
              {t(I18N_KEYS.AI.APPLY_CONFIRM_TRUNCATED)}
            </div>
          )}

          <div className="grid max-h-[420px] grid-cols-2 gap-2 overflow-auto rounded border theme-border text-[11px]">
            <div className="sticky top-0 z-10 border-b theme-border theme-bg-hover px-2 py-1 text-[10px] font-medium theme-text-secondary">
              {t(I18N_KEYS.AI.APPLY_CONFIRM_BEFORE)}
            </div>
            <div className="sticky top-0 z-10 border-b theme-border theme-bg-hover px-2 py-1 text-[10px] font-medium theme-text-secondary">
              {t(I18N_KEYS.AI.APPLY_CONFIRM_AFTER)}
            </div>
            {preview.rows.map((row, index) => (
              <div key={`diff-${index}`} className="contents">
                <div
                  className={cn(
                    'whitespace-pre-wrap break-all px-2 py-0.5 font-mono',
                    row.changed && row.left !== null
                      ? 'bg-red-50 text-red-700 dark:bg-red-900/20 dark:text-red-300'
                      : 'theme-text-primary'
                  )}
                >
                  {row.left ?? ''}
                </div>
                <div
                  className={cn(
                    'whitespace-pre-wrap break-all px-2 py-0.5 font-mono',
                    row.changed && row.right !== null
                      ? 'bg-emerald-50 text-emerald-700 dark:bg-emerald-900/20 dark:text-emerald-300'
                      : 'theme-text-primary'
                  )}
                >
                  {row.right ?? ''}
                </div>
              </div>
            ))}
          </div>

          <DialogFooter>
            <Button variant="outline" onClick={() => onOpenChange(false)}>
              {t(I18N_KEYS.AI.APPLY_CONFIRM_CANCEL)}
            </Button>
            <Button onClick={onConfirm}>{t(I18N_KEYS.AI.APPLY_CONFIRM_ACTION)}</Button>
          </DialogFooter>

          <DialogPrimitive.Close className="absolute right-4 top-4 rounded-sm opacity-70 transition-opacity hover:opacity-100 focus:outline-none">
            <X className="h-4 w-4" />
            <span className="sr-only">{t(I18N_KEYS.COMMON.CLOSE)}</span>
          </DialogPrimitive.Close>
        </DialogPrimitive.Content>
      </DialogPortal>
    </Dialog>
  );
}
