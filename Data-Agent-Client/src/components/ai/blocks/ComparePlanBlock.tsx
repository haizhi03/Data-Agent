import { useMemo, useState } from 'react';
import { ArrowDownRight, ArrowRight, ArrowUpRight, ChevronDown, ChevronRight, type LucideIcon } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { I18N_KEYS } from '../../../constants/i18nKeys';
import { cn } from '../../../lib/utils';
import { parseToolPayload, type PlanSummary } from './toolPayload';

interface ComparisonPayload {
  success?: boolean;
  message?: string;
  dialect?: string;
  verdict?: string;
  beforeSummary?: PlanSummary;
  afterSummary?: PlanSummary;
  changes?: string[];
  comparedAt?: string;
}

function verdictMeta(verdict?: string): { labelKey: string; icon: LucideIcon; className: string } {
  switch ((verdict ?? '').toUpperCase()) {
    case 'IMPROVED':
      return {
        labelKey: I18N_KEYS.AI.COMPARE_PLAN.IMPROVED,
        icon: ArrowDownRight,
        className: 'border-emerald-300 text-emerald-700 dark:border-emerald-700 dark:text-emerald-300',
      };
    case 'REGRESSED':
      return {
        labelKey: I18N_KEYS.AI.COMPARE_PLAN.REGRESSED,
        icon: ArrowUpRight,
        className: 'border-red-300 text-red-700 dark:border-red-700 dark:text-red-300',
      };
    case 'INCONCLUSIVE':
      return {
        labelKey: I18N_KEYS.AI.COMPARE_PLAN.INCONCLUSIVE,
        icon: ArrowRight,
        className: 'border-amber-300 text-amber-700 dark:border-amber-700 dark:text-amber-300',
      };
    default:
      return {
        labelKey: I18N_KEYS.AI.COMPARE_PLAN.UNCHANGED,
        icon: ArrowRight,
        className: 'border-[color:var(--border-color)] theme-text-secondary',
      };
  }
}

/** Before/after execution-plan comparison card. */
export function ComparePlanBlock({ responseData }: { responseData: string }) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(true);
  const payload = useMemo(() => parseToolPayload<ComparisonPayload>(responseData), [responseData]);
  const meta = verdictMeta(payload?.verdict);
  const VerdictIcon = meta.icon;
  const changes = payload?.changes ?? [];
  const metricRow = (label: string, before?: number | null, after?: number | null) => (
    <div className="flex items-center justify-between gap-2 text-[11px]">
      <span className="theme-text-secondary">{label}</span>
      <span className="theme-text-primary">
        {before ?? '—'} <span className="theme-text-secondary">→</span> {after ?? '—'}
      </span>
    </div>
  );

  if (!payload || payload.success === false) {
    return (
      <div className="mb-2 rounded border border-red-200 bg-red-50 px-3 py-2 text-[12px] text-red-700 dark:border-red-800 dark:bg-red-900/20 dark:text-red-300">
        {payload?.message || t(I18N_KEYS.AI.COMPARE_PLAN.INCONCLUSIVE)}
      </div>
    );
  }

  return (
    <div className="mb-2 rounded-lg border theme-border overflow-hidden">
      <button
        type="button"
        onClick={() => setOpen((value) => !value)}
        className="flex w-full flex-wrap items-center gap-2 px-3 py-2 text-left theme-bg-hover"
      >
        {open ? <ChevronDown className="h-3.5 w-3.5 shrink-0" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0" />}
        <span className="text-[12px] font-medium theme-text-primary">{t(I18N_KEYS.AI.COMPARE_PLAN.TITLE)}</span>
        <span className={cn('ml-auto flex items-center gap-1 rounded border px-1.5 py-0.5 text-[10px]', meta.className)}>
          <VerdictIcon className="h-3 w-3" />
          {t(meta.labelKey)}
        </span>
      </button>

      {open && (
        <div className="border-t theme-border px-3 py-2">
          <div className="mb-2 grid grid-cols-2 gap-x-4 gap-y-1">
            <div className="text-[10px] font-medium theme-text-secondary">{t(I18N_KEYS.AI.COMPARE_PLAN.BEFORE)}</div>
            <div className="text-[10px] font-medium theme-text-secondary">{t(I18N_KEYS.AI.COMPARE_PLAN.AFTER)}</div>
          </div>
          <div className="space-y-1">
            {metricRow(t(I18N_KEYS.AI.COMPARE_PLAN.MAX_ROWS),
              payload.beforeSummary?.maxEstimatedRows, payload.afterSummary?.maxEstimatedRows)}
            {metricRow(t(I18N_KEYS.AI.COMPARE_PLAN.FULL_SCANS),
              payload.beforeSummary?.fullScanCount, payload.afterSummary?.fullScanCount)}
            {metricRow(t(I18N_KEYS.AI.COMPARE_PLAN.FILESORTS),
              payload.beforeSummary?.filesortCount, payload.afterSummary?.filesortCount)}
            {metricRow(t(I18N_KEYS.AI.COMPARE_PLAN.TEMP_TABLES),
              payload.beforeSummary?.temporaryTableCount, payload.afterSummary?.temporaryTableCount)}
          </div>
          {(payload.beforeSummary?.usedIndexes?.length || payload.afterSummary?.usedIndexes?.length) ? (
            <div className="mt-2 text-[10px] theme-text-secondary">
              {t(I18N_KEYS.AI.COMPARE_PLAN.INDEXES)}: {(payload.beforeSummary?.usedIndexes ?? []).join(', ') || t(I18N_KEYS.AI.COMPARE_PLAN.NONE)}
              <span className="mx-1">→</span>
              {(payload.afterSummary?.usedIndexes ?? []).join(', ') || t(I18N_KEYS.AI.COMPARE_PLAN.NONE)}
            </div>
          ) : null}

          <div className="mt-2">
            <div className="mb-1 text-[10px] font-medium theme-text-secondary">
              {t(I18N_KEYS.AI.COMPARE_PLAN.CHANGES)}
            </div>
            {changes.length === 0 ? (
              <div className="text-[11px] theme-text-secondary">{t(I18N_KEYS.AI.COMPARE_PLAN.NO_CHANGES)}</div>
            ) : (
              <ul className="list-disc pl-4 text-[11px] theme-text-primary">
                {changes.map((change, index) => <li key={index}>{change}</li>)}
              </ul>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
