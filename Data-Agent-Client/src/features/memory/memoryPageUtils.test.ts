import { describe, expect, it } from 'vitest';
import { buildMemoryPayload, createEmptyMemoryFormState, mapMemoryToFormState } from './memoryPageUtils';
import type { Memory } from '../../types/memory';

describe('database memory binding', () => {
  it('preserves the connection, database and schema when editing an existing memory', () => {
    const memory = { id: 1, memoryType: 'BUSINESS_RULE', subType: 'DOMAIN_RULE', scope: 'USER', sourceType: 'MANUAL',
      title: '收入口径', content: '只统计已支付订单', connectionId: 7, databaseName: 'app_core', schemaName: 'public' } as Memory;
    expect(buildMemoryPayload(mapMemoryToFormState(memory))).toMatchObject({
      connectionId: 7, databaseName: 'app_core', schemaName: 'public', clearDataScope: false,
    });
  });
  it('explicitly clears a removed binding rather than keeping the old database scope', () => {
    const form = { ...createEmptyMemoryFormState(), memoryType: 'BUSINESS_RULE' as const, subType: 'DOMAIN_RULE' as const };
    expect(buildMemoryPayload(form)).toMatchObject({ clearDataScope: true, connectionId: undefined });
  });
  it('keeps language and format preferences global', () => {
    const form = { ...createEmptyMemoryFormState(), memoryType: 'PREFERENCE' as const,
      connectionId: '7', databaseName: 'app_core', schemaName: 'public' };
    expect(buildMemoryPayload(form)).toMatchObject({
      clearDataScope: true, connectionId: undefined, databaseName: undefined, schemaName: undefined,
    });
  });
});
