package edu.zsc.ai.domain.model.entity.db;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * User-defined SQL snippet (DBX-style). Persisted per user so snippets sync across devices.
 *
 * @author Data-Agent
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("sql_snippet")
public class SqlSnippet {

    /** Primary key. */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** Associated system user ID, references sys_users.id. */
    private Long userId;

    /** Display name shown in the completion list; empty falls back to the trigger key. */
    private String name;

    /** Prefix that matches the completion candidate; normalized to lowercase and unique per user. */
    private String triggerKey;

    /** SQL body inserted on accept; uses {@code ${n:default}} placeholder syntax. */
    private String template;

    /** Whether the snippet is active without deleting it. */
    private Boolean enabled;

    /** Ordering hint within the user's snippet list. */
    private Integer sortOrder;

    /** Creation time. */
    private LocalDateTime createdAt;

    /** Update time. */
    private LocalDateTime updatedAt;
}
