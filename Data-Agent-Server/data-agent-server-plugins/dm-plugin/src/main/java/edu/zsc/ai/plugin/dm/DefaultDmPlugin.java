package edu.zsc.ai.plugin.dm;

import edu.zsc.ai.plugin.base.AbstractDatabasePlugin;
import edu.zsc.ai.plugin.capability.ColumnManager;
import edu.zsc.ai.plugin.capability.CommandExecutor;
import edu.zsc.ai.plugin.capability.ConnectionManager;
import edu.zsc.ai.plugin.capability.ConstraintManager;
import edu.zsc.ai.plugin.capability.FunctionManager;
import edu.zsc.ai.plugin.capability.IndexManager;
import edu.zsc.ai.plugin.capability.ProcedureManager;
import edu.zsc.ai.plugin.capability.SchemaManager;
import edu.zsc.ai.plugin.capability.SequenceManager;
import edu.zsc.ai.plugin.capability.SqlCompleter;
import edu.zsc.ai.plugin.capability.SqlSplitter;
import edu.zsc.ai.plugin.capability.SqlAnalyzer;
import edu.zsc.ai.plugin.capability.SqlValidator;
import edu.zsc.ai.plugin.capability.SqlIdentifierEscaper;
import edu.zsc.ai.plugin.capability.TableManager;
import edu.zsc.ai.plugin.capability.TableStructureManager;
import edu.zsc.ai.plugin.capability.TriggerManager;
import edu.zsc.ai.plugin.capability.ViewManager;
import edu.zsc.ai.plugin.connection.ConnectionConfig;
import edu.zsc.ai.plugin.dm.constant.DmKeywords;
import edu.zsc.ai.plugin.dm.executor.DmSqlExecutor;
import edu.zsc.ai.plugin.dm.manager.DmColumnManager;
import edu.zsc.ai.plugin.dm.manager.DmConstraintManager;
import edu.zsc.ai.plugin.dm.manager.DmConnectionManager;
import edu.zsc.ai.plugin.dm.manager.DmFunctionManager;
import edu.zsc.ai.plugin.dm.manager.DmIndexManager;
import edu.zsc.ai.plugin.dm.manager.DmProcedureManager;
import edu.zsc.ai.plugin.dm.manager.DmSequenceManager;
import edu.zsc.ai.plugin.dm.manager.DmTableManager;
import edu.zsc.ai.plugin.dm.manager.DmTableStructureManager;
import edu.zsc.ai.plugin.dm.manager.DmTriggerManager;
import edu.zsc.ai.plugin.dm.manager.DmViewManager;
import edu.zsc.ai.plugin.dm.support.DmMetadataSupport;
import edu.zsc.ai.plugin.dm.support.DmCompletionMetadata;
import edu.zsc.ai.plugin.dm.support.DmObjectQuerySupport;
import edu.zsc.ai.plugin.driver.MavenCoordinates;
import edu.zsc.ai.plugin.model.command.sql.SqlCommandRequest;
import edu.zsc.ai.plugin.model.command.sql.SqlCommandResult;
import edu.zsc.ai.plugin.model.db.TableRowValue;
import edu.zsc.ai.plugin.model.metadata.ColumnMetadata;
import edu.zsc.ai.plugin.model.metadata.ConstraintMetadata;
import edu.zsc.ai.plugin.model.metadata.FunctionMetadata;
import edu.zsc.ai.plugin.model.metadata.IndexMetadata;
import edu.zsc.ai.plugin.model.metadata.ProcedureMetadata;
import edu.zsc.ai.plugin.model.metadata.SequenceMetadata;
import edu.zsc.ai.plugin.model.metadata.TriggerMetadata;
import edu.zsc.ai.plugin.model.structure.StructurePreview;
import edu.zsc.ai.plugin.model.structure.TableStructure;
import edu.zsc.ai.plugin.dm.parser.DmCompletionParser;
import edu.zsc.ai.plugin.dm.parser.DmSqlParser;
import edu.zsc.ai.plugin.dm.util.DmIdentifierEscaper;
import edu.zsc.ai.plugin.dm.value.DmValueProcessor;
import edu.zsc.ai.plugin.model.sql.CompletionContext;
import edu.zsc.ai.plugin.model.sql.CompletionFunctionCatalog;
import edu.zsc.ai.plugin.model.sql.CompletionRoutine;
import edu.zsc.ai.plugin.model.sql.CompletionSynonym;
import edu.zsc.ai.plugin.model.sql.SqlType;
import edu.zsc.ai.plugin.model.sql.SqlValidationResult;
import edu.zsc.ai.plugin.model.sql.SqlScriptAnalysis;
import edu.zsc.ai.plugin.value.JdbcValueContext;
import edu.zsc.ai.plugin.value.ValueProcessor;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Base class for DM (达梦) database plugins.
 * Wires together all DM capability managers.
 */
public abstract class DefaultDmPlugin extends AbstractDatabasePlugin
        implements ConnectionManager, CommandExecutor<SqlCommandRequest, SqlCommandResult>,
        SchemaManager, TableManager, ViewManager, ColumnManager, IndexManager,
        FunctionManager, ProcedureManager, TriggerManager, SqlSplitter, SqlValidator, SqlAnalyzer,
        SqlCompleter, SqlIdentifierEscaper, ValueProcessor, SequenceManager, ConstraintManager,
        TableStructureManager {

    private final ConnectionManager connectionManager = new DmConnectionManager(
            this::getDriverClassName,
            this::getJdbcUrlTemplate,
            this::getDefaultPort
    );
    private final DmSqlExecutor sqlExecutor = new DmSqlExecutor();
    private final DmMetadataSupport metadataSupport = new DmMetadataSupport();
    private final DmObjectQuerySupport objectQuerySupport = new DmObjectQuerySupport();
    private final DmCompletionMetadata completionMetadata = new DmCompletionMetadata(objectQuerySupport);
    private final TableManager tableManager = new DmTableManager(metadataSupport);
    private final ViewManager viewManager = new DmViewManager(metadataSupport);
    private final ColumnManager columnManager = new DmColumnManager(metadataSupport);
    private final IndexManager indexManager = new DmIndexManager(objectQuerySupport);
    private final FunctionManager functionManager = new DmFunctionManager(objectQuerySupport);
    private final ProcedureManager procedureManager = new DmProcedureManager(objectQuerySupport);
    private final TriggerManager triggerManager = new DmTriggerManager(objectQuerySupport);
    private final SequenceManager sequenceManager = new DmSequenceManager(objectQuerySupport);
    private final ConstraintManager constraintManager = new DmConstraintManager(objectQuerySupport);
    private final TableStructureManager tableStructureManager = new DmTableStructureManager(metadataSupport, objectQuerySupport);

    @Override
    public boolean supportDatabase() {
        return false;
    }

    @Override
    public boolean supportSchema() {
        return true;
    }

    protected abstract String getDriverClassName();

    protected String getJdbcUrlTemplate() {
        return "jdbc:dm://%s:%d";
    }

    protected int getDefaultPort() {
        return 5236;
    }

    @Override
    public MavenCoordinates getDriverMavenCoordinates(String driverVersion) {
        String version = (driverVersion != null && !driverVersion.isEmpty()) ? driverVersion : "8.1.3.140";
        return new MavenCoordinates(
                "com.dameng",
                "DmJdbcDriver18",
                version
        );
    }

    // ========== SchemaManager ==========

    /**
     * DM has no catalog concept; the catalog argument (a placeholder coming from the
     * explorer tree) is ignored. System schemas (SYS*) are sorted last.
     */
    @Override
    public List<String> getSchemas(Connection connection, String catalog) {
        try {
            List<String> list = new ArrayList<>();
            try (ResultSet rs = connection.getMetaData().getSchemas()) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_SCHEM");
                    if (name != null && !name.isBlank()) {
                        list.add(name);
                    }
                }
            }
            list.sort((a, b) -> {
                boolean sysA = a.toUpperCase().startsWith("SYS");
                boolean sysB = b.toUpperCase().startsWith("SYS");
                if (sysA != sysB) {
                    return sysA ? 1 : -1;
                }
                return a.compareToIgnoreCase(b);
            });
            return list;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to list schemas: " + e.getMessage(), e);
        }
    }

    // ========== ConnectionManager ==========

    @Override
    public Connection connect(ConnectionConfig config) {
        return connectionManager.connect(config);
    }

    @Override
    public boolean testConnection(ConnectionConfig config) {
        return connectionManager.testConnection(config);
    }

    @Override
    public void closeConnection(Connection connection) {
        connectionManager.closeConnection(connection);
    }

    @Override
    public DatabaseMetaData getMetaData(Connection connection) {
        return connectionManager.getMetaData(connection);
    }

    @Override
    public String getDatabaseProductVersion(Connection connection) {
        return connectionManager.getDatabaseProductVersion(connection);
    }

    @Override
    public String getDbmsInfo(Connection connection) {
        return connectionManager.getDbmsInfo(connection);
    }

    @Override
    public String getDriverInfo(Connection connection) {
        return connectionManager.getDriverInfo(connection);
    }

    // ========== CommandExecutor ==========

    @Override
    public SqlCommandResult executeCommand(SqlCommandRequest command) {
        return sqlExecutor.executeCommand(command);
    }

    // ========== SqlSplitter ==========

    @Override
    public List<String> split(String sql) {
        return DmSqlParser.INSTANCE.split(sql);
    }

    @Override
    public SqlValidationResult validate(String sql) {
        return DmSqlParser.INSTANCE.validate(sql);
    }

    @Override
    public SqlType classifySql(String sql) {
        return DmSqlParser.INSTANCE.classifySql(sql);
    }

    @Override
    public boolean isTransactionControl(String sql) {
        return DmSqlParser.INSTANCE.isTransactionControl(sql);
    }

    @Override
    public SqlScriptAnalysis analyze(String sql) {
        return DmSqlParser.INSTANCE.analyze(sql);
    }

    // ========== SqlCompleter ==========

    @Override
    public CompletionContext analyzeCompletionContext(String sql, int cursorOffset) {
        return DmCompletionParser.INSTANCE.analyze(sql, cursorOffset);
    }

    @Override
    public List<String> completionKeywords() {
        return DmKeywords.KEYWORDS;
    }

    @Override
    public List<String> completionFunctions() {
        return DmKeywords.FUNCTIONS;
    }

    @Override
    public java.util.Set<String> reservedWords() {
        return DmKeywords.RESERVED_WORDS;
    }

    @Override
    public String identifierInsertText(String name, boolean quoted) {
        return DmIdentifierEscaper.getInstance().completionIdentifier(name, quoted, reservedWords());
    }

    @Override
    public List<edu.zsc.ai.plugin.model.sql.CompletionFunction> functionTemplates() {
        return DmKeywords.functionTemplates();
    }

    @Override
    public CompletionFunctionCatalog functionCatalog(Connection connection) {
        return completionMetadata.functions(connection);
    }
    @Override
    public List<String> completionPackages(Connection connection, String schema) {
        return completionMetadata.packages(connection, schema);
    }
    @Override
    public List<CompletionRoutine> completionPackageMembers(Connection connection, String schema, String packageName) {
        return completionMetadata.members(connection, schema, packageName);
    }
    @Override
    public List<CompletionSynonym> completionSynonyms(Connection connection, String schema) {
        return completionMetadata.synonyms(connection, schema);
    }
    @Override
    public String completionSchema(Connection connection, String schema) {
        return objectQuerySupport.resolveSchema(connection, schema);
    }

    @Override
    public String escapeIdentifier(String identifier) {
        return DmIdentifierEscaper.getInstance().escapeIdentifier(identifier);
    }

    @Override
    public String quoteIdentifier(String identifier) {
        return DmIdentifierEscaper.getInstance().quoteIdentifier(identifier);
    }

    @Override
    public String escapeStringLiteral(String value) {
        return DmIdentifierEscaper.getInstance().escapeStringLiteral(value);
    }

    @Override
    public String escapeLikePattern(String pattern) {
        return DmIdentifierEscaper.getInstance().escapeLikePattern(pattern);
    }

    @Override
    public Object getJdbcValue(JdbcValueContext context) throws SQLException {
        return DmValueProcessor.INSTANCE.getJdbcValue(context);
    }

    // ========== TableManager ==========

    @Override
    public String getTableComment(Connection connection, String catalog, String schema, String tableName) {
        return tableManager.getTableComment(connection, catalog, schema, tableName);
    }

    @Override
    public Map<String, String> getTableComments(Connection connection, String catalog, String schema) {
        return tableManager.getTableComments(connection, catalog, schema);
    }

    @Override
    public void updateTableComment(Connection connection, String catalog, String schema,
                                   String tableName, String comment) {
        tableManager.updateTableComment(connection, catalog, schema, tableName, comment);
    }

    @Override
    public String getTableDdl(Connection connection, String catalog, String schema, String tableName) {
        return tableManager.getTableDdl(connection, catalog, schema, tableName);
    }

    @Override
    public void deleteTable(Connection connection, String catalog, String schema, String tableName) {
        tableManager.deleteTable(connection, catalog, schema, tableName);
    }

    @Override
    public void renameTable(Connection connection, String catalog, String schema,
                            String tableName, String newTableName) {
        tableManager.renameTable(connection, catalog, schema, tableName, newTableName);
    }

    @Override
    public SqlCommandResult getTableData(Connection connection, String catalog, String schema,
                                         String tableName, int offset, int pageSize) {
        return tableManager.getTableData(connection, catalog, schema, tableName, offset, pageSize);
    }

    @Override
    public long getTableDataCount(Connection connection, String catalog, String schema, String tableName) {
        return tableManager.getTableDataCount(connection, catalog, schema, tableName);
    }

    @Override
    public SqlCommandResult getTableData(Connection connection, String catalog, String schema, String tableName,
                                         int offset, int pageSize, String whereClause,
                                         String orderByColumn, String orderByDirection) {
        return tableManager.getTableData(connection, catalog, schema, tableName, offset, pageSize,
                whereClause, orderByColumn, orderByDirection);
    }

    @Override
    public long getTableDataCount(Connection connection, String catalog, String schema,
                                  String tableName, String whereClause) {
        return tableManager.getTableDataCount(connection, catalog, schema, tableName, whereClause);
    }

    @Override
    public SqlCommandResult insertRow(Connection connection, String catalog, String schema, String tableName,
                                      List<TableRowValue> values) {
        return tableManager.insertRow(connection, catalog, schema, tableName, values);
    }

    @Override
    public SqlCommandResult deleteRow(Connection connection, String catalog, String schema, String tableName,
                                      List<TableRowValue> matchValues, boolean force) {
        return tableManager.deleteRow(connection, catalog, schema, tableName, matchValues, force);
    }

    @Override
    public SqlCommandResult updateRow(Connection connection, String catalog, String schema, String tableName,
                                      List<TableRowValue> setValues, List<TableRowValue> matchValues,
                                      boolean force) {
        return tableManager.updateRow(connection, catalog, schema, tableName, setValues, matchValues, force);
    }

    @Override
    public String previewInsertRowSql(String catalog, String schema, String tableName,
                                      List<TableRowValue> values) {
        return tableManager.previewInsertRowSql(catalog, schema, tableName, values);
    }

    @Override
    public String previewUpdateRowSql(String catalog, String schema, String tableName,
                                      List<TableRowValue> setValues, List<TableRowValue> matchValues) {
        return tableManager.previewUpdateRowSql(catalog, schema, tableName, setValues, matchValues);
    }

    @Override
    public String previewDeleteRowSql(String catalog, String schema, String tableName,
                                      List<TableRowValue> matchValues) {
        return tableManager.previewDeleteRowSql(catalog, schema, tableName, matchValues);
    }

    // ========== ViewManager ==========

    @Override
    public String getViewDdl(Connection connection, String catalog, String schema, String viewName) {
        return viewManager.getViewDdl(connection, catalog, schema, viewName);
    }

    @Override
    public void deleteView(Connection connection, String catalog, String schema, String viewName) {
        viewManager.deleteView(connection, catalog, schema, viewName);
    }

    @Override
    public SqlCommandResult getViewData(Connection connection, String catalog, String schema,
                                        String viewName, int offset, int pageSize) {
        return viewManager.getViewData(connection, catalog, schema, viewName, offset, pageSize);
    }

    @Override
    public long getViewDataCount(Connection connection, String catalog, String schema, String viewName) {
        return viewManager.getViewDataCount(connection, catalog, schema, viewName);
    }

    @Override
    public SqlCommandResult getViewData(Connection connection, String catalog, String schema, String viewName,
                                        int offset, int pageSize, String whereClause,
                                        String orderByColumn, String orderByDirection) {
        return viewManager.getViewData(connection, catalog, schema, viewName, offset, pageSize,
                whereClause, orderByColumn, orderByDirection);
    }

    @Override
    public long getViewDataCount(Connection connection, String catalog, String schema,
                                 String viewName, String whereClause) {
        return viewManager.getViewDataCount(connection, catalog, schema, viewName, whereClause);
    }

    // ========== ColumnManager ==========

    @Override
    public List<ColumnMetadata> getColumns(Connection connection, String catalog, String schema, String tableOrViewName) {
        return columnManager.getColumns(connection, catalog, schema, tableOrViewName);
    }

    // ========== IndexManager ==========

    @Override
    public List<IndexMetadata> getIndexes(Connection connection, String catalog, String schema, String tableName) {
        return indexManager.getIndexes(connection, catalog, schema, tableName);
    }

    @Override
    public TableStructure load(Connection connection, String catalog, String schema, String tableName) {
        return tableStructureManager.load(connection, catalog, schema, tableName);
    }

    @Override
    public StructurePreview preview(String catalog, String schema, TableStructure baseline, TableStructure draft) {
        return tableStructureManager.preview(catalog, schema, baseline, draft);
    }

    @Override
    public edu.zsc.ai.plugin.model.structure.StructureTypeRules typeRules() {
        return tableStructureManager.typeRules();
    }

    // ========== FunctionManager ==========

    @Override
    public List<FunctionMetadata> getFunctions(Connection connection, String catalog, String schema) {
        return functionManager.getFunctions(connection, catalog, schema);
    }

    @Override
    public List<FunctionMetadata> searchFunctions(Connection connection, String catalog, String schema, String functionNamePattern) {
        return functionManager.searchFunctions(connection, catalog, schema, functionNamePattern);
    }

    @Override
    public long countFunctions(Connection connection, String catalog, String schema, String functionNamePattern) {
        return functionManager.countFunctions(connection, catalog, schema, functionNamePattern);
    }

    @Override
    public String getFunctionDdl(Connection connection, String catalog, String schema, String functionName) {
        return functionManager.getFunctionDdl(connection, catalog, schema, functionName);
    }

    @Override
    public void deleteFunction(Connection connection, String catalog, String schema, String functionName) {
        functionManager.deleteFunction(connection, catalog, schema, functionName);
    }

    // ========== ProcedureManager ==========

    @Override
    public List<ProcedureMetadata> getProcedures(Connection connection, String catalog, String schema) {
        return procedureManager.getProcedures(connection, catalog, schema);
    }

    @Override
    public List<ProcedureMetadata> searchProcedures(Connection connection, String catalog, String schema,
                                                    String procedureNamePattern) {
        return procedureManager.searchProcedures(connection, catalog, schema, procedureNamePattern);
    }

    @Override
    public long countProcedures(Connection connection, String catalog, String schema, String procedureNamePattern) {
        return procedureManager.countProcedures(connection, catalog, schema, procedureNamePattern);
    }

    @Override
    public String getProcedureDdl(Connection connection, String catalog, String schema, String procedureName) {
        return procedureManager.getProcedureDdl(connection, catalog, schema, procedureName);
    }

    @Override
    public void deleteProcedure(Connection connection, String catalog, String schema, String procedureName) {
        procedureManager.deleteProcedure(connection, catalog, schema, procedureName);
    }

    // ========== TriggerManager ==========

    @Override
    public List<TriggerMetadata> getTriggers(Connection connection, String catalog, String schema, String tableName) {
        return triggerManager.getTriggers(connection, catalog, schema, tableName);
    }

    @Override
    public String getTriggerDdl(Connection connection, String catalog, String schema, String triggerName) {
        return triggerManager.getTriggerDdl(connection, catalog, schema, triggerName);
    }

    @Override
    public void deleteTrigger(Connection connection, String catalog, String schema, String triggerName) {
        triggerManager.deleteTrigger(connection, catalog, schema, triggerName);
    }

    // ========== SequenceManager ==========

    @Override
    public List<SequenceMetadata> getSequences(Connection connection, String catalog, String schema) {
        return sequenceManager.getSequences(connection, catalog, schema);
    }

    @Override
    public String getSequenceDdl(Connection connection, String catalog, String schema, String sequenceName) {
        return sequenceManager.getSequenceDdl(connection, catalog, schema, sequenceName);
    }

    @Override
    public void deleteSequence(Connection connection, String catalog, String schema, String sequenceName) {
        sequenceManager.deleteSequence(connection, catalog, schema, sequenceName);
    }

    // ========== ConstraintManager ==========

    @Override
    public List<ConstraintMetadata> getConstraints(Connection connection, String catalog,
                                                   String schema, String tableName) {
        return constraintManager.getConstraints(connection, catalog, schema, tableName);
    }

    @Override
    public String getConstraintDdl(Connection connection, String catalog, String schema, String constraintName) {
        return constraintManager.getConstraintDdl(connection, catalog, schema, constraintName);
    }

    @Override
    public void deleteConstraint(Connection connection, String catalog, String schema,
                                 String tableName, String constraintName) {
        constraintManager.deleteConstraint(connection, catalog, schema, tableName, constraintName);
    }
}
