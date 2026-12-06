package edu.zsc.ai.domain.model.dto.response.db;

/**
 * A SQL snippet as exposed to the client.
 */
public record SqlSnippetResponse(
        Long id,
        String name,
        String triggerKey,
        String template,
        boolean enabled,
        int sortOrder) {
}
