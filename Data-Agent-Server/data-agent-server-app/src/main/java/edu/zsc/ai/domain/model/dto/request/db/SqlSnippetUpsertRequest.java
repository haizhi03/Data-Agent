package edu.zsc.ai.domain.model.dto.request.db;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Create or update a SQL snippet. {@code id} present means update; absent means create.
 */
public record SqlSnippetUpsertRequest(
        Long id,
        @Size(max = 100) String name,
        @NotBlank @Size(max = 64) String triggerKey,
        @NotBlank String template,
        Boolean enabled,
        Integer sortOrder) {
}
