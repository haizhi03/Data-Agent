import { useMemo, useState } from 'react';
import { AlertTriangle, ChevronDown, ChevronRight, Copy, KeyRound } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { I18N_KEYS } from '../../../constants/i18nKeys';
import { useToast } from '../../../hooks/useToast';
import { parseToolPayload } from './toolPayload';

interface IndexSuggestion {
  table?: string;
  columns?: string[];
  ddl?: string;
  reason?: string;
  expectedBenefit?: string;
  confidence?: string;
  existingIndexes?: string[];
  caution?: string;
}

interface IndexAdvisorPayload {
  success?: boolean;
  message?: string;
  dialect?: string;
  tables?: string[];
  suggestions?: IndexSuggestion[];
  warnings?: string[];
  analyzedAt?: string;
}

function confidenceClass(confidence?: string): string {
  switch ((confidence ?? '').toUpperCase()) {
    case 'HIGH':
      return 'border-emerald-300 text-emerald-700 dark:border-emerald-700 dark:text-emerald-300';
    case 'MEDIUM':
      return 'border-amber-300 text-amber-700 dark:border-amber-700 dark:text-amber-300';
    default:
      return 'border-[color:var(--border-color)] theme-text-secondary';
  }
}

/** Collapsible index-advisor card. DDL is display-only; it is never applied automatically. */
export function IndexSuggestionBlock({ responseData }: { responseData: string }) {
  const { t } = useTranslation();
  const toast = useToast();
  const [open, setOpen] = useState(true);
  const payload = useMemo(() => parseToolPayload<IndexAdvisorPayload>(responseData), [responseData]);
  const suggestions = payload?.suggestions ?? [];
  const warnings = payload?.warnings ?? [];

  if (!payload || payload.success === false) {
    return (
      <div className="mb-2 flex items-start gap-1.5 rounded border border-red-200 bg-red-50 px-3 py-2 text-[12px] text-red-700 dark:border-red-800 dark:bg-red-900/20 dark:text-red-300">
        <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
        <span>{payload?.message || t(I18N_KEYS.AI.INDEX_ADVISOR.EMPTY)}</span>
      </div>
    );
  }

  const copyDdl = (ddl: string) => {
    void navigator.clipboard.writeText(ddl).then(
      () => toast.success(t(I18N_KEYS.COMMON.RESULT_COPY_SUCCESS)),
      () => undefined,
    );
  };

  return (
    <div className="mb-2 rounded-lg border theme-border overflow-hidden">
      <button
        type="button"
        onClick={() => setOpen((value) => !value)}
        className="flex w-full flex-wrap items-center gap-2 px-3 py-2 text-left theme-bg-hover"
      >
        {open ? <ChevronDown className="h-3.5 w-3.5 shrink-0" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0" />}
        <KeyRound className="h-3.5 w-3.5 shrink-0 theme-text-secondary" />
        <span className="text-[12px] font-medium theme-text-primary">
          {t(I18N_KEYS.AI.INDEX_ADVISOR.TITLE)}
        </span>
        {payload.dialect && (
          <span className="text-[10px] uppercase theme-text-secondary">{payload.dialect}</span>
        )}
        <span className="ml-auto text-[10px] theme-text-secondary">{suggestions.length}</span>
      </button>

      {open && (
        <div className="space-y-2 border-t theme-border px-3 py-2">
          {suggestions.length === 0 && (
            <div className="text-[11px] theme-text-secondary">
              {payload.message || t(I18N_KEYS.AI.INDEX_ADVISOR.EMPTY)}
            </div>
          )}
          {suggestions.map((suggestion, index) => (
            <div key={`${suggestion.table ?? 'table'}-${index}`} className="rounded border theme-border px-2 py-1.5">
              <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
                <span className="font-medium theme-text-primary">{suggestion.table ?? '-'}</span>
                <span className="theme-text-secondary">{t(I18N_KEYS.AI.INDEX_ADVISOR.COLUMNS)}:</span>
                {(suggestion.columns ?? []).map((column) => (
                  <code key={column} className="rounded theme-bg-hover px-1 py-0.5 theme-text-primary">{column}</code>
                ))}
                {suggestion.confidence && (
                  <span className={`rounded border px-1 text-[10px] ${confidenceClass(suggestion.confidence)}`}>
                    {t(I18N_KEYS.AI.INDEX_ADVISOR.CONFIDENCE)} {suggestion.confidence}
                  </span>
                )}
              </div>
              {suggestion.reason && (
                <div className="mt-1 text-[11px] theme-text-secondary">{suggestion.reason}</div>
              )}
              {suggestion.expectedBenefit && (
                <div className="mt-0.5 text-[11px] theme-text-secondary">{suggestion.expectedBenefit}</div>
              )}
              {(suggestion.existingIndexes ?? []).length > 0 && (
                <div className="mt-1 text-[10px] theme-text-secondary">
                  {t(I18N_KEYS.AI.INDEX_ADVISOR.EXISTING)}: {suggestion.existingIndexes?.join('; ')}
                </div>
              )}
              {suggestion.ddl && (
                <div className="mt-1.5">
                  <div className="mb-1 flex items-center justify-between">
                    <span className="text-[10px] theme-text-secondary">DDL</span>
                    <button
                      type="button"
                      onClick={() => suggestion.ddl && copyDdl(suggestion.ddl)}
                      className="flex items-center gap-1 rounded border theme-border px-1.5 py-0.5 text-[10px] theme-text-secondary hover:theme-text-primary"
                    >
                      <Copy className="h-2.5 w-2.5" />
                      {t(I18N_KEYS.AI.INDEX_ADVISOR.COPY_DDL)}
                    </button>
                  </div>
                  <pre className="max-h-36 overflow-auto whitespace-pre-wrap break-all rounded theme-bg-hover px-2 py-1 font-mono text-[10px] theme-text-primary">
                    {suggestion.ddl}
                  </pre>
                </div>
              )}
              {suggestion.caution && (
                <div className="mt-1 text-[10px] text-amber-600">{suggestion.caution}</div>
              )}
            </div>
          ))}
          {warnings.length > 0 && (
            <div className="text-[10px] theme-text-secondary">
              <div className="mb-0.5 font-medium">{t(I18N_KEYS.AI.INDEX_ADVISOR.WARNINGS)}</div>
              <ul className="list-disc pl-4">
                {warnings.map((warning, index) => <li key={index}>{warning}</li>)}
              </ul>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
