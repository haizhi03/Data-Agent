import { describe, expect, it } from 'vitest';
import type { ModelOption } from '../types/ai';
import { contextTokensFromMetadata, modelContextUsage } from './chatContextUsage';

const model: ModelOption = { modelName: 'selected', supportThinking: false,
  maxContextTokens: 1_000_000, memoryThreshold: 24000 };

describe('model context usage', () => {
  it('uses the selected model window, independently of its compression threshold', () => {
    expect(modelContextUsage(31000, model)).toMatchObject({ limit: 1_000_000, displayPercent: '3' });
    expect(modelContextUsage(31000, { ...model, maxContextTokens: 64000 })).toMatchObject({ limit: 64000, displayPercent: '48' });
  });

  it('does not infer a model capacity from a compression threshold', () => {
    expect(modelContextUsage(31000, { ...model, maxContextTokens: null })).toBeNull();
    expect(modelContextUsage(null, model)).toBeNull();
  });

  it('uses context size instead of accumulated model call usage', () => {
    expect(contextTokensFromMetadata({ totalTokens: 124863, contextTokens: 31000 })).toBe(31000);
    expect(contextTokensFromMetadata({ totalTokens: 124863 })).toBeNull();
    expect(contextTokensFromMetadata({ contextTokens: 0 })).toBe(0);
    expect(contextTokensFromMetadata({ contextTokens: -1 })).toBeNull();
  });
});
