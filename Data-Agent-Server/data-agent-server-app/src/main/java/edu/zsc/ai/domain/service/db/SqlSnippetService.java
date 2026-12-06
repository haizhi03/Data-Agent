package edu.zsc.ai.domain.service.db;

import edu.zsc.ai.domain.model.dto.request.db.SqlSnippetUpsertRequest;
import edu.zsc.ai.domain.model.dto.response.db.SqlSnippetResponse;
import edu.zsc.ai.domain.model.entity.db.SqlSnippet;

import java.util.List;

/**
 * User-defined SQL snippets (DBX-style).
 *
 * <p>Snippets are stored per user so they sync across devices (unlike DBX's local
 * editor settings). Built-in templates adapt to the active database dialect, e.g.
 * choosing the appropriate row-limit or ALTER TABLE syntax.</p>
 *
 * @author Data-Agent
 */
public interface SqlSnippetService {

    /** Maximum number of snippets a single user may configure. */
    int MAX_SNIPPETS = 20;

    /** Built-in snippets shown until a user configures their own; the trigger key doubles as the filter text. */
    List<SqlSnippet> defaultSnippets(String dbTypeCode);

    /** List the current user's snippets ordered by {@code sortOrder}, then id. */
    List<SqlSnippetResponse> listSnippets();

    /**
     * Snippets the current user effectively sees: their enabled snippets, or the
     * built-in defaults when they have not configured any. Shared by completion
     * (suggest list) and Tab expansion so both behaviours stay in lockstep.
     *
     * @param dbTypeCode database type code (mysql/dm); built-ins resolve dialect-specific bodies.
     */
    List<SqlSnippet> effectiveSnippets(String dbTypeCode);

    /**
     * Response form of {@link #effectiveSnippets(String)} for the {@code /enabled} endpoint,
     * so the controller does not duplicate the entity-to-DTO mapping.
     */
    List<SqlSnippetResponse> enabledSnippets(String dbTypeCode);

    /** Create or update a snippet for the current user, enforcing the per-user cap and trigger-key uniqueness. */
    SqlSnippetResponse upsert(SqlSnippetUpsertRequest request);

    /** Delete a snippet owned by the current user. */
    void delete(Long id);
}
