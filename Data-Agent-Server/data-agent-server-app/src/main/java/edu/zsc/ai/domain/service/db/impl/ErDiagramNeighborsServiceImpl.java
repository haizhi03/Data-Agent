package edu.zsc.ai.domain.service.db.impl;

import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.model.context.DbContext;
import edu.zsc.ai.domain.model.dto.request.db.ErDiagramNeighborsRequest;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramNeighborsResponse;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErColumn;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErRelation;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErTable;
import edu.zsc.ai.domain.service.db.ConnectionAccessService;
import edu.zsc.ai.domain.service.db.ConnectionService;
import edu.zsc.ai.domain.service.db.DbConnectionService;
import edu.zsc.ai.domain.service.db.ErDiagramNeighborsService;
import edu.zsc.ai.plugin.enums.DbType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ErDiagramNeighborsServiceImpl implements ErDiagramNeighborsService {
    static final int TABLE_LIMIT = 250;
    static final int RELATION_LIMIT = 1000;
    static final String SEED_UNAVAILABLE = "error.er.diagram.seed.unavailable";
    private static final String TABLE_NOT_FOUND = "error.table.not.found";

    private final ConnectionAccessService accessService;
    private final ConnectionService connectionService;
    private final DbConnectionService dbConnectionService;
    private final SqlCompletionMetadataCache cache;

    @Override
    public ErDiagramNeighborsResponse load(ErDiagramNeighborsRequest request) {
        accessService.assertReadable(request.connectionId());
        // A single authorized pool for the whole traversal. Requested identifiers never become
        // connection parameters, and all cross-namespace lookups use the same database principal.
        DbContext root = new DbContext(request.connectionId(), null, null);
        try {
            connectionService.openConnection(root);
            var active = ActiveConnectionRegistry.getOwnedConnection(root);
            try (var borrowed = active.borrowConnection()) {
                DbType type = DbType.fromCode(active.dbType());
                String pseudoCatalog = type == DbType.DM ? dmCatalog(request.connectionId()) : null;
                var metadata = new ErDiagramNeighborMetadata(active, borrowed.connection(), type, pseudoCatalog, cache);
                TableId seed = metadata.seed(request.table());
                if (seed == null) {
                    throw BusinessException.notFound(TABLE_NOT_FOUND);
                }
                return traverse(metadata, seed, Direction.valueOf(request.direction().toUpperCase(Locale.ROOT)),
                        request.depth().intValueExact());
            }
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException | SQLException e) {
            log.debug("ER neighborhood seed metadata is unavailable for connection {}", request.connectionId(), e);
            throw BusinessException.serverError(SEED_UNAVAILABLE);
        }
    }

    private String dmCatalog(long connectionId) {
        var saved = dbConnectionService.getById(connectionId);
        if (saved == null) {
            throw BusinessException.notFound(TABLE_NOT_FOUND);
        }
        // Same pseudo catalog as the explorer; DM itself has schemas only.
        return present(saved.getDatabase()) ? saved.getDatabase() : saved.getName();
    }

    enum Direction { BOTH, INCOMING, OUTGOING }

    record TableId(String catalog, String schema, String name) {
        boolean sameNamespace(TableId other) {
            return Objects.equals(catalog, other.catalog) && Objects.equals(schema, other.schema);
        }
    }

    record ForeignKey(TableId from, TableId to, String name, List<String> fromColumns, List<String> toColumns) {
        ConstraintId id() {
            return new ConstraintId(from, to, name);
        }
    }

    private record ConstraintId(TableId from, TableId to, String name) {}
    private record Visit(TableId table, int distance) {}
    record TableDetails(String comment, List<ErColumn> columns, boolean incomplete) {}
    record KeyBatch(List<ForeignKey> keys, boolean incomplete, boolean truncated) {}

    private record KnownTable(TableDetails details, Set<String> columnNames) {
        private KnownTable(TableDetails details) {
            this(details, details.columns().stream().map(ErColumn::getName).collect(Collectors.toSet()));
        }
    }

    interface Metadata {
        TableDetails table(TableId id);
        KeyBatch keys(TableId id, Direction direction);
        List<List<String>> uniqueKeys(TableId id);
    }

    static ErDiagramNeighborsResponse traverse(Metadata metadata, TableId seed, Direction direction, int depth) {
        var graph = new Neighborhood(metadata, seed);
        graph.addSeed();
        graph.walk(direction, depth);
        return graph.response();
    }

    private static final class Neighborhood {
        private final Metadata metadata;
        private final TableId seed;
        private final Map<TableId, KnownTable> tables = new LinkedHashMap<>();
        private final Map<TableId, KnownTable> checkedTables = new HashMap<>();
        private final Map<ConstraintId, ForeignKey> relations = new LinkedHashMap<>();
        private final ArrayDeque<Visit> queue = new ArrayDeque<>();
        private boolean incomplete;
        private boolean truncated;

        private Neighborhood(Metadata metadata, TableId seed) {
            this.metadata = metadata;
            this.seed = seed;
        }

        private void addSeed() {
            TableDetails table = metadata.table(seed);
            if (table == null) {
                throw BusinessException.notFound(TABLE_NOT_FOUND);
            }
            if (table.columns().isEmpty()) {
                throw BusinessException.serverError(SEED_UNAVAILABLE);
            }
            incomplete = table.incomplete();
            KnownTable known = new KnownTable(table);
            checkedTables.put(seed, known);
            tables.put(seed, known);
            queue.add(new Visit(seed, 0));
        }

        private void walk(Direction direction, int depth) {
            while (!queue.isEmpty()) {
                Visit next = queue.removeFirst();
                if (next.distance() >= depth) {
                    break;
                }
                if (direction != Direction.INCOMING && !expand(next, Direction.OUTGOING, depth)) {
                    break;
                }
                if (direction != Direction.OUTGOING && !expand(next, Direction.INCOMING, depth)) {
                    break;
                }
            }
        }

        private boolean expand(Visit visit, Direction direction, int depth) {
            KeyBatch batch = metadata.keys(visit.table(), direction);
            incomplete |= batch.incomplete();
            truncated |= batch.truncated();
            for (ForeignKey key : batch.keys()) {
                TableId incident = direction == Direction.INCOMING ? key.to() : key.from();
                TableId neighbor = direction == Direction.INCOMING ? key.from() : key.to();
                if (!visit.table().equals(incident)) {
                    incomplete = true;
                    continue;
                }
                ForeignKey existing = relations.get(key.id());
                if (existing != null) {
                    incomplete |= !existing.equals(key);
                    continue;
                }
                if (relations.size() >= RELATION_LIMIT) {
                    truncated = true;
                    return false;
                }
                if (!checkedTables.containsKey(neighbor) && checkedTables.size() >= TABLE_LIMIT) {
                    truncated = true;
                    continue;
                }
                KnownTable known = verifyTable(neighbor);
                if (known == null) {
                    incomplete = true;
                    continue;
                }
                incomplete |= known.details().incomplete();
                KnownTable start = tables.get(incident);
                KnownTable from = direction == Direction.INCOMING ? known : start;
                KnownTable to = direction == Direction.INCOMING ? start : known;
                if (!from.columnNames().containsAll(key.fromColumns()) || !to.columnNames().containsAll(key.toColumns())) {
                    // Catalog constraints can mention columns invisible to this database principal.
                    incomplete = true;
                    continue;
                }
                if (!tables.containsKey(neighbor)) {
                    tables.put(neighbor, known);
                    if (visit.distance() + 1 < depth) {
                        queue.addLast(new Visit(neighbor, visit.distance() + 1));
                    }
                }
                relations.put(key.id(), key);
            }
            return true;
        }

        private KnownTable verifyTable(TableId id) {
            if (!checkedTables.containsKey(id)) {
                TableDetails details = metadata.table(id);
                checkedTables.put(id, details == null || details.columns().isEmpty() ? null : new KnownTable(details));
            }
            return checkedTables.get(id);
        }

        private ErDiagramNeighborsResponse response() {
            Map<TableId, List<List<String>>> indexes = new HashMap<>();
            List<ErRelation> outputRelations = new ArrayList<>();
            for (ForeignKey key : relations.values()) {
                List<String> primaryKey = tables.get(key.from()).details().columns().stream().filter(ErColumn::isPrimaryKey)
                        .map(ErColumn::getName).toList();
                var fkColumns = new HashSet<>(key.fromColumns());
                boolean unique = !primaryKey.isEmpty() && fkColumns.containsAll(primaryKey);
                if (!unique) {
                    List<List<String>> keys = indexes.computeIfAbsent(key.from(), id -> {
                        var known = metadata.uniqueKeys(id);
                        incomplete |= known == null;
                        return known == null ? List.of() : known;
                    });
                    unique = keys.stream().anyMatch(k -> !k.isEmpty() && fkColumns.containsAll(k));
                }
                outputRelations.add(ErRelation.builder().name(key.name())
                        .fromCatalog(key.from().catalog()).fromSchema(key.from().schema()).fromTable(key.from().name())
                        .fromColumn(key.fromColumns().get(0)).fromColumns(key.fromColumns())
                        .toCatalog(key.to().catalog()).toSchema(key.to().schema()).toTable(key.to().name())
                        .toColumn(key.toColumns().get(0)).toColumns(key.toColumns())
                        .cardinality(unique ? "ONE_TO_ONE" : "ONE_TO_MANY").build());
            }
            List<ErTable> outputTables = tables.entrySet().stream().map(entry -> {
                TableId id = entry.getKey();
                TableDetails details = entry.getValue().details();
                return ErTable.builder().name(id.name()).catalog(id.catalog()).schema(id.schema())
                        .external(!id.sameNamespace(seed)).comment(details.comment())
                        .columns(details.columns()).metadataIncomplete(details.incomplete()).build();
            }).toList();
            return new ErDiagramNeighborsResponse(outputTables, List.copyOf(outputRelations), truncated, incomplete);
        }
    }

    static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
