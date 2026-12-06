package edu.zsc.ai.domain.service.db.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import edu.zsc.ai.common.constant.ResponseMessageKey;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.mapper.db.SqlSnippetMapper;
import edu.zsc.ai.domain.model.dto.request.db.SqlSnippetUpsertRequest;
import edu.zsc.ai.domain.model.dto.response.db.SqlSnippetResponse;
import edu.zsc.ai.domain.model.entity.db.SqlSnippet;
import edu.zsc.ai.domain.service.db.SqlSnippetService;
import edu.zsc.ai.domain.service.db.SqlSnippetTemplates;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * User-defined SQL snippets (DBX-style), persisted per user.
 *
 * <p>Custom snippets are inserted exactly as written; only the built-in catalogue
 * adapts to the active dialect. Trigger keys are normalized to lowercase and kept
 * unique per user; each user is capped at {@link #MAX_SNIPPETS} entries.</p>
 *
 * @author Data-Agent
 */
@Service
@RequiredArgsConstructor
public class SqlSnippetServiceImpl implements SqlSnippetService {

    private final SqlSnippetMapper snippetMapper;

    @Override
    public List<SqlSnippet> defaultSnippets(String dbTypeCode) {
        return SqlSnippetTemplates.defaults(dbTypeCode);
    }

    @Override
    public List<SqlSnippetResponse> listSnippets() {
        return toResponses(ownedSnippets(currentUserId()));
    }

    @Override
    public List<SqlSnippet> effectiveSnippets(String dbTypeCode) {
        List<SqlSnippet> builtIns = defaultSnippets(dbTypeCode);
        if (!StpUtil.isLogin()) return builtIns;
        // Merge user-defined snippets over the built-in catalogue by trigger key: the
        // user's entry wins on conflict, and built-ins keep their dialect adaptation
        // for any trigger the user did not redefine. Disabled user entries hide the
        // snippet entirely (including a built-in of the same key).
        List<SqlSnippet> owned = ownedSnippets(currentUserId());
        if (owned.isEmpty()) return builtIns;
        Map<String, SqlSnippet> byKey = new java.util.LinkedHashMap<>();
        for (SqlSnippet snippet : builtIns) byKey.put(snippet.getTriggerKey(), snippet);
        for (SqlSnippet snippet : owned) {
            if (Boolean.TRUE.equals(snippet.getEnabled())) byKey.put(snippet.getTriggerKey(), snippet);
            else byKey.remove(snippet.getTriggerKey());
        }
        return new java.util.ArrayList<>(byKey.values());
    }

    @Override
    public List<SqlSnippetResponse> enabledSnippets(String dbTypeCode) {
        return toResponses(effectiveSnippets(dbTypeCode));
    }

    @Override
    public SqlSnippetResponse upsert(SqlSnippetUpsertRequest request) {
        long userId = currentUserId();
        String triggerKey = normalizeTriggerKey(request.triggerKey());
        BusinessException.assertTrue(!triggerKey.isBlank(), ResponseMessageKey.SQL_SNIPPET_TRIGGER_REQUIRED);

        SqlSnippet existing = request.id() == null ? null : snippetMapper.selectById(request.id());
        if (request.id() != null) {
            BusinessException.assertNotNull(existing, ResponseMessageKey.SQL_SNIPPET_NOT_FOUND);
            BusinessException.assertTrue(existing.getUserId().equals(userId), ResponseMessageKey.SQL_SNIPPET_NOT_BELONG);
        }

        // Enforce per-user uniqueness on the normalized trigger key (case-insensitive).
        Long duplicateId = findByTriggerKey(userId, triggerKey);
        BusinessException.assertTrue(duplicateId == null || duplicateId.equals(request.id()),
                ResponseMessageKey.SQL_SNIPPET_TRIGGER_EXISTS);

        SqlSnippet snippet = existing == null ? new SqlSnippet() : existing;
        if (existing == null) {
            // Enforce the per-user cap before inserting.
            BusinessException.assertTrue(countOwned(userId) < MAX_SNIPPETS,
                    ResponseMessageKey.SQL_SNIPPET_LIMIT);
            snippet.setUserId(userId);
            snippet.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
        }
        snippet.setName(blankToNull(request.name()));
        snippet.setTriggerKey(triggerKey);
        snippet.setTemplate(request.template());
        snippet.setEnabled(request.enabled() == null ? Boolean.TRUE : request.enabled());
        snippet.setUpdatedAt(LocalDateTime.now());

        if (existing == null) {
            snippet.setCreatedAt(LocalDateTime.now());
            snippetMapper.insert(snippet);
        } else {
            snippetMapper.updateById(snippet);
        }
        return toResponse(snippet);
    }

    @Override
    public void delete(Long id) {
        long userId = currentUserId();
        SqlSnippet existing = snippetMapper.selectById(id);
        BusinessException.assertNotNull(existing, ResponseMessageKey.SQL_SNIPPET_NOT_FOUND);
        BusinessException.assertTrue(existing.getUserId().equals(userId), ResponseMessageKey.SQL_SNIPPET_NOT_BELONG);
        snippetMapper.deleteById(id);
    }

    private List<SqlSnippet> ownedSnippets(long userId) {
        return snippetMapper.selectList(new LambdaQueryWrapper<SqlSnippet>()
                .eq(SqlSnippet::getUserId, userId)
                .orderByAsc(SqlSnippet::getSortOrder)
                .orderByAsc(SqlSnippet::getId));
    }

    private Long findByTriggerKey(long userId, String triggerKey) {
        SqlSnippet found = snippetMapper.selectOne(new LambdaQueryWrapper<SqlSnippet>()
                .eq(SqlSnippet::getUserId, userId)
                .eq(SqlSnippet::getTriggerKey, triggerKey));
        return found == null ? null : found.getId();
    }

    private long countOwned(long userId) {
        return snippetMapper.selectCount(new LambdaQueryWrapper<SqlSnippet>()
                .eq(SqlSnippet::getUserId, userId));
    }

    private long currentUserId() {
        return StpUtil.getLoginIdAsLong();
    }

    private static String normalizeTriggerKey(String triggerKey) {
        return triggerKey == null ? "" : triggerKey.trim().toLowerCase();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static List<SqlSnippetResponse> toResponses(List<SqlSnippet> snippets) {
        return snippets.stream().map(SqlSnippetServiceImpl::toResponse).toList();
    }

    private static SqlSnippetResponse toResponse(SqlSnippet snippet) {
        return new SqlSnippetResponse(snippet.getId(), snippet.getName(), snippet.getTriggerKey(),
                snippet.getTemplate(), Boolean.TRUE.equals(snippet.getEnabled()),
                snippet.getSortOrder() == null ? 0 : snippet.getSortOrder());
    }
}
