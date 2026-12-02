import http from '../lib/http';
import { SqlPaths } from '../constants/apiPaths';
import type { SqlSnippet, SqlSnippetUpsertRequest } from '../types/sqlSnippet';

export const sqlSnippetService = {
  /** The current user's configured snippets (management view). */
  list: async (): Promise<SqlSnippet[]> => {
    const response = await http.get<SqlSnippet[]>(SqlPaths.SQL_SNIPPET);
    return response.data;
  },

  /** Effective snippets (user-configured, or built-in defaults) that power completion and Tab expansion. */
  enabled: async (dbType?: string): Promise<SqlSnippet[]> => {
    const response = await http.get<SqlSnippet[]>(SqlPaths.SQL_SNIPPET_ENABLED, {
      params: { dbType: dbType || undefined },
    });
    return response.data;
  },

  /** Create (no id) or update (with id) a snippet. */
  upsert: async (request: SqlSnippetUpsertRequest): Promise<SqlSnippet> => {
    const response = await http.post<SqlSnippet>(SqlPaths.SQL_SNIPPET, request);
    return response.data;
  },

  /** Delete a snippet. */
  delete: async (id: number): Promise<void> => {
    await http.delete(`${SqlPaths.SQL_SNIPPET}/${id}`);
  },
};
