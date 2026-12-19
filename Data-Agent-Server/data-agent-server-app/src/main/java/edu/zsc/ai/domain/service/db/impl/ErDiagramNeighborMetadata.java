package edu.zsc.ai.domain.service.db.impl;

import edu.zsc.ai.domain.model.context.DbContext;
import edu.zsc.ai.domain.model.dto.request.db.ErDiagramNeighborsRequest;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErColumn;
import edu.zsc.ai.plugin.enums.DbType;
import edu.zsc.ai.plugin.manager.DefaultPluginManager;
import edu.zsc.ai.plugin.model.metadata.ColumnMetadata;
import edu.zsc.ai.plugin.model.metadata.IndexMetadata;
import lombok.extern.slf4j.Slf4j;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static edu.zsc.ai.domain.service.db.impl.ErDiagramNeighborsServiceImpl.*;

/** Point lookups against the same dictionaries used by the DM and MySQL plugins. */
@Slf4j
final class ErDiagramNeighborMetadata implements Metadata {
    static final int FK_ROW_LIMIT = 4096;
    private static final String MYSQL_KEYS = """
            SELECT k.TABLE_SCHEMA, k.TABLE_NAME, k.REFERENCED_TABLE_SCHEMA, k.REFERENCED_TABLE_NAME,
                   k.CONSTRAINT_NAME, k.COLUMN_NAME, k.REFERENCED_COLUMN_NAME, k.ORDINAL_POSITION
            FROM information_schema.KEY_COLUMN_USAGE k
            WHERE k.REFERENCED_TABLE_NAME IS NOT NULL AND %s = BINARY ? AND %s = BINARY ?
            ORDER BY BINARY k.TABLE_SCHEMA, BINARY k.TABLE_NAME, BINARY k.CONSTRAINT_NAME, k.ORDINAL_POSITION
            """;
    private static final String MYSQL_TABLE = """
            SELECT TABLE_COMMENT FROM information_schema.TABLES
            WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND TABLE_TYPE = 'BASE TABLE'
            """;
    private static final String MYSQL_COLUMNS = """
            SELECT COLUMN_NAME, DATA_TYPE, COLUMN_KEY, COLUMN_COMMENT,
                   CHARACTER_MAXIMUM_LENGTH, NUMERIC_PRECISION, NUMERIC_SCALE
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
            ORDER BY ORDINAL_POSITION
            """;
    private static final String DM_KEYS = """
            SELECT c.OWNER, c.TABLE_NAME, c.R_OWNER, r.TABLE_NAME,
                   c.CONSTRAINT_NAME, cc.COLUMN_NAME, rc.COLUMN_NAME, cc.POSITION
            FROM ALL_CONSTRAINTS c
            LEFT JOIN ALL_CONS_COLUMNS cc ON cc.OWNER = c.OWNER AND cc.CONSTRAINT_NAME = c.CONSTRAINT_NAME
            LEFT JOIN ALL_CONSTRAINTS r ON r.OWNER = c.R_OWNER AND r.CONSTRAINT_NAME = c.R_CONSTRAINT_NAME
            LEFT JOIN ALL_CONS_COLUMNS rc ON rc.OWNER = r.OWNER AND rc.CONSTRAINT_NAME = r.CONSTRAINT_NAME
                   AND rc.POSITION = cc.POSITION
            WHERE c.CONSTRAINT_TYPE = 'R' AND %s = ? AND %s = ?
            ORDER BY c.OWNER, c.TABLE_NAME, c.CONSTRAINT_NAME, cc.POSITION
            """;

    private final ActiveConnectionRegistry.ActiveConnection active;
    private final Connection connection;
    private final DbType type;
    private final String pseudoCatalog;
    private final SqlCompletionMetadataCache cache;

    ErDiagramNeighborMetadata(ActiveConnectionRegistry.ActiveConnection active, Connection connection, DbType type,
                              String pseudoCatalog, SqlCompletionMetadataCache cache) {
        this.active = active;
        this.connection = connection;
        this.type = type;
        this.pseudoCatalog = pseudoCatalog;
        this.cache = cache;
    }

    TableId seed(ErDiagramNeighborsRequest.Table requested) throws SQLException {
        String catalog = present(requested.catalog()) ? requested.catalog() : null;
        String schema = present(requested.schema()) ? requested.schema() : null;
        if (type == DbType.DM) {
            if (catalog != null && !catalog.equals(pseudoCatalog)) {
                return null;
            }
            if (schema == null) {
                var completer = DefaultPluginManager.getInstance().getSqlCompleterByPluginId(active.pluginId());
                schema = completer == null ? connection.getSchema() : completer.completionSchema(connection, null);
            }
            return present(schema) ? new TableId(pseudoCatalog, schema, requested.name()) : null;
        }
        if (catalog != null && schema != null && !catalog.equals(schema)) {
            return null;
        }
        String database = catalog != null ? catalog : schema != null ? schema : connection.getCatalog();
        return present(database) ? new TableId(database, null, requested.name()) : null;
    }

    @Override
    public TableDetails table(TableId id) {
        try {
            return cached(id, "erNeighborTable", () -> {
                TableDetails details = readTable(id);
                if (details != null && details.incomplete()) {
                    // Return useful columns without caching a transient metadata failure.
                    throw new PartialTable(details);
                }
                return details;
            });
        } catch (PartialTable e) {
            return e.details;
        } catch (RuntimeException e) {
            log.debug("ER neighborhood table metadata unavailable for connection {}", active.dbConnectionId(), e);
            return new TableDetails("", List.of(), true);
        }
    }

    private TableDetails readTable(TableId id) throws SQLException {
        if (type != DbType.DM) {
            return readMysqlTable(id);
        }
        DatabaseMetaData jdbc = connection.getMetaData();
        String catalog = null;
        String escape = jdbc.getSearchStringEscape();
        String schema = literalPattern(id.schema(), escape);
        String name = literalPattern(id.name(), escape);
        String comment = null;
        try (ResultSet tables = jdbc.getTables(catalog, schema, name, new String[]{"TABLE"})) {
            while (tables.next()) {
                if (matches(id, tables)) {
                    comment = Objects.toString(tables.getString("REMARKS"), "");
                    break;
                }
            }
        }
        if (comment == null) {
            return null;
        }

        var primaryKeys = new HashSet<String>();
        boolean incomplete = false;
        try (ResultSet keys = jdbc.getPrimaryKeys(catalog, id.schema(), id.name())) {
            while (keys.next()) {
                if (matches(id, keys)) {
                    primaryKeys.add(keys.getString("COLUMN_NAME"));
                }
            }
        } catch (SQLException e) {
            incomplete = true;
            primaryKeys.clear();
        }
        List<ColumnMetadata> columns = new ArrayList<>();
        try (ResultSet rows = jdbc.getColumns(catalog, schema, name, null)) {
            while (rows.next()) {
                if (!matches(id, rows)) {
                    continue;
                }
                String column = rows.getString("COLUMN_NAME");
                if (!present(column)) {
                    incomplete = true;
                    continue;
                }
                columns.add(new ColumnMetadata(column, rows.getInt("DATA_TYPE"), rows.getString("TYPE_NAME"),
                        rows.getInt("COLUMN_SIZE"), rows.getInt("DECIMAL_DIGITS"), true,
                        rows.getInt("ORDINAL_POSITION"), rows.getString("REMARKS"), primaryKeys.contains(column),
                        false, false, null));
            }
        }
        columns.sort(java.util.Comparator.comparingInt(ColumnMetadata::ordinalPosition));
        return new TableDetails(comment, toErColumns(columns), incomplete);
    }

    /**
     * MySQL Connector/J may report the database as TABLE_CAT or TABLE_SCHEM.
     * Equality against information_schema keeps either setting, and an underscore in the table name.
     */
    private TableDetails readMysqlTable(TableId id) throws SQLException {
        String comment;
        try (var statement = connection.prepareStatement(MYSQL_TABLE)) {
            statement.setString(1, id.catalog());
            statement.setString(2, id.name());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                comment = Objects.toString(rows.getString(1), "");
            }
        }
        List<ColumnMetadata> columns = new ArrayList<>();
        boolean incomplete = false;
        try (var statement = connection.prepareStatement(MYSQL_COLUMNS)) {
            statement.setString(1, id.catalog());
            statement.setString(2, id.name());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String name = rows.getString("COLUMN_NAME");
                    if (!present(name)) {
                        incomplete = true;
                        continue;
                    }
                    int length = rows.getInt("CHARACTER_MAXIMUM_LENGTH");
                    int precision = rows.getInt("NUMERIC_PRECISION");
                    columns.add(new ColumnMetadata(name, 0, Objects.toString(rows.getString("DATA_TYPE"), ""),
                            length > 0 ? length : precision, rows.getInt("NUMERIC_SCALE"), true, columns.size() + 1,
                            rows.getString("COLUMN_COMMENT"), "PRI".equals(rows.getString("COLUMN_KEY")),
                            false, false, null));
                }
            }
        }
        return new TableDetails(comment, toErColumns(columns), incomplete);
    }

    private static List<ErColumn> toErColumns(List<ColumnMetadata> columns) {
        return columns.stream().map(column -> ErColumn.builder().name(column.name())
                .typeName(ErDiagramServiceImpl.formatType(column)).comment(Objects.toString(column.remarks(), ""))
                .primaryKey(column.isPrimaryKeyPart()).build()).toList();
    }

    private boolean matches(TableId id, ResultSet row) throws SQLException {
        return id.name().equals(row.getString("TABLE_NAME")) && (type == DbType.DM
                ? id.schema().equals(row.getString("TABLE_SCHEM"))
                : id.catalog().equals(row.getString("TABLE_CAT")));
    }

    static String literalPattern(String name, String escape) throws SQLException {
        if (name == null) {
            return null;
        }
        if (escape == null || escape.isEmpty()) {
            if (name.indexOf('%') >= 0 || name.indexOf('_') >= 0) {
                throw new SQLException("Driver does not support literal metadata patterns");
            }
            return name;
        }
        return name.replace(escape, escape + escape).replace("%", escape + "%").replace("_", escape + "_");
    }

    @Override
    public KeyBatch keys(TableId id, Direction direction) {
        try {
            return cached(id, "erNeighborKeys:" + direction, () -> readKeys(id, direction));
        } catch (PartialKeys e) {
            log.debug("ER neighborhood keys are partial for connection {}", active.dbConnectionId(), e.getCause());
            return e.batch;
        } catch (RuntimeException e) {
            log.debug("ER neighborhood keys unavailable for connection {}", active.dbConnectionId(), e);
            return new KeyBatch(List.of(), true, false);
        }
    }

    private KeyBatch readKeys(TableId id, Direction direction) {
        boolean incoming = direction == Direction.INCOMING;
        String sql = type == DbType.DM
                ? DM_KEYS.formatted(incoming ? "r.OWNER" : "c.OWNER", incoming ? "r.TABLE_NAME" : "c.TABLE_NAME")
                : MYSQL_KEYS.formatted(incoming ? "BINARY k.REFERENCED_TABLE_SCHEMA" : "BINARY k.TABLE_SCHEMA",
                        incoming ? "BINARY k.REFERENCED_TABLE_NAME" : "BINARY k.TABLE_NAME");
        var scan = new KeyScan();
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, type == DbType.DM ? id.schema() : id.catalog());
            statement.setString(2, id.name());
            statement.setMaxRows(FK_ROW_LIMIT + 1);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    if (!scan.add(new KeyIdentity(endpoint(rows.getString(1), rows.getString(2)),
                                    endpoint(rows.getString(3), rows.getString(4)), rows.getString(5)),
                            rows.getString(6), rows.getString(7), rows.getInt(8))) {
                        break;
                    }
                }
            }
            return scan.result();
        } catch (SQLException e) {
            // A driver failure can cut a composite FK in half. Keep only groups already closed
            // by the next constraint row; don't cache a transient failure as a clean empty result.
            throw new PartialKeys(new KeyBatch(List.copyOf(scan.keys), true, scan.truncated), e);
        }
    }

    private TableId endpoint(String namespace, String name) {
        if (!present(namespace) || !present(name)) {
            return null;
        }
        return type == DbType.DM ? new TableId(pseudoCatalog, namespace, name) : new TableId(namespace, null, name);
    }

    @Override
    public List<List<String>> uniqueKeys(TableId id) {
        try {
            return cached(id, "erNeighborUniqueKeys", () -> {
                var manager = DefaultPluginManager.getInstance().getIndexManagerByPluginId(active.pluginId());
                return manager.getIndexes(connection, type == DbType.DM ? null : id.catalog(), id.schema(), id.name())
                        .stream().filter(IndexMetadata::unique).map(IndexMetadata::columns)
                        .filter(columns -> columns != null && columns.stream().allMatch(ErDiagramNeighborsServiceImpl::present))
                        .toList();
            });
        } catch (RuntimeException e) {
            log.debug("ER neighborhood unique keys unavailable for connection {}", active.dbConnectionId(), e);
            return null;
        }
    }

    private <T> T cached(TableId id, String kind, Loader<T> loader) {
        DbContext scope = new DbContext(active.dbConnectionId(), id.catalog(), id.schema());
        List<T> result = cache.get(active.pluginId(), scope, kind, id.name(), active.dataSource(), () -> {
            try {
                T value = loader.load();
                return value == null ? List.of() : List.of(value);
            } catch (SQLException e) {
                throw new IllegalStateException("ER metadata lookup failed", e);
            }
        });
        return result.isEmpty() ? null : result.get(0);
    }

    @FunctionalInterface
    private interface Loader<T> {
        T load() throws SQLException;
    }

    private record KeyIdentity(TableId from, TableId to, String name) {}

    private static final class PartialTable extends RuntimeException {
        private final TableDetails details;

        private PartialTable(TableDetails details) {
            this.details = details;
        }
    }

    private static final class PartialKeys extends RuntimeException {
        private final KeyBatch batch;

        private PartialKeys(KeyBatch batch, SQLException cause) {
            super(cause);
            this.batch = batch;
        }
    }

    private static final class KeyScan {
        private final List<ForeignKey> keys = new ArrayList<>();
        private KeyIdentity identity;
        private final List<String> fromColumns = new ArrayList<>();
        private final List<String> toColumns = new ArrayList<>();
        private boolean invalid;
        private boolean incomplete;
        private boolean truncated;
        private int rows;

        boolean add(KeyIdentity id, String from, String to, int position) {
            if (!id.equals(identity)) {
                finishGroup();
                identity = id;
                fromColumns.clear();
                toColumns.clear();
                invalid = id.from() == null || id.to() == null || !present(id.name());
            }
            if (++rows > FK_ROW_LIMIT) {
                truncated = true;
                identity = null; // May be in the middle of this group; don't emit it.
                return false;
            }
            if (position != fromColumns.size() + 1 || !present(from) || !present(to)) {
                invalid = true;
            }
            fromColumns.add(from);
            toColumns.add(to);
            return true;
        }

        KeyBatch result() {
            finishGroup();
            return new KeyBatch(List.copyOf(keys), incomplete, truncated);
        }

        private void finishGroup() {
            if (identity == null) {
                return;
            }
            if (invalid) {
                incomplete = true;
            } else {
                keys.add(new ForeignKey(identity.from(), identity.to(), identity.name(),
                        List.copyOf(fromColumns), List.copyOf(toColumns)));
            }
        }
    }
}
