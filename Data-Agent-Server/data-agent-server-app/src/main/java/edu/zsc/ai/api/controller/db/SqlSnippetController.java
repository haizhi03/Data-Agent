package edu.zsc.ai.api.controller.db;

import edu.zsc.ai.domain.model.dto.request.db.SqlSnippetUpsertRequest;
import edu.zsc.ai.domain.model.dto.response.base.ApiResponse;
import edu.zsc.ai.domain.model.dto.response.db.SqlSnippetResponse;
import edu.zsc.ai.domain.service.db.SqlSnippetService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * SQL snippet management (DBX-style). Snippets are stored per user and adapt to the
 * active database dialect at completion time.
 *
 * @author Data-Agent
 */
@RestController
@RequestMapping("/api/db/sql-snippet")
@RequiredArgsConstructor
public class SqlSnippetController {

    private final SqlSnippetService sqlSnippetService;

    /** The current user's configured snippets (management view). */
    @GetMapping
    public ApiResponse<List<SqlSnippetResponse>> list() {
        return ApiResponse.success(sqlSnippetService.listSnippets());
    }

    /**
     * Effective snippets (user-configured, or built-in defaults) that power completion
     * and Tab expansion. {@code dbType} resolves dialect-specific built-in bodies.
     */
    @GetMapping("/enabled")
    public ApiResponse<List<SqlSnippetResponse>> enabled(@RequestParam(required = false) String dbType) {
        return ApiResponse.success(sqlSnippetService.enabledSnippets(dbType));
    }

    /** Create (no id) or update (with id) a snippet. */
    @PostMapping
    public ApiResponse<SqlSnippetResponse> upsert(@Valid @RequestBody SqlSnippetUpsertRequest request) {
        return ApiResponse.success(sqlSnippetService.upsert(request));
    }

    /** Delete a snippet. */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        sqlSnippetService.delete(id);
        return ApiResponse.success(null);
    }
}
