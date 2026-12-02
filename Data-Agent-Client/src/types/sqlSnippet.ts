/** A SQL snippet (DBX-style) exposed to the client. */
export interface SqlSnippet {
  id?: number | null;
  /** Display name shown in the completion list; empty falls back to the trigger key. */
  name?: string | null;
  /** Prefix that matches the completion candidate; normalized to lowercase. */
  triggerKey: string;
  /** SQL body inserted on accept; uses ${n:default} placeholder syntax. */
  template: string;
  enabled: boolean;
  sortOrder: number;
}

/** Create or update payload; id present means update. */
export interface SqlSnippetUpsertRequest {
  id?: number | null;
  name?: string | null;
  triggerKey: string;
  template: string;
  enabled?: boolean;
  sortOrder?: number;
}
