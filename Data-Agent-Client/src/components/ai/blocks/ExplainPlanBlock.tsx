import { useMemo, useState } from 'react';
import { AlertTriangle, Check, ChevronDown, ChevronRight, Copy } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { I18N_KEYS } from '../../../constants/i18nKeys';
import { cn } from '../../../lib/utils';
import { parseToolPayload, type PlanSummary } from './toolPayload';

interface PlanRisk {
  code?: string;
  severity?: string;
  detail?: string;
  evidence?: string;
  confidence?: string;
  /** 0-based plan row this risk belongs to. */
  rowIndex?: number;
}

interface PlanStep {
  order?: number;
  parentOrder?: number | null;
  depth?: number | null;
  table?: string;
  accessType?: string;
  key?: string;
  usedKeyParts?: string;
  possibleKeys?: string;
  keyLength?: string;
  estimatedRows?: number | null;
  filtered?: number | null;
  extra?: string;
  condition?: string;
  cost?: string;
}

interface PlanPayload {
  success?: boolean;
  message?: string;
  dialect?: string;
  format?: string;
  steps?: PlanStep[];
  summary?: PlanSummary;
  columns?: string[];
  rows?: unknown[][];
  risks?: PlanRisk[];
  truncated?: boolean;
  cached?: boolean;
  analyze?: boolean;
  sqlPreview?: string;
  explainedAt?: string;
  expiresAt?: string;
}

function formatCell(value: unknown): string {
  if (value === null || value === undefined) return 'NULL';
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

function formatTime(value?: string): string {
  if (!value) return '';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
}

function severityClass(severity?: string): string {  switch ((severity ?? '').toUpperCase()) {
    case 'HIGH':
      return 'border-red-300 dark:border-red-700 bg-red-50 dark:bg-red-900/20 text-red-700 dark:text-red-300';
    case 'MEDIUM':
      return 'border-amber-300 dark:border-amber-700 bg-amber-50 dark:bg-amber-900/20 text-amber-700 dark:text-amber-300';
    default:
      return 'border-[color:var(--border-color)] theme-text-secondary';
  }
}

/** Flattens a plan into text so it can be pasted into issues or chat. */
function buildPlanText(plan: PlanPayload): string {
  const lines: string[] = [];
  if (plan.sqlPreview) lines.push(`SQL: ${plan.sqlPreview}`);
  const meta = [plan.dialect, plan.format, plan.analyze ? 'ANALYZE' : ''].filter(Boolean).join(' / ');
  if (meta) lines.push(`Meta: ${meta}`);
  if (plan.explainedAt) lines.push(`ExplainedAt: ${plan.explainedAt}`);

  const steps = plan.steps ?? [];
  if (steps.length > 0) {
    lines.push('', 'Steps:');
    steps.forEach((step, index) => {
      const parts = [
        `${index + 1}.`,
        step.table ? `table=${step.table}` : '',
        step.accessType ? `access=${step.accessType}` : '',
        `key=${step.key || '-'}`,
        step.estimatedRows === null || step.estimatedRows === undefined ? '' : `rows=${step.estimatedRows}`,
        step.filtered === null || step.filtered === undefined ? '' : `filtered=${step.filtered}`,
        step.extra ? `extra=${step.extra}` : '',
      ].filter(Boolean);
      lines.push(parts.join(' '));
    });
  } else if ((plan.columns ?? []).length > 0) {
    lines.push('', (plan.columns ?? []).join('\t'));
    (plan.rows ?? []).forEach((row) => lines.push(row.map(formatCell).join('\t')));
  }

  const risks = plan.risks ?? [];
  if (risks.length > 0) {
    lines.push('', 'Risks:');
    risks.forEach((risk) => {
      const evidence = risk.evidence ? ` (evidence: ${risk.evidence})` : '';
      lines.push(`- [${risk.code || 'RISK'}/${risk.severity || '-'}] ${risk.detail || ''}${evidence}`);
    });
  }
  return lines.join('\n');
}

/** Collapsible execution-plan card fed by the explainPlan tool result. */
export function ExplainPlanBlock({ responseData }: { responseData: string }) {
  const { t } = useTranslation();
  const riskLabel = (code?: string) => (code
    ? t(`${I18N_KEYS.AI.EXPLAIN_PLAN.RISK_CODES}.${code}`, { defaultValue: code })
    : 'RISK');
  const [open, setOpen] = useState(false);
  const [copied, setCopied] = useState(false);
  const plan = useMemo(() => parseToolPayload<PlanPayload>(responseData), [responseData]);
  const columns = plan?.columns ?? [];
  const rows = plan?.rows ?? [];
  const risks = plan?.risks ?? [];
  const steps = plan?.steps ?? [];
  const summary = plan?.summary;
  const risksByRow = useMemo(() => {
    const map = new Map<number, PlanRisk[]>();
    risks.forEach((risk) => {
      if (typeof risk.rowIndex !== 'number') return;
      const bucket = map.get(risk.rowIndex) ?? [];
      bucket.push(risk);
      map.set(risk.rowIndex, bucket);
    });
    return map;
  }, [risks]);

  if (!plan || plan.success === false) {
    return (
      <div className="mb-2 flex items-start gap-1.5 rounded border border-red-200 bg-red-50 px-3 py-2 text-[12px] text-red-700 dark:border-red-800 dark:bg-red-900/20 dark:text-red-300">
        <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
        <span>{plan?.message || t(I18N_KEYS.AI.EXPLAIN_PLAN.INVALID)}</span>
      </div>
    );
  }

  const copyPlan = async () => {
    try {
      await navigator.clipboard.writeText(buildPlanText(plan));
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      setCopied(false);
    }
  };

  return (
    <div className="mb-2 rounded-lg border theme-border overflow-hidden">
      <button
        type="button"
        onClick={() => setOpen((value) => !value)}
        className="flex w-full flex-wrap items-center gap-2 px-3 py-2 text-left theme-bg-hover"
      >
        {open ? <ChevronDown className="h-3.5 w-3.5 shrink-0" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0" />}
        <span className="text-[12px] font-medium theme-text-primary">
          {t(I18N_KEYS.AI.EXPLAIN_PLAN.TITLE)}
        </span>
        {plan.dialect && (
          <span className="text-[10px] uppercase theme-text-secondary">{plan.dialect}</span>
        )}
        {plan.format && (
          <span className="rounded border theme-border px-1 text-[10px] theme-text-secondary">{plan.format}</span>
        )}
        {plan.analyze && (
          <span className="rounded border border-emerald-300 px-1 text-[10px] text-emerald-600">
            {t(I18N_KEYS.AI.EXPLAIN_PLAN.ANALYZE)}
          </span>
        )}
        <span className="text-[10px] theme-text-secondary">
          {steps.length > 0
            ? t(I18N_KEYS.AI.EXPLAIN_PLAN.STEP_COUNT, { count: steps.length })
            : t(I18N_KEYS.AI.EXPLAIN_PLAN.ROWS, { count: rows.length })}
        </span>
        {plan.cached && (
          <span className="rounded border theme-border px-1 text-[10px] theme-text-secondary">
            {t(I18N_KEYS.AI.EXPLAIN_PLAN.CACHED)}
          </span>
        )}
        {plan.truncated && (
          <span className="rounded border border-amber-300 px-1 text-[10px] text-amber-600">
            {t(I18N_KEYS.AI.EXPLAIN_PLAN.TRUNCATED)}
          </span>
        )}
        {risks.length > 0 && (
          <span className="ml-auto flex items-center gap-1 text-[10px] text-amber-600">
            <AlertTriangle className="h-3 w-3" />
            {t(I18N_KEYS.AI.EXPLAIN_PLAN.RISKS)} {risks.length}
          </span>
        )}
      </button>

      {open && (
        <div className="border-t theme-border px-3 py-2">
          <div className="mb-1 flex justify-end">
            <button
              type="button"
              onClick={copyPlan}
              className="flex items-center gap-1 rounded border theme-border px-1.5 py-0.5 text-[10px] theme-text-secondary hover:theme-text-primary"
            >
              {copied ? <Check className="h-3 w-3" /> : <Copy className="h-3 w-3" />}
              {copied ? t(I18N_KEYS.AI.EXPLAIN_PLAN.COPIED) : t(I18N_KEYS.AI.EXPLAIN_PLAN.COPY_PLAN)}
            </button>
          </div>
          {summary && (
            <div className="mb-2 text-[11px] theme-text-secondary">
              {t(I18N_KEYS.AI.EXPLAIN_PLAN.SUMMARY, {
                steps: summary.stepCount ?? steps.length,
                fullScans: summary.fullScanCount ?? 0,
                maxRows: summary.maxEstimatedRows ?? 0,
              })}
            </div>
          )}
          {plan.explainedAt && (
            <div className="mb-2 text-[10px] theme-text-secondary">
              {t(I18N_KEYS.AI.EXPLAIN_PLAN.PLAN_TIME)}: {formatTime(plan.explainedAt)}
              {plan.expiresAt && (
                <span className="ml-2">
                  {t(I18N_KEYS.AI.EXPLAIN_PLAN.CACHE_EXPIRES)}: {formatTime(plan.expiresAt)}
                </span>
              )}
            </div>
          )}

          <div className="mb-2 flex flex-wrap gap-1.5">
            {risks.length === 0 ? (
              <span className="text-[11px] theme-text-secondary">
                {t(I18N_KEYS.AI.EXPLAIN_PLAN.NO_RISKS)}
              </span>
            ) : risks.map((risk, index) => (
              <span
                key={`${risk.code ?? 'risk'}-${index}`}
                className={cn('rounded border px-1.5 py-0.5 text-[10px]', severityClass(risk.severity))}
                title={[risk.detail, risk.evidence, risk.confidence].filter(Boolean).join('\n')}
              >
                {riskLabel(risk.code)}
                {risk.severity ? ` · ${risk.severity}` : ''}
              </span>
            ))}
          </div>

          {steps.length > 0 ? (
            <div className="max-h-72 overflow-auto rounded border theme-border">
              <table className="w-full border-collapse text-[11px]">
                <thead className="theme-bg-hover">
                  <tr>
                    <th className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">#</th>
                    <th className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">
                      {t(I18N_KEYS.AI.EXPLAIN_PLAN.TABLE)}
                    </th>
                    <th className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">
                      {t(I18N_KEYS.AI.EXPLAIN_PLAN.ACCESS)}
                    </th>
                    <th className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">
                      {t(I18N_KEYS.AI.EXPLAIN_PLAN.KEY)}
                    </th>
                    <th className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">
                      {t(I18N_KEYS.AI.EXPLAIN_PLAN.EST_ROWS)}
                    </th>
                    <th className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">
                      {t(I18N_KEYS.AI.EXPLAIN_PLAN.FILTERED)}
                    </th>
                    <th className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">
                      {t(I18N_KEYS.AI.EXPLAIN_PLAN.EXTRA)}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {steps.map((step, index) => {
                    const key = typeof step.order === 'number' ? step.order : index;
                    const rowRisks = risksByRow.get(key);
                    return (
                      <tr
                        key={key}
                        className={cn(
                          'border-b theme-border last:border-b-0',
                          rowRisks && 'bg-amber-50 dark:bg-amber-900/10',
                        )}
                        title={(rowRisks ?? []).map((risk) => risk.detail).filter(Boolean).join('\n')}
                      >
                        <td className="px-2 py-1 theme-text-secondary">{key}</td>
                        <td
                          className="px-2 py-1 theme-text-primary"
                          style={{ paddingLeft: 8 + (step.depth ?? 0) * 12 }}
                        >
                          {step.table ?? '-'}
                        </td>
                        <td className="px-2 py-1 theme-text-primary">{step.accessType ?? '-'}</td>
                        <td className="px-2 py-1 theme-text-primary">{step.key ?? step.possibleKeys ?? '-'}</td>
                        <td className="px-2 py-1 theme-text-primary">{step.estimatedRows ?? '-'}</td>
                        <td className="px-2 py-1 theme-text-primary">
                          {step.filtered === null || step.filtered === undefined ? '-' : `${step.filtered}%`}
                        </td>
                        <td className="px-2 py-1 theme-text-secondary">
                          {rowRisks && <AlertTriangle className="mr-1 inline h-3 w-3 text-amber-600" />}
                          {step.extra ?? step.condition ?? '-'}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          ) : columns.length > 0 && (
            <div className="max-h-64 overflow-auto rounded border theme-border">
              <table className="w-full border-collapse text-[11px]">
                <thead className="theme-bg-hover">
                  <tr>
                    {columns.map((column) => (
                      <th key={column} className="border-b theme-border px-2 py-1 text-left font-medium theme-text-secondary">
                        {column}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {rows.map((row, rowIndex) => {
                    const rowRisks = risksByRow.get(rowIndex);
                    return (
                      <tr
                        key={rowIndex}
                        className={cn(
                          'border-b theme-border last:border-b-0',
                          rowRisks && 'bg-amber-50 dark:bg-amber-900/10',
                        )}
                        title={(rowRisks ?? []).map((risk) => risk.detail).filter(Boolean).join('\n')}
                      >
                        {columns.map((column, columnIndex) => (
                          <td key={column} className="px-2 py-1 theme-text-primary">
                            {columnIndex === 0 && rowRisks && (
                              <AlertTriangle className="mr-1 inline h-3 w-3 text-amber-600" />
                            )}
                            {formatCell(row[columnIndex])}
                          </td>
                        ))}
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
