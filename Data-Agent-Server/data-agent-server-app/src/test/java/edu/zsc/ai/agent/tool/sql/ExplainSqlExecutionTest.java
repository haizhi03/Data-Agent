package edu.zsc.ai.agent.tool.sql;

import edu.zsc.ai.agent.tool.error.AgentToolExecuteException;
import edu.zsc.ai.agent.tool.error.ToolErrorCode;
import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.plan.ExplainPlanService;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.common.enums.ai.ToolNameEnum;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import edu.zsc.ai.domain.model.context.DbContext;
import edu.zsc.ai.domain.model.dto.response.db.ExecuteSqlResponse;
import edu.zsc.ai.domain.service.db.ConnectionAccessService;
import edu.zsc.ai.domain.service.db.ConnectionService;
import edu.zsc.ai.domain.service.db.SqlExecutionOptions;
import edu.zsc.ai.domain.service.db.SqlExecutionService;
import edu.zsc.ai.domain.service.db.impl.ActiveConnectionRegistry;
import edu.zsc.ai.plugin.capability.SqlValidator;
import edu.zsc.ai.plugin.manager.DefaultPluginManager;
import edu.zsc.ai.plugin.model.sql.SqlType;
import edu.zsc.ai.plugin.model.sql.SqlValidationResult;
import edu.zsc.ai.plugin.model.transaction.BatchMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExplainSqlExecutionTest {

    private static final String PLUGIN = "fixture-plugin";
    private static final DbContext DB = new DbContext(1L, "catalog", "schema");

    private final SqlExecutionService execution = mock(SqlExecutionService.class);
    private final SqlValidator validator = mock(SqlValidator.class);
    private final ConnectionAccessService access = mock(ConnectionAccessService.class);
    private MockedStatic<ActiveConnectionRegistry> connections;
    private MockedStatic<DefaultPluginManager> plugins;

    @BeforeEach
    void setup() {
        connections = mockStatic(ActiveConnectionRegistry.class);
        plugins = mockStatic(DefaultPluginManager.class);
        var manager = mock(DefaultPluginManager.class);
        plugins.when(DefaultPluginManager::getInstance).thenReturn(manager);
        when(manager.supportsSqlValidationByPluginId(PLUGIN)).thenReturn(true);
        when(manager.getSqlValidatorByPluginId(PLUGIN)).thenReturn(validator);
        AgentRequestContext.set(AgentRequestContextInfo.builder().agentMode(AgentModeEnum.EXPLAIN.getCode()).build());
    }

    @AfterEach
    void cleanup() {
        AgentRequestContext.clear();
        plugins.close();
        connections.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mysql", "dm"})
    void plansUseTheServerGeneratedPrefixAndTheValidatedStatement(String dialect) {
        activate(dialect);
        String sql = "SELECT id FROM items";
        when(validator.validate(sql)).thenReturn(valid(SqlType.SELECT));
        when(execution.executeBatchSql(eq(DB), eq(List.of("EXPLAIN " + sql)), eq(BatchMode.STEPWISE),
                any(SqlExecutionOptions.class))).thenReturn(List.of(ExecuteSqlResponse.builder().success(true).build()));

        assertTrue(explain(sql + "; -- end of selection").isSuccess());
        verify(execution).executeBatchSql(DB, List.of("EXPLAIN " + sql), BatchMode.STEPWISE,
                new SqlExecutionOptions(10_000, null, null));
    }

    @Test
    void bothExplainEntrypointsRejectAnExplicitExplainStatement() {
        activate("mysql");
        String sql = "EXPLAIN SELECT id FROM items";
        when(validator.validate(sql)).thenReturn(valid(SqlType.EXPLAIN));

        assertEquals(ToolErrorCode.PRECONDITION_FAILED,
                assertThrows(AgentToolExecuteException.class, () -> explain(sql)).getErrorCode());
        assertEquals(ToolErrorCode.SCOPE_VIOLATION,
                assertThrows(AgentToolExecuteException.class, () -> read(sql)).getErrorCode());
        verifyNoInteractions(execution);
    }

    @Test
    void bothExplainEntrypointsRejectMySqlExecutableComments() {
        activate("mysql");
        String sql = "SELECT /*!80000 1 + */ 1";

        assertEquals(ToolErrorCode.SCOPE_VIOLATION,
                assertThrows(AgentToolExecuteException.class, () -> explain(sql)).getErrorCode());
        assertEquals(ToolErrorCode.SCOPE_VIOLATION,
                assertThrows(AgentToolExecuteException.class, () -> read(sql)).getErrorCode());
        verifyNoInteractions(execution);
    }

    @Test
    void splitsQueriesWithoutDiscardingHintsOrSplittingQuotedSemicolons() {
        activate("mysql");
        String first = "SELECT /*+ MAX_EXECUTION_TIME(1000) */ ';'";
        String second = "SELECT 2";
        when(validator.validate(first)).thenReturn(valid(SqlType.SELECT));
        when(validator.validate(second)).thenReturn(valid(SqlType.SELECT));
        when(execution.executeBatchSql(DB, List.of(first, second))).thenReturn(List.of());

        read(first + "; " + second + "; -- trailing note");

        verify(execution).executeBatchSql(DB, List.of(first, second));
    }

    private void activate(String dialect) {
        var active = new ActiveConnectionRegistry.ActiveConnection(null, 1L, 1L, DB.connectionId(),
                dialect, PLUGIN, DB.catalog(), DB.schema(), null, null, null, null);
        connections.when(() -> ActiveConnectionRegistry.getAnyActiveConnection(DB.connectionId()))
                .thenReturn(Optional.of(active));
    }

    private static SqlValidationResult valid(SqlType type) {
        return SqlValidationResult.valid(type, List.of(), List.of());
    }

    private AgentExplainPlanResult explain(String sql) {
        var service = new ExplainPlanService(execution, access, mock(ConnectionService.class), new ExplainPlanCache());
        return service.explain(new ExplainPlanService.PlanRequest(DB.connectionId(), DB.catalog(), DB.schema(),
                sql, false, null, ToolNameEnum.EXPLAIN_PLAN));
    }

    private void read(String sql) {
        new ExecuteSqlTool(execution, null, null, access)
                .executeSelectSql(DB.connectionId(), DB.catalog(), DB.schema(), List.of(sql), null);
    }
}
