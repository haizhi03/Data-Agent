package edu.zsc.ai.domain.service.ai.impl;

import edu.zsc.ai.config.ai.ErQueryFocusModelInjector;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.CustomChatMemoryStore;
import edu.zsc.ai.common.enums.ai.MessageStatusEnum;
import edu.zsc.ai.config.ai.AgentManager;
import edu.zsc.ai.config.ai.AgentSkillConfig;
import edu.zsc.ai.config.ai.AgentToolConfig;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.AiModelProperties;
import edu.zsc.ai.config.ai.LangChain4jConfig;
import edu.zsc.ai.config.ai.TerminalToolResultPolicy;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.domain.mapper.ai.AiMessageMapper;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import edu.zsc.ai.domain.service.agent.systemprompt.SystemPromptManager;
import edu.zsc.ai.domain.service.ai.AiConversationService;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiMessageServicePostgresIntegrationTest {

    @Test
    void appendCompressRetryAndReloadPreserveStableRecords() throws Exception {
        assumeTrue(Boolean.getBoolean("memory.db.test"));
        String schema = "memory_it_" + System.nanoTime();
        executeMaster("CREATE SCHEMA \"" + schema + "\"");
        System.setProperty("memory.test.schema", schema);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(PersistenceConfig.class);
            context.registerBean(AiMessageServiceImpl.class);
            context.refresh();
            edu.zsc.ai.domain.service.ai.AiMessageService service =
                    context.getBean(edu.zsc.ai.domain.service.ai.AiMessageService.class);
            List<ChatMessage> initial = List.of(
                    UserMessage.from("u1"), AiMessage.from("a1"), UserMessage.from("u2"));
            service.replaceConversationMessages(1L, initial);
            List<Long> originalIds = ids(service.getByConversationIdOrderByCreatedAtAsc(1L));

            ChatMessage firstSummary = summary("first");
            service.replaceConversationMessages(1L, List.of(firstSummary, initial.get(2)));
            List<StoredChatMessage> compressed = service.getByConversationIdOrderByCreatedAtAsc(1L);
            assertEquals(MessageStatusEnum.COMPRESSED.getCode(), compressed.get(0).getStatus());
            assertEquals(MessageStatusEnum.COMPRESSED.getCode(), compressed.get(1).getStatus());
            assertEquals(originalIds.get(2), compressed.get(2).getId());
            long firstSummaryId = compressed.get(3).getId();
            assertEquals(1L, StoredChatMessageCodec.readCompressionMetadata(compressed.get(3).getData())
                    .orElseThrow().summaryVersion());

            ChatMessage latest = UserMessage.from("latest correction");
            List<ChatMessage> appended = List.of(firstSummary, initial.get(2), latest);
            service.appendConversationMessages(1L, appended);
            service.appendConversationMessages(1L, appended);
            assertEquals(5, service.getByConversationIdOrderByCreatedAtAsc(1L).size());
            assertEquals(firstSummaryId, service.getByConversationIdOrderByCreatedAtAsc(1L).get(3).getId());

            CustomChatMemoryStore store = new CustomChatMemoryStore(
                    service, mock(AiConversationService.class), mock(ChatMemoryCompressor.class));
            assertEquals(appended, store.getMessages("1:1:model"));

            ChatMessage secondSummary = summary("second");
            service.replaceConversationMessages(1L, List.of(secondSummary, latest));
            List<StoredChatMessage> reloaded = service.getByConversationIdOrderByCreatedAtAsc(1L);
            assertEquals(6, reloaded.size());
            assertEquals(firstSummaryId, reloaded.get(3).getId());
            assertEquals(MessageStatusEnum.COMPRESSED.getCode(), reloaded.get(3).getStatus());
            assertEquals(2L, StoredChatMessageCodec.readCompressionMetadata(reloaded.get(5).getData())
                    .orElseThrow().summaryVersion());
            assertEquals(List.of(secondSummary, latest), store.getMessages("1:1:model"));

            Callable<Void> retry = () -> {
                service.appendConversationMessages(1L, List.of(secondSummary, latest));
                return null;
            };
            var executor = Executors.newFixedThreadPool(2);
            try {
                executor.invokeAll(List.of(retry, retry));
            } finally {
                executor.shutdownNow();
            }
            assertEquals(6, service.getByConversationIdOrderByCreatedAtAsc(1L).size());
        } finally {
            executeMaster("DROP SCHEMA IF EXISTS \"" + schema + "\" CASCADE");
            System.clearProperty("memory.test.schema");
        }
    }

    @Test
    void automaticCompressionAllowsFrameworkResponseToAppend() throws Exception {
        assumeTrue(Boolean.getBoolean("memory.db.test"));
        String schema = "memory_it_" + System.nanoTime();
        executeMaster("CREATE SCHEMA \"" + schema + "\"");
        System.setProperty("memory.test.schema", schema);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(PersistenceConfig.class);
            context.registerBean(AiMessageServiceImpl.class);
            context.refresh();
            edu.zsc.ai.domain.service.ai.AiMessageService service =
                    context.getBean(edu.zsc.ai.domain.service.ai.AiMessageService.class);
            edu.zsc.ai.domain.service.ai.CompressionService compressionService =
                    mock(edu.zsc.ai.domain.service.ai.CompressionService.class);
            org.mockito.Mockito.when(compressionService.compress(org.mockito.ArgumentMatchers.any(),
                            org.mockito.ArgumentMatchers.nullable(String.class)))
                    .thenReturn(new edu.zsc.ai.domain.service.ai.model.CompressionResult(
                            "## Current handoff\n- 任务：continue", 100, 20));
            ChatMemoryCompressor compressor = new ChatMemoryCompressor(
                    mock(AiConversationService.class), service, compressionService,
                    mock(org.springframework.context.ApplicationEventPublisher.class), modelCatalog());
            CustomChatMemoryStore store = new CustomChatMemoryStore(
                    service, mock(AiConversationService.class), compressor);
            List<dev.langchain4j.model.chat.request.ChatRequest> modelRequests = new java.util.ArrayList<>();
            dev.langchain4j.model.chat.StreamingChatModel model =
                    new dev.langchain4j.model.chat.StreamingChatModel() {
                        @Override
                        public void chat(dev.langchain4j.model.chat.request.ChatRequest request,
                                         dev.langchain4j.model.chat.response.StreamingChatResponseHandler handler) {
                            modelRequests.add(request);
                            handler.onCompleteResponse(dev.langchain4j.model.chat.response.ChatResponse.builder()
                                    .aiMessage(AiMessage.from("response"))
                                    .finishReason(dev.langchain4j.model.output.FinishReason.STOP)
                                    .build());
                        }
                    };
            AgentManager manager = agentManager(store, compressor, model);
            String memoryId = "1:1:qwen3.6-max-preview";
            store.updateMessages(memoryId, List.of(
                    UserMessage.from("u1" + "context".repeat(400)),
                    UserMessage.from("u2" + "context".repeat(400)),
                    UserMessage.from("u3" + "context".repeat(400)),
                    UserMessage.from("u4" + "context".repeat(400))));

            manager.reActAgentProvider().getAgent("qwen3.6-max-preview", "zh", "agent").agent()
                    .chat(memoryId, "latest user", dev.langchain4j.invocation.InvocationParameters.from(Map.of()))
                    .onCompleteResponse(ignored -> { })
                    .onError(error -> { throw new AssertionError(error); })
                    .start();

            List<ChatMessage> reloaded = store.getMessages(memoryId);
            assertTrue(reloaded.stream().anyMatch(ChatMemoryCompressor::isCompactionContextMessage));
            assertTrue(reloaded.stream().anyMatch(message -> message instanceof AiMessage ai
                    && "response".equals(ai.text())));

            List<Long> persistedIds = ids(service.getByConversationIdOrderByCreatedAtAsc(1L));
            compressor.forgetConversation(1L);
            manager.reActAgentProvider().getAgent("qwen3.6-max-preview", "zh", "agent").agent()
                    .chat(memoryId, "continue after reopening", dev.langchain4j.invocation.InvocationParameters.from(Map.of()))
                    .onCompleteResponse(ignored -> { })
                    .onError(error -> { throw new AssertionError(error); })
                    .start();

            var secondRequest = modelRequests.get(1);
            assertEquals(SystemMessage.from("system policy"), secondRequest.messages().get(0));
            assertTrue(secondRequest.messages().stream().anyMatch(ChatMemoryCompressor::isCompactionContextMessage));
            assertTrue(secondRequest.messages().stream().anyMatch(message -> message instanceof UserMessage user
                    && user.singleText().equals("continue after reopening")));
            assertTrue(ids(service.getByConversationIdOrderByCreatedAtAsc(1L)).containsAll(persistedIds));
            assertTrue(store.getMessages(memoryId).stream().noneMatch(message -> message.equals(SystemMessage.from("system policy"))));
        } finally {
            edu.zsc.ai.context.AgentRequestContext.clear();
            executeMaster("DROP SCHEMA IF EXISTS \"" + schema + "\" CASCADE");
            System.clearProperty("memory.test.schema");
        }
    }

    @Test
    void slowBackgroundExtractionDoesNotBlockForegroundWritesAndReleasesWorkerLock() throws Exception {
        assumeTrue(Boolean.getBoolean("memory.db.test"));
        String schema = "memory_it_" + System.nanoTime();
        executeMaster("CREATE SCHEMA \"" + schema + "\"");
        System.setProperty("memory.test.schema", schema);
        var executor = Executors.newFixedThreadPool(2);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(PersistenceConfig.class);
            context.registerBean(AiMessageServiceImpl.class);
            context.registerBean(edu.zsc.ai.config.ai.MemoryProperties.class);
            context.registerBean(edu.zsc.ai.domain.service.ai.autowrite.ConversationMemoryAdvisoryLockService.class);
            context.refresh();
            var service = context.getBean(edu.zsc.ai.domain.service.ai.AiMessageService.class);
            var guard = context.getBean(edu.zsc.ai.domain.service.ai.autowrite.ConversationMemoryAdvisoryLockService.class);
            service.replaceConversationMessages(1L, List.of(UserMessage.from("first")));
            var worker = executor.submit(() -> guard.tryRunWithConversationLock(1L, () -> {
                org.junit.jupiter.api.Assertions.assertFalse(
                        org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),
                        "A model call must not run inside a database transaction");
                entered.countDown();
                try {
                    assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(error);
                }
            }));
            try {
                assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
                org.junit.jupiter.api.Assertions.assertFalse(guard.tryRunWithConversationLock(1L,
                        () -> org.junit.jupiter.api.Assertions.fail("Duplicate background job must be excluded")));
                long started = System.nanoTime();
                var save = executor.submit(() -> service.replaceConversationMessages(1L,
                        List.of(UserMessage.from("first"), UserMessage.from("next user message"))));
                save.get(2, java.util.concurrent.TimeUnit.SECONDS);
                System.out.println("Foreground save while memory worker is paused: "
                        + (System.nanoTime() - started) / 1_000_000 + "ms");
                assertEquals(2, service.getByConversationIdOrderByCreatedAtAsc(1L).size());
                org.junit.jupiter.api.Assertions.assertFalse(worker.isDone(), "Writer must still be paused during foreground save");
            } finally {
                release.countDown();
            }
            assertTrue(worker.get(3, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(guard.tryRunWithConversationLock(1L, () -> { }));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> guard.tryRunWithConversationLock(1L, () -> { throw new IllegalStateException("generation failed"); }));
            assertTrue(guard.tryRunWithConversationLock(1L, () -> { }), "Failed jobs must release their session lock");
        } finally {
            release.countDown();
            executor.shutdownNow();
            executeMaster("DROP SCHEMA IF EXISTS \"" + schema + "\" CASCADE");
            System.clearProperty("memory.test.schema");
        }
    }

    @Test
    void extractionRepairCommitsAndStaleSourceCannotOverwriteMemory() throws Exception {
        assumeTrue(Boolean.getBoolean("memory.db.test"));
        String schema = "memory_it_" + System.nanoTime();
        executeMaster("CREATE SCHEMA \"" + schema + "\"");
        System.setProperty("memory.test.schema", schema);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(PersistenceConfig.class);
            context.registerBean(AiMessageServiceImpl.class);
            context.registerBean(edu.zsc.ai.config.ai.MemoryProperties.class);
            context.registerBean(edu.zsc.ai.domain.service.ai.autowrite.ConversationMemoryAdvisoryLockService.class);
            var embedding = mock(dev.langchain4j.model.embedding.EmbeddingModel.class);
            @SuppressWarnings("unchecked")
            dev.langchain4j.store.embedding.EmbeddingStore<dev.langchain4j.data.segment.TextSegment> store =
                    mock(dev.langchain4j.store.embedding.EmbeddingStore.class);
            context.registerBean(MemoryServiceImpl.class, () -> new MemoryServiceImpl(store, embedding,
                    new edu.zsc.ai.config.ai.MemoryProperties(),
                    mock(edu.zsc.ai.domain.service.ai.AiConversationMemoryCursorService.class)));
            context.refresh();
            var messages = context.getBean(edu.zsc.ai.domain.service.ai.AiMessageService.class);
            var memories = context.getBean(edu.zsc.ai.domain.service.ai.MemoryService.class);
            var guard = context.getBean(edu.zsc.ai.domain.service.ai.autowrite.ConversationMemoryAdvisoryLockService.class);
            edu.zsc.ai.context.RequestContext.set(edu.zsc.ai.context.RequestContextInfo.builder()
                    .userId(1L).conversationId(1L).build());
            messages.replaceConversationMessages(1L, List.of(UserMessage.from("看看有关 player 的表")));
            var evidence = messages.getByConversationIdOrderByCreatedAtAsc(1L);
            var source = new edu.zsc.ai.domain.service.ai.model.MemoryWriteContext(
                    evidence, List.of(), false, 0, evidence.get(0).getId(), null);
            String valid = """
                    {"currentTask":{"goal":"查看 player 表","status":"ACTIVE","summary":"等待查询"},
                     "activeScope":{"primaryObjects":[],"scopeConfidence":"WORKING"},
                     "resolvedMilestones":[],"highPriorityCandidates":[],"userConfirmedFacts":[],
                     "verifiedFindings":[],"decisionPriorities":[],"openQuestions":[]}
                    """;
            var model = mock(dev.langchain4j.model.chat.ChatModel.class);
            org.mockito.Mockito.when(model.chat(org.mockito.ArgumentMatchers.any(dev.langchain4j.model.chat.request.ChatRequest.class)))
                    .thenReturn(memoryResponse(valid.replace("ACTIVE", "INVALID")), memoryResponse(valid));
            AiModelCatalog catalog = modelCatalog();
            var writer = new edu.zsc.ai.domain.service.ai.autowrite.ConversationMemoryWriterImpl(
                    catalog, memories, mock(ModelRuntime.class), Map.of(catalog.defaultModelName(), model),
                    new edu.zsc.ai.agent.memory.context.RequestContextPreparer(),
                    new edu.zsc.ai.domain.service.ai.workingmemory.ConversationWorkingMemoryValidator());
            assertTrue(guard.tryRunWithConversationLock(1L, () -> writer.writeMemory(source, 1L, 1L)));
            var saved = memories.getConversationWorkingMemory(1L, 1L);
            org.junit.jupiter.api.Assertions.assertNotNull(saved);
            assertTrue(saved.getContent().contains("查看 player 表"));
            // A new user message arrives after extraction captured its source boundary.
            messages.replaceConversationMessages(1L, List.of(UserMessage.from("看看有关 player 的表"), UserMessage.from("改看 orders")));
            org.junit.jupiter.api.Assertions.assertThrows(edu.zsc.ai.domain.exception.BusinessException.class,
                    () -> guard.tryRunWithConversationLock(1L, () -> writer.writeMemory(source, 1L, 1L)));
            assertEquals(saved.getUpdatedAt(), memories.getConversationWorkingMemory(1L, 1L).getUpdatedAt());
            var currentEvidence = messages.getByConversationIdOrderByCreatedAtAsc(1L);
            var current = new edu.zsc.ai.domain.service.ai.model.MemoryWriteContext(currentEvidence,
                    List.of(), false, 0, currentEvidence.get(1).getId(), saved.getUpdatedAt());
            org.mockito.Mockito.when(model.chat(org.mockito.ArgumentMatchers.any(dev.langchain4j.model.chat.request.ChatRequest.class)))
                    .thenReturn(memoryResponse(valid.replace("player", "orders")));
            assertTrue(guard.tryRunWithConversationLock(1L, () -> writer.writeMemory(current, 1L, 1L)));
            assertTrue(memories.getConversationWorkingMemory(1L, 1L).getContent().contains("查看 orders 表"));
            org.mockito.Mockito.verify(embedding, org.mockito.Mockito.never()).embed(org.mockito.ArgumentMatchers.anyString());
        } finally {
            edu.zsc.ai.context.RequestContext.clear();
            executeMaster("DROP SCHEMA IF EXISTS \"" + schema + "\" CASCADE");
            System.clearProperty("memory.test.schema");
        }
    }

    @Test
    void memoryAndCursorCommitAtomicallyAndManualEditNeverSkipsEvidence() throws Exception {
        assumeTrue(Boolean.getBoolean("memory.db.test"));
        String schema = "memory_it_" + System.nanoTime();
        executeMaster("CREATE SCHEMA \"" + schema + "\"");
        System.setProperty("memory.test.schema", schema);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(PersistenceConfig.class);
            context.registerBean(AiMessageServiceImpl.class);
            @SuppressWarnings("unchecked")
            dev.langchain4j.store.embedding.EmbeddingStore<dev.langchain4j.data.segment.TextSegment> embeddings =
                    mock(dev.langchain4j.store.embedding.EmbeddingStore.class);
            context.registerBean(MemoryServiceImpl.class, () -> new MemoryServiceImpl(embeddings,
                    mock(dev.langchain4j.model.embedding.EmbeddingModel.class), new edu.zsc.ai.config.ai.MemoryProperties(),
                    mock(edu.zsc.ai.domain.service.ai.AiConversationMemoryCursorService.class)));
            context.refresh();
            var messages = context.getBean(edu.zsc.ai.domain.service.ai.AiMessageService.class);
            var memories = context.getBean(edu.zsc.ai.domain.service.ai.MemoryService.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            edu.zsc.ai.context.RequestContext.set(edu.zsc.ai.context.RequestContextInfo.builder().userId(1L).conversationId(1L).build());
            messages.replaceConversationMessages(1L, List.of(UserMessage.from("只统计已支付玩家"), AiMessage.from("收到")));
            var raw = messages.getActiveMessagesForAutoWrite(1L);
            long boundary = raw.get(raw.size() - 1).getId();
            Long cursorId = jdbc.queryForObject("INSERT INTO ai_conversation_memory_cursor (user_id, conversation_id) VALUES (1,1) RETURNING id", Long.class);
            var batch = new edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit(cursorId, null, boundary, boundary,
                    edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit.hash(raw), java.time.LocalDateTime.now());
            String valid = """
                    {"currentTask":{"goal":"玩家分析","status":"ACTIVE","summary":"仅统计已支付玩家"},
                     "activeScope":{"primaryObjects":[],"scopeConfidence":"WORKING"},"verifiedFindings":[]}
                    """;
            var request = edu.zsc.ai.domain.model.dto.request.ai.MemoryMutationRequest.builder()
                    .operation("CREATE").scope("CONVERSATION").memoryType("WORKFLOW_CONSTRAINT")
                    .subType("CONVERSATION_WORKING_MEMORY").content(valid).expectedWorkingMemoryAbsent(true)
                    .batchCommit(batch).build();
            jdbc.execute("ALTER TABLE ai_conversation_memory_cursor ADD CONSTRAINT reject_cursor CHECK (last_processed_message_id IS NULL)");
            org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                    () -> memories.mutateAgentMemory(request));
            assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM ai_memory", Long.class));
            org.junit.jupiter.api.Assertions.assertNull(jdbc.queryForObject("SELECT last_processed_message_id FROM ai_conversation_memory_cursor", Long.class));
            jdbc.execute("ALTER TABLE ai_conversation_memory_cursor DROP CONSTRAINT reject_cursor");
            memories.mutateAgentMemory(request);
            assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM ai_memory", Long.class));
            assertEquals(boundary, jdbc.queryForObject("SELECT last_processed_message_id FROM ai_conversation_memory_cursor", Long.class));
            var saved = memories.getConversationWorkingMemory(1L, 1L);
            messages.replaceConversationMessages(1L, List.of(UserMessage.from("只统计已支付玩家"), AiMessage.from("收到"),
                    UserMessage.from("再按月份分组"), AiMessage.from("收到")));
            var rest = messages.getMessagesForAutoWriteAfter(1L, boundary);
            long next = rest.get(rest.size() - 1).getId();
            var started = java.time.LocalDateTime.now().minusSeconds(1);
            jdbc.update("UPDATE ai_memory SET source_type = 'MANUAL', updated_at = ?", java.time.LocalDateTime.now());
            request.setBatchCommit(new edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit(cursorId, boundary, next, next,
                    edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit.hash(rest), started));
            request.setExpectedWorkingMemoryAbsent(false);
            request.setExpectedWorkingMemoryUpdatedAt(saved.getUpdatedAt().toString());
            org.junit.jupiter.api.Assertions.assertThrows(edu.zsc.ai.domain.exception.BusinessException.class,
                    () -> memories.mutateAgentMemory(request));
            assertEquals(boundary, jdbc.queryForObject("SELECT last_processed_message_id FROM ai_conversation_memory_cursor", Long.class));
            // Retry from the same evidence boundary using the current manual snapshot.
            saved = memories.getConversationWorkingMemory(1L, 1L);
            request.setExpectedWorkingMemoryUpdatedAt(saved.getUpdatedAt().toString());
            request.setBatchCommit(new edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit(cursorId, boundary, next, next,
                    edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit.hash(rest), java.time.LocalDateTime.now().plusSeconds(1)));
            memories.mutateAgentMemory(request);
            assertEquals(next, jdbc.queryForObject("SELECT last_processed_message_id FROM ai_conversation_memory_cursor", Long.class));
            var toolCall = dev.langchain4j.agent.tool.ToolExecutionRequest.builder().id("evidence-sql").name("executeSelectSql")
                    .arguments("{\"connectionId\":7,\"databaseName\":\"app_core\",\"schemaName\":\"public\",\"sqls\":[\"select count(*) from player\"]}").build();
            jdbc.update("INSERT INTO ai_stored_chat_message (conversation_id, role, data, status) VALUES (1,'AI',?,0)",
                    StoredChatMessageCodec.serialize(AiMessage.from(toolCall)));
            Long evidenceId = jdbc.queryForObject("INSERT INTO ai_stored_chat_message (conversation_id, role, data, status) "
                            + "VALUES (1,'TOOL_EXECUTION_RESULT',?,0) RETURNING id", Long.class,
                    StoredChatMessageCodec.serialize(dev.langchain4j.data.message.ToolExecutionResultMessage.from(
                            "evidence-sql", "executeSelectSql", "{\"success\":true,\"rows\":[[12804]]}")));
            assertEquals(2, memories.loadEvidenceMessages(List.of(evidenceId)).size());
            edu.zsc.ai.context.RequestContext.set(edu.zsc.ai.context.RequestContextInfo.builder().userId(2L).conversationId(1L).build());
            assertTrue(memories.loadEvidenceMessages(List.of(evidenceId)).isEmpty(), "Evidence must respect conversation ownership");
            edu.zsc.ai.context.RequestContext.set(edu.zsc.ai.context.RequestContextInfo.builder().userId(1L).conversationId(1L).build());
            String withFact = valid.replace("\"verifiedFindings\":[]", "\"verifiedFindings\":[{\"priority\":\"P0\","
                    + "\"finding\":\"玩家数\",\"exactValue\":\"12804\",\"scopeRef\":\"app_core.player\","
                    + "\"verifiedFrom\":\"SQL_RESULT\",\"sourceMessageId\":" + evidenceId + ",\"toolResultId\":\"evidence-sql\"}]");
            var factRequest = edu.zsc.ai.domain.model.dto.request.ai.MemoryMutationRequest.builder()
                    .operation("CREATE").scope("CONVERSATION").memoryType("WORKFLOW_CONSTRAINT")
                    .subType("CONVERSATION_WORKING_MEMORY").content(withFact).build();
            memories.mutateAgentMemory(factRequest);
            var validated = memories.getConversationWorkingMemory(1L, 1L).getWorkingMemoryJson();
            assertTrue(validated.contains("\"sourceMessageId\":" + evidenceId));
            assertTrue(validated.contains("\"connectionId\":7"));
            assertTrue(validated.contains("\"requiresRevalidation\":true"));
            factRequest.setContent(withFact.replace("12804", "12084"));
            org.junit.jupiter.api.Assertions.assertThrows(edu.zsc.ai.domain.exception.BusinessException.class,
                    () -> memories.mutateAgentMemory(factRequest));
            assertEquals(validated, memories.getConversationWorkingMemory(1L, 1L).getWorkingMemoryJson());
            // Compaction never removes unseen originals from the extractor's source stream.
            jdbc.update("UPDATE ai_stored_chat_message SET status = ? WHERE id = ?",
                    MessageStatusEnum.COMPRESSED.getCode(), raw.get(0).getId());
            jdbc.update("INSERT INTO ai_stored_chat_message (conversation_id, role, data, status) VALUES (1,'SYSTEM',?,0)",
                    StoredChatMessageCodec.serialize(summary("derived summary")));
            assertEquals(6, messages.getActiveMessagesForAutoWrite(1L).size());
            assertEquals(raw.get(0).getId(), messages.getActiveMessagesForAutoWrite(1L).get(0).getId());
            var rule = new edu.zsc.ai.domain.model.dto.request.ai.MemoryCreateRequest();
            rule.setMemoryType("BUSINESS_RULE"); rule.setSubType("DOMAIN_RULE"); rule.setScope("USER");
            rule.setContent("仅统计已支付订单"); rule.setConnectionId(7L); rule.setDatabaseName("db_a"); rule.setSchemaName("public");
            var bound = memories.createManualMemory(rule);
            edu.zsc.ai.context.RequestContext.set(edu.zsc.ai.context.RequestContextInfo.builder().userId(1L).conversationId(1L)
                    .connectionId(7L).catalog("db_b").schema("public").build());
            org.junit.jupiter.api.Assertions.assertThrows(edu.zsc.ai.domain.exception.BusinessException.class,
                    () -> memories.getMemoryForCurrentDataScope(bound.getId()));
            var edit = new edu.zsc.ai.domain.model.dto.request.ai.MemoryUpdateRequest();
            edit.setMemoryType("BUSINESS_RULE"); edit.setSubType("DOMAIN_RULE"); edit.setContent("仅统计已支付订单");
            edit.setClearDataScope(true);
            memories.updateMemory(bound.getId(), edit);
            org.junit.jupiter.api.Assertions.assertNull(jdbc.queryForObject("SELECT connection_id FROM ai_memory WHERE id = ?", Long.class, bound.getId()));
            org.junit.jupiter.api.Assertions.assertNull(jdbc.queryForObject("SELECT database_name FROM ai_memory WHERE id = ?", String.class, bound.getId()));

        } finally {
            edu.zsc.ai.context.RequestContext.clear();
            executeMaster("DROP SCHEMA IF EXISTS \"" + schema + "\" CASCADE");
            System.clearProperty("memory.test.schema");
        }
    }

    private dev.langchain4j.model.chat.response.ChatResponse memoryResponse(String json) {
        return dev.langchain4j.model.chat.response.ChatResponse.builder().aiMessage(AiMessage.from(json))
                .finishReason(dev.langchain4j.model.output.FinishReason.STOP).build();
    }

    private AgentManager agentManager(CustomChatMemoryStore store,
                                      ChatMemoryCompressor compressor,
                                      dev.langchain4j.model.chat.StreamingChatModel model) {
        AgentToolConfig tools = mock(AgentToolConfig.class);
        org.mockito.Mockito.when(tools.resolveMainTools(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        org.mockito.Mockito.when(tools.buildToolBundle(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new AgentToolConfig.ToolBundle(Map.of(), Set.of()));
        AgentSkillConfig skills = mock(AgentSkillConfig.class);
        org.mockito.Mockito.when(skills.resolveAvailableSkills(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        SystemPromptManager prompts = mock(SystemPromptManager.class);
        org.mockito.Mockito.when(prompts.render(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new edu.zsc.ai.domain.service.agent.prompt.PromptRenderResult<>(
                        "system policy", Map.of(), 2, "test"));
        edu.zsc.ai.config.ai.model.ResolvedModelConfig config =
                mock(edu.zsc.ai.config.ai.model.ResolvedModelConfig.class);
        org.mockito.Mockito.when(config.maxContextTokens()).thenReturn(10_000);
        org.mockito.Mockito.when(config.memoryThreshold()).thenReturn(1);
        org.mockito.Mockito.when(config.options()).thenReturn(
                new edu.zsc.ai.config.ai.model.ResolvedModelConfig.EffectiveOptions(
                        edu.zsc.ai.config.ai.model.MultiProviderProperties.ThinkingMode.DISABLED,
                        null, null, 1_024));
        edu.zsc.ai.config.ai.model.ModelRunSnapshot run = new edu.zsc.ai.config.ai.model.ModelRunSnapshot(
                Map.of(edu.zsc.ai.config.ai.model.ModelPurpose.MAIN_CHAT, config), 64);
        edu.zsc.ai.context.AgentRequestContext.set(edu.zsc.ai.context.AgentRequestContextInfo.builder()
                .modelRunSnapshot(run).build());
        ModelRuntime runtime = mock(ModelRuntime.class);
        org.mockito.Mockito.when(runtime.enabled()).thenReturn(true);
        org.mockito.Mockito.when(runtime.streaming(edu.zsc.ai.config.ai.model.ModelPurpose.MAIN_CHAT))
                .thenReturn(model);
        return new AgentManager(
                new LangChain4jConfig(store).chatMemoryProvider(),
                tools, Map.of(), List.of(), skills, prompts,
                new TerminalToolResultPolicy(), runtime, compressor,
                new edu.zsc.ai.agent.memory.context.RequestContextPreparer(), modelCatalog(),
                passthroughErQueryFocusInjector());
    }

    private AiModelCatalog modelCatalog() {
        AiModelCatalog catalog = new AiModelCatalog(new AiModelProperties());
        catalog.initialize();
        return catalog;
    }

    private List<Long> ids(List<StoredChatMessage> messages) {
        return messages.stream().map(StoredChatMessage::getId).toList();
    }

    private ChatMessage summary(String body) {
        return SystemMessage.from("This Data-Agent conversation continues from compacted context. Use the summary below as prior-task state for database and tool work.\n\nSummary:\n"
                + body + "\n\nRecent messages are preserved verbatim after this compaction context.\n\n"
                + "Resume the conversation directly from the latest user message. Do not mention this compaction context.");
    }

    private static void executeMaster(String sql) throws Exception {
        try (var connection = DriverManager.getConnection(url(), user(), password());
             var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String url() {
        return System.getProperty("memory.db.url", "jdbc:postgresql://localhost:5433/data_agent");
    }

    private static String user() {
        return System.getProperty("memory.db.user", "postgres");
    }

    private static String password() {
        return System.getProperty("memory.db.password", "postgres");
    }

    @Configuration
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = AiMessageMapper.class)
    static class PersistenceConfig {

        @Bean
        DataSource dataSource() throws Exception {
            String schema = System.getProperty("memory.test.schema");
            try (var connection = DriverManager.getConnection(url(), user(), password());
                 var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE \"" + schema + "\".ai_stored_chat_message ("
                        + "id BIGSERIAL PRIMARY KEY, conversation_id BIGINT NOT NULL, role VARCHAR(32) NOT NULL,"
                        + "token_count INTEGER DEFAULT 0, data TEXT NOT NULL, status SMALLINT NOT NULL DEFAULT 0,"
                        + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
                statement.execute("CREATE INDEX ON \"" + schema + "\".ai_stored_chat_message (conversation_id, created_at, id)");
                statement.execute("CREATE TABLE \"" + schema + "\".ai_memory ("
                        + "id BIGSERIAL PRIMARY KEY, user_id BIGINT, conversation_id BIGINT, scope VARCHAR(32),"
                        + "connection_id BIGINT, database_name VARCHAR(255), schema_name VARCHAR(255), "
                        + "memory_type VARCHAR(64), sub_type VARCHAR(64), source_type VARCHAR(32), title TEXT,"
                        + "content TEXT, working_memory_json TEXT, reason TEXT, enable SMALLINT, access_count INTEGER, last_accessed_at TIMESTAMP,"
                        + "created_at TIMESTAMP, updated_at TIMESTAMP)");
                statement.execute("CREATE TABLE \"" + schema + "\".ai_conversation_memory_cursor (id BIGSERIAL PRIMARY KEY, "
                        + "user_id BIGINT NOT NULL, conversation_id BIGINT NOT NULL UNIQUE, last_processed_message_id BIGINT, "
                        + "last_processed_at TIMESTAMP, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
                statement.execute("CREATE TABLE \"" + schema + "\".ai_conversation (id BIGINT PRIMARY KEY, user_id BIGINT)");
                statement.execute("INSERT INTO \"" + schema + "\".ai_conversation VALUES (1,1)");
            }
            String schemaUrl = url() + (url().contains("?") ? "&" : "?") + "currentSchema=" + schema;
            return new DriverManagerDataSource(schemaUrl, user(), password());
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            com.baomidou.mybatisplus.core.MybatisConfiguration configuration =
                    new com.baomidou.mybatisplus.core.MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

    }

    private static ErQueryFocusModelInjector passthroughErQueryFocusInjector() {
        ErQueryFocusModelInjector injector = mock(ErQueryFocusModelInjector.class);
        when(injector.inject(any())).thenAnswer(invocation -> invocation.getArgument(0));
        return injector;
    }
}
