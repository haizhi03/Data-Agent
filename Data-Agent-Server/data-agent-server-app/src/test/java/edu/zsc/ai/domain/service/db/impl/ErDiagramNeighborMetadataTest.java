package edu.zsc.ai.domain.service.db.impl;

import edu.zsc.ai.domain.model.dto.request.db.ErDiagramNeighborsRequest;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErColumn;
import edu.zsc.ai.plugin.enums.DbType;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static edu.zsc.ai.domain.service.db.impl.ErDiagramNeighborsServiceImpl.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ErDiagramNeighborMetadataTest {
    private final Connection connection = mock(Connection.class);
    private final SqlCompletionMetadataCache cache = new SqlCompletionMetadataCache();

    @Test
    void dmPointLookupEscapesPatternAndChecksSchemaAndExactName() throws Exception {
        var metadata = metadata(DbType.DM);
        var seed = metadata.seed(new ErDiagramNeighborsRequest.Table("Instance", "TEAM_APP", "A_%!"));
        assertEquals(new TableId("Instance", "TEAM_APP", "A_%!"), seed);
        assertNull(metadata.seed(new ErDiagramNeighborsRequest.Table("OTHER", "TEAM_APP", "A_%!")));

        var jdbc = mock(DatabaseMetaData.class);
        var tables = mock(ResultSet.class);
        var primary = mock(ResultSet.class);
        var columns = mock(ResultSet.class);
        when(connection.getMetaData()).thenReturn(jdbc);
        when(jdbc.getSearchStringEscape()).thenReturn("!");
        when(jdbc.getTables(isNull(), eq("TEAM!_APP"), eq("A!_!%!!"), any(String[].class))).thenReturn(tables);
        when(tables.next()).thenReturn(true, true, false);
        when(tables.getString("TABLE_SCHEM")).thenReturn("SAME_NAME_OTHER_SCHEMA", "TEAM_APP");
        when(tables.getString("TABLE_NAME")).thenReturn("A_%!");
        when(tables.getString("REMARKS")).thenReturn("Seed");
        when(jdbc.getPrimaryKeys(null, "TEAM_APP", "A_%!")).thenReturn(primary);
        when(primary.next()).thenReturn(true, false);
        when(primary.getString("TABLE_SCHEM")).thenReturn("TEAM_APP");
        when(primary.getString("TABLE_NAME")).thenReturn("A_%!");
        when(primary.getString("COLUMN_NAME")).thenReturn("EXACT_COL");
        when(jdbc.getColumns(null, "TEAM!_APP", "A!_!%!!", null)).thenReturn(columns);
        when(columns.next()).thenReturn(true, true, false);
        when(columns.getString("TABLE_SCHEM")).thenReturn("TEAM_APP");
        when(columns.getString("TABLE_NAME")).thenReturn("ABCD", "A_%!");
        when(columns.getString("COLUMN_NAME")).thenReturn("EXACT_COL");
        when(columns.getString("TYPE_NAME")).thenReturn("VARCHAR");
        when(columns.getInt("COLUMN_SIZE")).thenReturn(25);

        var response = traverse(metadata, seed, Direction.BOTH, 0);
        assertFalse(response.metadataIncomplete());
        var table = response.tables().get(0);
        assertEquals("Seed", table.getComment());
        assertEquals(List.of("EXACT_COL"), table.getColumns().stream().map(ErColumn::getName).toList());
        assertTrue(table.getColumns().get(0).isPrimaryKey());
        assertEquals("VARCHAR(25)", table.getColumns().get(0).getTypeName());
        assertSame(metadata.table(seed), metadata.table(seed));
        verify(connection, never()).getSchema();
        verify(connection, never()).prepareStatement(anyString());
        verify(jdbc, times(1)).getColumns(null, "TEAM!_APP", "A!_!%!!", null);
    }

    @Test
    void partialPrimaryKeysAreRetriedImmediatelyAndOnlyHealthyMetadataIsCached() throws Exception {
        var metadata = metadata(DbType.DM);
        var seed = new TableId("Instance", "TEAM", "PARENT");
        var jdbc = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(jdbc);
        when(jdbc.getSearchStringEscape()).thenReturn("!");
        when(jdbc.getTables(isNull(), eq("TEAM"), eq("PARENT"), any(String[].class))).thenAnswer(call -> {
            var rows = mock(ResultSet.class);
            when(rows.next()).thenReturn(true, false);
            when(rows.getString("TABLE_SCHEM")).thenReturn("TEAM");
            when(rows.getString("TABLE_NAME")).thenReturn("PARENT");
            when(rows.getString("REMARKS")).thenReturn("");
            return rows;
        });
        var primary = mock(ResultSet.class);
        when(primary.next()).thenReturn(true, false);
        when(primary.getString("TABLE_SCHEM")).thenReturn("TEAM");
        when(primary.getString("TABLE_NAME")).thenReturn("PARENT");
        when(primary.getString("COLUMN_NAME")).thenReturn("ID");
        when(jdbc.getPrimaryKeys(null, "TEAM", "PARENT"))
                .thenThrow(new SQLException("transient primary-key failure")).thenReturn(primary);
        when(jdbc.getColumns(null, "TEAM", "PARENT", null)).thenAnswer(call -> {
            var rows = mock(ResultSet.class);
            when(rows.next()).thenReturn(true, false);
            when(rows.getString("TABLE_SCHEM")).thenReturn("TEAM");
            when(rows.getString("TABLE_NAME")).thenReturn("PARENT");
            when(rows.getString("COLUMN_NAME")).thenReturn("ID");
            when(rows.getString("TYPE_NAME")).thenReturn("INT");
            return rows;
        });

        var partial = traverse(metadata, seed, Direction.BOTH, 0);
        assertTrue(partial.metadataIncomplete());
        assertTrue(partial.tables().get(0).isMetadataIncomplete());
        assertFalse(partial.tables().get(0).getColumns().get(0).isPrimaryKey());

        var recovered = traverse(metadata, seed, Direction.BOTH, 0);
        assertFalse(recovered.metadataIncomplete());
        assertFalse(recovered.tables().get(0).isMetadataIncomplete());
        assertTrue(recovered.tables().get(0).getColumns().get(0).isPrimaryKey());
        assertSame(metadata.table(seed), metadata.table(seed));
        verify(jdbc, times(2)).getPrimaryKeys(null, "TEAM", "PARENT");
        verify(jdbc, times(2)).getColumns(null, "TEAM", "PARENT", null);
    }

    @Test
    void dmInboundQueryKeepsColumnOrderAndDoesNotConflateCrossSchemaOwners() throws Exception {
        var metadata = metadata(DbType.DM);
        var query = mock(PreparedStatement.class);
        when(connection.prepareStatement(contains("r.OWNER = ? AND r.TABLE_NAME = ?"))).thenReturn(query);
        var resultSet = rows(List.of(
                row("A", "SameTable", "TEAM", "PARENT", "FK_SHARED", "F2", "P1", 1),
                row("A", "SameTable", "TEAM", "PARENT", "FK_SHARED", "F1", "P2", 2),
                row("B", "SameTable", "TEAM", "PARENT", "FK_SHARED", "F3", "P3", 1)), false);
        when(query.executeQuery()).thenReturn(resultSet);

        var seed = new TableId("Instance", "TEAM", "PARENT");
        var result = metadata.keys(seed, Direction.INCOMING);
        assertFalse(result.incomplete());
        assertFalse(result.truncated());
        assertEquals(2, result.keys().size());
        var first = result.keys().get(0);
        assertEquals(new TableId("Instance", "A", "SameTable"), first.from());
        assertEquals(seed, first.to());
        assertEquals(List.of("F2", "F1"), first.fromColumns());
        assertEquals(List.of("P1", "P2"), first.toColumns());
        assertEquals("B", result.keys().get(1).from().schema());
        assertSame(result, metadata.keys(seed, Direction.INCOMING));
        verify(query).setString(1, "TEAM");
        verify(query).setString(2, "PARENT");
        verify(query).executeQuery();
    }

    @Test
    void mysqlOutgoingReadsPhysicalCrossCatalogKeysAndFlagsMalformedRows() throws Exception {
        var metadata = metadata(DbType.MYSQL);
        var query = mock(PreparedStatement.class);
        when(connection.prepareStatement(contains("BINARY k.TABLE_SCHEMA = BINARY ? AND BINARY k.TABLE_NAME = BINARY ?")))
                .thenReturn(query);
        var resultSet = rows(List.of(
                row("source", "Order", "Target", "Account", "FK_EXT", "a", "y", 1),
                row("source", "Order", "Target", "Account", "FK_EXT", "b", "x", 2),
                row("source", "Order", "Target", "Account", "FK_GAP", "a", "y", 2)), false);
        when(query.executeQuery()).thenReturn(resultSet);

        var seed = metadata.seed(new ErDiagramNeighborsRequest.Table("source", null, "Order"));
        var batch = metadata.keys(seed, Direction.OUTGOING);
        assertTrue(batch.incomplete());
        assertFalse(batch.truncated());
        assertEquals(List.of(new ForeignKey(seed, new TableId("Target", null, "Account"),
                "FK_EXT", List.of("a", "b"), List.of("y", "x"))), batch.keys());
        verify(query).setString(1, "source");
        verify(query).setString(2, "Order");
        verify(connection, never()).getCatalog();
    }

    @Test
    void mysqlSeedMatchesDatabaseAndUnderscoreNameWithoutJdbcCatalog() throws Exception {
        var metadata = metadata(DbType.MYSQL);
        var tables = mock(PreparedStatement.class);
        var columns = mock(PreparedStatement.class);
        when(connection.prepareStatement(startsWith("SELECT TABLE_COMMENT"))).thenReturn(tables);
        when(connection.prepareStatement(startsWith("SELECT COLUMN_NAME"))).thenReturn(columns);
        var tableRows = mock(ResultSet.class);
        when(tables.executeQuery()).thenReturn(tableRows);
        when(tableRows.next()).thenReturn(true);
        when(tableRows.getString(1)).thenReturn("orders");
        var columnRows = mock(ResultSet.class);
        when(columns.executeQuery()).thenReturn(columnRows);
        when(columnRows.next()).thenReturn(true, true, false);
        when(columnRows.getString("COLUMN_NAME")).thenReturn("id", "note");
        when(columnRows.getString("DATA_TYPE")).thenReturn("int", "varchar");
        when(columnRows.getString("COLUMN_KEY")).thenReturn("PRI", "");
        when(columnRows.getString("COLUMN_COMMENT")).thenReturn("", "remark");
        when(columnRows.getInt("CHARACTER_MAXIMUM_LENGTH")).thenReturn(0, 40);

        var seed = metadata.seed(new ErDiagramNeighborsRequest.Table("bird", null, "a_test"));
        assertEquals(new TableId("bird", null, "a_test"), seed);
        assertEquals(seed, metadata.seed(new ErDiagramNeighborsRequest.Table(null, "bird", "a_test")));
        var response = traverse(metadata, seed, Direction.BOTH, 0);
        var table = response.tables().get(0);
        assertEquals("bird", table.getCatalog());
        assertEquals("a_test", table.getName());
        assertEquals("orders", table.getComment());
        assertEquals(List.of("id", "note"), table.getColumns().stream().map(ErColumn::getName).toList());
        assertTrue(table.getColumns().get(0).isPrimaryKey());
        assertEquals("varchar(40)", table.getColumns().get(1).getTypeName());
        verify(tables).setString(1, "bird");
        verify(tables).setString(2, "a_test");
        verify(connection, never()).getMetaData();
    }

    @Test
    void failedOrInterruptedReadDoesNotBecomeAHealthyEmptyCacheEntry() throws Exception {
        var metadata = metadata(DbType.MYSQL);
        var query = mock(PreparedStatement.class);
        when(connection.prepareStatement(contains("BINARY k.REFERENCED_TABLE_SCHEMA = BINARY ?"))).thenReturn(query);
        var interrupted = rows(List.of(
                row("app", "Child", "shared", "Parent", "FK_COMPLETE", "a", "x", 1),
                row("app", "Child", "shared", "Parent", "FK_INTERRUPTED", "b", "x", 1)), true);
        var empty = rows(List.of(), false);
        when(query.executeQuery()).thenReturn(interrupted).thenReturn(empty);

        var seed = new TableId("shared", null, "Parent");
        var partial = metadata.keys(seed, Direction.INCOMING);
        assertTrue(partial.incomplete());
        assertEquals(List.of("FK_COMPLETE"), partial.keys().stream().map(ForeignKey::name).toList());
        var healthy = metadata.keys(seed, Direction.INCOMING);
        assertFalse(healthy.incomplete());
        assertTrue(healthy.keys().isEmpty());
        verify(query, times(2)).executeQuery();
    }

    @Test
    void rowLimitNeverReturnsHalfOfACompositeKey() throws Exception {
        var metadata = metadata(DbType.DM);
        var query = mock(PreparedStatement.class);
        when(connection.prepareStatement(contains("c.OWNER = ? AND c.TABLE_NAME = ?"))).thenReturn(query);
        var data = new ArrayList<Object[]>();
        for (int i = 0; i < ErDiagramNeighborMetadata.FK_ROW_LIMIT - 1; i++) {
            data.add(row("TEAM", "CHILD", "TEAM", "PARENT", "FK_" + i, "A", "X", 1));
        }
        data.add(row("TEAM", "CHILD", "TEAM", "PARENT", "FK_BOUNDED", "B", "X", 1));
        data.add(row("TEAM", "CHILD", "TEAM", "PARENT", "FK_BOUNDED", "C", "Y", 2));
        var resultSet = rows(data, false);
        when(query.executeQuery()).thenReturn(resultSet);

        var batch = metadata.keys(new TableId("Instance", "TEAM", "CHILD"), Direction.OUTGOING);
        assertTrue(batch.truncated());
        assertFalse(batch.incomplete());
        assertEquals(ErDiagramNeighborMetadata.FK_ROW_LIMIT - 1, batch.keys().size());
        assertTrue(batch.keys().stream().noneMatch(key -> key.name().equals("FK_BOUNDED")));
        verify(query).setMaxRows(ErDiagramNeighborMetadata.FK_ROW_LIMIT + 1);
    }

    private ErDiagramNeighborMetadata metadata(DbType type) {
        var active = new ActiveConnectionRegistry.ActiveConnection(mock(DataSource.class),
                1L, 1L, 41L, type.getCode(), type == DbType.DM ? "dm-8" : "mysql-8",
                null, null, null, null, null, null);
        return new ErDiagramNeighborMetadata(active, connection, type, "Instance", cache);
    }

    private static Object[] row(Object... columns) {
        return columns;
    }

    private static ResultSet rows(List<Object[]> values, boolean failAtEnd) throws SQLException {
        var rows = mock(ResultSet.class);
        var index = new AtomicInteger(-1);
        when(rows.next()).thenAnswer(call -> {
            boolean more = index.incrementAndGet() < values.size();
            if (!more && failAtEnd) {
                throw new SQLException("driver interrupted while reading keys");
            }
            return more;
        });
        when(rows.getString(anyInt())).thenAnswer(call -> values.get(index.get())[call.<Integer>getArgument(0) - 1]);
        when(rows.getInt(anyInt())).thenAnswer(call -> values.get(index.get())[call.<Integer>getArgument(0) - 1]);
        return rows;
    }
}
