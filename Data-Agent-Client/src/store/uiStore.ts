import { create } from 'zustand';
import type { AgentType } from '../components/ai/agentTypes';

/** Request to open the AI sidebar with a prefilled composer (e.g. from a failed SQL). */
export interface AiComposeRequest {
  id: number;
  text: string;
  /** When set, the sidebar switches to this agent mode before the prompt is sent. */
  agent?: AgentType;
}

/** Request to replace the current editor selection with an AI-suggested SQL. */
export interface SqlApplyRequest {
  id: number;
  sql: string;
}

interface UiState {
  isSettingsModalOpen: boolean;
  setSettingsModalOpen: (open: boolean) => void;
  aiComposeRequest: AiComposeRequest | null;
  requestAiCompose: (text: string, agent?: AgentType) => void;
  clearAiComposeRequest: () => void;
  /** Bumped to move focus into the AI composer without changing its text. */
  aiFocusRequest: number;
  requestAiFocus: () => void;
  sqlApplyRequest: SqlApplyRequest | null;
  requestSqlApply: (sql: string) => void;
  clearSqlApplyRequest: () => void;
  /** True while a writable SQL editor tab is in front. */
  sqlEditorReady: boolean;
  setSqlEditorReady: (ready: boolean) => void;
  /** True while the AI sidebar is in Explain mode. */
  explainAgentActive: boolean;
  setExplainAgentActive: (active: boolean) => void;
}

let aiComposeSequence = 0;
let sqlApplySequence = 0;

export const useUiStore = create<UiState>((set) => ({
  isSettingsModalOpen: false,
  setSettingsModalOpen: (open) => set({ isSettingsModalOpen: open }),
  aiComposeRequest: null,
  requestAiCompose: (text, agent) =>
    set({ aiComposeRequest: { id: (aiComposeSequence += 1), text, agent } }),
  clearAiComposeRequest: () => set({ aiComposeRequest: null }),
  aiFocusRequest: 0,
  requestAiFocus: () => set((state) => ({ aiFocusRequest: state.aiFocusRequest + 1 })),
  sqlApplyRequest: null,
  requestSqlApply: (sql) =>
    set({ sqlApplyRequest: { id: (sqlApplySequence += 1), sql } }),
  clearSqlApplyRequest: () => set({ sqlApplyRequest: null }),
  sqlEditorReady: false,
  setSqlEditorReady: (ready) => set({ sqlEditorReady: ready }),
  explainAgentActive: false,
  setExplainAgentActive: (active) => set({ explainAgentActive: active }),
}));
