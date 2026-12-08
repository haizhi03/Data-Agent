package edu.zsc.ai.domain.service.db.impl;

import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.model.dto.request.db.ErDiagramNeighborsRequest;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErColumn;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErRelation;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErTable;
import edu.zsc.ai.domain.service.db.ConnectionAccessService;
import edu.zsc.ai.domain.service.db.ConnectionService;
import edu.zsc.ai.domain.service.db.DbConnectionService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static edu.zsc.ai.domain.service.db.impl.ErDiagramNeighborsServiceImpl.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ErDiagramNeighborsServiceImplTest {
    private static final TableId SEED = new TableId("DM", "APP", "ORDERS");
    private static final TableId PARENT = new TableId("DM", "OTHER", "CUSTOMER");
    private static final TableId GRANDPARENT = new TableId("DM", "OTHER", "REGION");
    private static final TableId CHILD = new TableId("DM", "APP", "LINE");
    private static final TableId GRANDCHILD = new TableId("DM", "AUDIT", "HISTORY");
    private static final TableId SIBLING = new TableId("DM", "APP", "CUSTOMER_ARCHIVE");

    @Test
    void depthZeroLoadsOnlyTheExactStartingTable() {
        Metadata metadata = mock(Metadata.class);
        when(metadata.table(SEED)).thenReturn(table());
        var result = traverse(metadata, SEED, Direction.BOTH, 0);

        assertEquals(List.of(SEED.name()), result.tables().stream().map(ErTable::getName).toList());
        assertEquals("APP", result.tables().get(0).getSchema());
        assertTrue(result.relations().isEmpty());
        assertFalse(result.metadataIncomplete());
        assertFalse(result.truncated());
        verify(metadata).table(SEED);
        verifyNoMoreInteractions(metadata);
    }

    @Test
    void directionsLimitEachHopAndBothCanChangeDirection() {
        var metadata = new Graph(List.of(
                edge(SEED, PARENT, "ORDER_CUSTOMER"), edge(PARENT, GRANDPARENT, "CUSTOMER_REGION"),
                edge(CHILD, SEED, "LINE_ORDER"), edge(GRANDCHILD, CHILD, "HISTORY_LINE"),
                edge(SIBLING, PARENT, "ARCHIVE_CUSTOMER")));

        assertEquals(Set.of("ORDER_CUSTOMER"), names(traverse(metadata, SEED, Direction.OUTGOING, 1).relations()));
        assertEquals(Set.of("ORDER_CUSTOMER", "CUSTOMER_REGION"),
                names(traverse(metadata, SEED, Direction.OUTGOING, 2).relations()));
        assertEquals(Set.of("LINE_ORDER"), names(traverse(metadata, SEED, Direction.INCOMING, 1).relations()));
        assertEquals(Set.of("LINE_ORDER", "HISTORY_LINE"),
                names(traverse(metadata, SEED, Direction.INCOMING, 2).relations()));
        assertEquals(Set.of("ORDER_CUSTOMER", "LINE_ORDER"),
                names(traverse(metadata, SEED, Direction.BOTH, 1).relations()));
        assertEquals(Set.of("ORDER_CUSTOMER", "CUSTOMER_REGION", "LINE_ORDER", "HISTORY_LINE", "ARCHIVE_CUSTOMER"),
                names(traverse(metadata, SEED, Direction.BOTH, 2).relations()));
    }

    @Test
    void preservesCompositeOrderCanonicalEndpointAndParallelAndCyclicEdges() {
        var composite = new ForeignKey(SEED, PARENT, "FK_1", List.of("ID2", "ID"), List.of("ID", "ID2"));
        var metadata = new Graph(List.of(composite, edge(SEED, PARENT, "FK_2"), edge(PARENT, SEED, "FK_BACK"),
                edge(SEED, SEED, "SELF")));
        var result = traverse(metadata, SEED, Direction.BOTH, 2);

        assertEquals(2, result.tables().size());
        assertEquals(4, result.relations().size());
        assertEquals(Set.of("FK_1", "FK_2", "FK_BACK", "SELF"), names(result.relations()));
        var rel = result.relations().get(0);
        assertEquals("FK_1", rel.getName());
        assertEquals("ID2", rel.getFromColumn());
        assertEquals("ID", rel.getToColumn());
        assertEquals(composite.fromColumns(), rel.getFromColumns());
        assertEquals(composite.toColumns(), rel.getToColumns());
        assertEquals("DM", rel.getFromCatalog());
        assertEquals("DM", rel.getToCatalog());
        assertEquals("APP", rel.getFromSchema());
        assertEquals("OTHER", rel.getToSchema());
        assertFalse(result.tables().get(0).isExternal());
        assertTrue(result.tables().get(1).isExternal());
        assertEquals("ONE_TO_ONE", rel.getCardinality());
        assertEquals("ONE_TO_MANY", result.relations().get(1).getCardinality());
        assertFalse(result.metadataIncomplete());
        assertEquals(4, metadata.expansions.size());
    }

    @Test
    void distinguishesEmptyFromPartialAndOmitsUnverifiedTablesAndColumnMappings() {
        var empty = traverse(new Graph(List.of()), SEED, Direction.BOTH, 1);
        assertFalse(empty.metadataIncomplete());
        assertTrue(empty.relations().isEmpty());

        var graph = new Graph(List.of(
                edge(SEED, PARENT, "UNAVAILABLE_TABLE"),
                new ForeignKey(SEED, GRANDPARENT, "UNAVAILABLE_COLUMN", List.of("ID"), List.of("HIDDEN")),
                edge(CHILD, SEED, "KNOWN")));
        graph.incomplete.add(Direction.INCOMING);
        graph.missing.add(PARENT);
        var partial = traverse(graph, SEED, Direction.BOTH, 1);
        assertTrue(partial.metadataIncomplete());
        assertFalse(partial.truncated());
        assertEquals(Set.of("KNOWN"), names(partial.relations()));
        assertEquals(List.of(SEED.name(), CHILD.name()), partial.tables().stream().map(ErTable::getName).toList());
    }

    @Test
    void tableAndRelationCapsAreIndependentAndDoNotLimitExternalTablesToForty() {
        var links = new ArrayList<ForeignKey>();
        for (int i = 0; i < TABLE_LIMIT + 10; i++) {
            links.add(edge(SEED, new TableId("DM", "EXTERNAL", "P" + i), "FK_" + i));
        }
        var bounded = traverse(new Graph(links), SEED, Direction.OUTGOING, 2);
        assertEquals(TABLE_LIMIT, bounded.tables().size());
        assertEquals(TABLE_LIMIT - 1, bounded.tables().stream().filter(ErTable::isExternal).count());
        assertEquals(TABLE_LIMIT - 1, bounded.relations().size());
        assertTrue(bounded.truncated());
        assertFalse(bounded.metadataIncomplete());

        links.clear();
        for (int i = 0; i <= RELATION_LIMIT; i++) {
            links.add(edge(SEED, PARENT, "PARALLEL_" + i));
        }
        var parallel = traverse(new Graph(links), SEED, Direction.BOTH, 2);
        assertEquals(2, parallel.tables().size());
        assertEquals(RELATION_LIMIT, parallel.relations().size());
        assertTrue(parallel.truncated());
    }

    @Test
    void failedStartIsAnExplicitErrorAndDeniedConnectionsAreNeverOpened() {
        var graph = new Graph(List.of());
        graph.missing.add(SEED);
        assertEquals("error.table.not.found",
                assertThrows(BusinessException.class, () -> traverse(graph, SEED, Direction.BOTH, 0)).getMessage());
        graph.missing.clear();
        graph.details.put(SEED, new TableDetails("", List.of(), true));
        assertEquals(SEED_UNAVAILABLE,
                assertThrows(BusinessException.class, () -> traverse(graph, SEED, Direction.BOTH, 0)).getMessage());

        var access = mock(ConnectionAccessService.class);
        var connections = mock(ConnectionService.class);
        var savedConnections = mock(DbConnectionService.class);
        var cache = mock(SqlCompletionMetadataCache.class);
        doThrow(BusinessException.forbidden()).when(access).assertReadable(41L);
        var service = new ErDiagramNeighborsServiceImpl(access, connections, savedConnections, cache);
        assertThrows(BusinessException.class, () -> service.load(new ErDiagramNeighborsRequest(41L,
                new ErDiagramNeighborsRequest.Table("DM", "APP", "ORDERS"), "both", BigDecimal.ZERO)));
        verify(access).assertReadable(41L);
        verifyNoInteractions(connections, savedConnections, cache);
    }

    private static Set<String> names(List<ErRelation> relations) {
        return new HashSet<>(relations.stream().map(ErRelation::getName).toList());
    }

    private static ForeignKey edge(TableId from, TableId to, String name) {
        return new ForeignKey(from, to, name, List.of("ID"), List.of("ID"));
    }

    private static TableDetails table() {
        return new TableDetails("", List.of(ErColumn.builder().name("ID").build(),
                ErColumn.builder().name("ID2").primaryKey(true).build()), false);
    }

    private static final class Graph implements Metadata {
        private final List<ForeignKey> links;
        private final Set<Direction> incomplete = new HashSet<>();
        private final Set<TableId> missing = new HashSet<>();
        private final Map<TableId, TableDetails> details = new HashMap<>();
        private final List<Map.Entry<TableId, Direction>> expansions = new ArrayList<>();

        private Graph(List<ForeignKey> links) {
            this.links = links;
        }

        @Override public TableDetails table(TableId id) {
            return missing.contains(id) ? null : details.getOrDefault(id, ErDiagramNeighborsServiceImplTest.table());
        }

        @Override public KeyBatch keys(TableId id, Direction direction) {
            expansions.add(Map.entry(id, direction));
            var incident = links.stream().filter(link -> id.equals(direction == Direction.INCOMING ? link.to() : link.from()))
                    .toList();
            return new KeyBatch(incident, incomplete.contains(direction), false);
        }

        @Override public List<List<String>> uniqueKeys(TableId id) {
            return List.of();
        }
    }
}
