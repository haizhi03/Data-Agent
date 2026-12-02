package edu.zsc.ai.domain.model.dto.request.ai;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class MemoryMutationRequest {

    private String operation;

    private Long memoryId;

    private String scope;

    /** Database binding; language/format preferences remain global. */
    private Boolean clearDataScope;
    private Long connectionId;
    private String databaseName;
    private String schemaName;


    private String memoryType;

    private String subType;

    private String title;

    private String content;

    private String reason;

    private String expectedWorkingMemoryUpdatedAt;

    private Boolean expectedWorkingMemoryAbsent;

    /** Latest source message observed by a background extraction. Checked under the save lock. */
    private Long expectedProcessedMessageId;

    private edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit batchCommit;
}
