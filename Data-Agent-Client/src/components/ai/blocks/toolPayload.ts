/**
 * Shared parsing for structured tool results rendered by the plan cards.
 * The backend may return the payload as an object or as a JSON string nested
 * inside the tool-result envelope, so accept both forms.
 */
export interface PlanSummary {
  stepCount?: number;
  fullScanCount?: number;
  noIndexCount?: number;
  filesortCount?: number;
  temporaryTableCount?: number;
  maxEstimatedRows?: number | null;
  totalEstimatedRows?: number | null;
  usedIndexes?: string[];
  riskCount?: number;
}

export function parseToolPayload<T extends object>(data: string): T | null {
  if (!data) return null;
  try {
    let parsed: unknown = JSON.parse(data);
    if (typeof parsed === 'string') parsed = JSON.parse(parsed) as unknown;
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
    return parsed as T;
  } catch {
    return null;
  }
}
