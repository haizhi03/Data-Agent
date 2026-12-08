import type { ModelOption } from '../types/ai';
import type { DoneMetadata } from '../types/chat';

export function contextTokensFromMetadata(metadata: DoneMetadata): number | null {
  const tokens = metadata.contextTokens;
  return tokens != null && Number.isFinite(tokens) && tokens >= 0 ? tokens : null;
}

export function modelContextUsage(tokens: number | null, model: ModelOption | undefined) {
  const limit = model?.maxContextTokens;
  if (tokens == null || !Number.isFinite(tokens) || tokens < 0
      || limit == null || !Number.isFinite(limit) || limit <= 0) return null;
  const ratio = tokens / limit;
  return { limit, ratio, progressPercent: Math.min(100, Math.max(0, ratio * 100)),
    displayPercent: ratio > 1 ? '100+' : String(Math.round(ratio * 100)) };
}
