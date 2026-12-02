package edu.zsc.ai.review;

import edu.zsc.ai.domain.service.db.compare.comparator.*;
import edu.zsc.ai.domain.service.db.compare.dialect.*;
import edu.zsc.ai.domain.service.db.compare.diff.*;
import edu.zsc.ai.domain.service.db.compare.model.*;
import edu.zsc.ai.domain.service.db.compare.snapshot.SchemaSnapshotReader;
import edu.zsc.ai.domain.service.db.impl.SchemaCompareServiceImpl;
import edu.zsc.ai.domain.service.db.impl.ActiveConnectionRegistry;
import edu.zsc.ai.domain.service.db.ConnectionService;
import edu.zsc.ai.domain.model.context.DbContext;
import edu.zsc.ai.domain.model.dto.request.db.SchemaCompareRequest;
import edu.zsc.ai.config.web.WorkbenchOrgCommonWebMvcConfigurer;
import edu.zsc.ai.context.*;
import edu.zsc.ai.common.enums.org.*;
import edu.zsc.ai.domain.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

/** Temporary review regressions: expected correct behavior, intentionally fail on PR head. */
class Pr19CorrectnessReviewTest {
    private final CompareContext context = new CompareContext(new GenericDialectRules(), false, false);
    @AfterEach void clear() { RequestContext.clear(); }

    @Test void emptyStringDefaultMustDifferFromNoDefault() {
        var source = table("t", List.of(column("code",1,"''",false)), List.of(), List.of(), null);
        var target = table("t", List.of(column("code",1,null,false)), List.of(), List.of(), null);
        assertEquals(DiffStatus.DIFFERENT, new ColumnComparator().compare(source, target, context).get(0).status());
    }

    @Test void quotedWhitespaceInCheckMustRemainSignificant() {
        var a = new ConstraintSnapshot("ck_code", "CHECK", List.of("code"), null, null, List.of(), "code = 'a  b'", true);
        var b = new ConstraintSnapshot("ck_code", "CHECK", List.of("code"), null, null, List.of(), "code = 'a b'", true);
        assertEquals(DiffStatus.DIFFERENT, new CheckConstraintComparator().compare(
                table("t", List.of(), List.of(), List.of(a), null), table("t", List.of(), List.of(), List.of(b), null), context).get(0).status());
    }

    @Test void compositePrimaryKeyMustUseDeclaredKeyOrder() {
        var cols = List.of(column("a",1,null,true), column("b",2,null,true));
        var a = table("t",cols,List.of(new IndexSnapshot("PRIMARY","BTREE",List.of("a","b"),true,true)),List.of(),null);
        var b = table("t",cols,List.of(new IndexSnapshot("PRIMARY","BTREE",List.of("b","a"),true,true)),List.of(),null);
        assertEquals(DiffStatus.DIFFERENT, new PrimaryKeyComparator().compare(a,b,context).get(0).status());
    }

    @Test void foreignKeyMustCompareTheReferencedNamespace() {
        var a = new ConstraintSnapshot("fk_user", "FOREIGN_KEY", List.of("user_id"), "auth", "users", List.of("id"), null, true);
        var b = new ConstraintSnapshot("fk_user", "FOREIGN_KEY", List.of("user_id"), "archive", "users", List.of("id"), null, true);
        assertEquals(DiffStatus.DIFFERENT, new ForeignKeyComparator().compare(
                table("t",List.of(),List.of(),List.of(a),null), table("t",List.of(),List.of(),List.of(b),null),context).get(0).status());
    }

    @Test void disabledConstraintMustDifferFromEnabledConstraint() {
        var a = new ConstraintSnapshot("ck_age", "CHECK", List.of("age"), null, null, List.of(), "age > 0", true);
        var b = new ConstraintSnapshot("ck_age", "CHECK", List.of("age"), null, null, List.of(), "age > 0", false);
        assertEquals(DiffStatus.DIFFERENT, new CheckConstraintComparator().compare(
                table("t",List.of(),List.of(),List.of(a),null), table("t",List.of(),List.of(),List.of(b),null),context).get(0).status());
    }

    @Test void incompleteMetadataMustNotProduceSame() {
        var cols = List.of(column("id",1,null,false));
        var result = compare(List.of(table("t",cols,List.of(),List.of(),"indexes: permission denied")),
                List.of(table("t",cols,List.of(),List.of(),null)));
        assertEquals(DiffStatus.READ_ERROR, result.tables().get(0).status());
    }

    @Test void distinctCaseSensitiveTablesMustNotBeSilentlyDropped() {
        var cols = List.of(column("id",1,null,false));
        var result = compare(List.of(table("player",cols,List.of(),List.of(),null),table("PLAYER",cols,List.of(),List.of(),null)),
                List.of(table("player",cols,List.of(),List.of(),null)));
        assertEquals(2, result.tables().size());
        assertEquals(1, result.summary().onlySource());
    }

    @Test void orgCommonMustNotBypassWorkbenchRestrictionThroughSchemaCompare() throws Exception {
        RequestContext.set(RequestContextInfo.builder().userId(42L).workspaceType(WorkspaceTypeEnum.ORGANIZATION)
                .orgId(1L).orgRole(OrganizationRoleEnum.COMMON).build());
        var registry = new InterceptorRegistry();
        new WorkbenchOrgCommonWebMvcConfigurer().addInterceptors(registry);
        List<?> interceptors = ReflectionTestUtils.invokeMethod(registry, "getInterceptors");
        var gate = (HandlerInterceptor) interceptors.get(0);
        var ordinary = new MockHttpServletRequest("POST", "/api/columns"); ordinary.setServletPath("/api/columns");
        assertThrows(BusinessException.class, () -> gate.preHandle(ordinary, new MockHttpServletResponse(),new Object()));
        var compare = new MockHttpServletRequest("POST", "/api/schema/compare"); compare.setServletPath("/api/schema/compare");
        assertThrows(BusinessException.class, () -> gate.preHandle(compare, new MockHttpServletResponse(),new Object()));
    }

    private SchemaCompareResult compare(List<TableSnapshot> source, List<TableSnapshot> target) {
        var reader = mock(SchemaSnapshotReader.class);
        when(reader.read(any(), any())).thenReturn(new SchemaSnapshot("source",null,source),new SchemaSnapshot("target",null,target));
        var active = mock(ActiveConnectionRegistry.ActiveConnection.class); when(active.dbType()).thenReturn("mysql");
        try (var registry = mockStatic(ActiveConnectionRegistry.class)) {
            registry.when(() -> ActiveConnectionRegistry.getOwnedConnection(any(DbContext.class))).thenReturn(active);
            var service = new SchemaCompareServiceImpl(reader, new SchemaComparatorRegistry(List.of(
                    new ColumnComparator(), new PrimaryKeyComparator(), new IndexComparator(), new ForeignKeyComparator(),
                    new UniqueConstraintComparator(), new CheckConstraintComparator(), new TableCommentComparator())),
                    new DialectRulesRegistry(List.of(new GenericDialectRules(),new DmDialectRules())),mock(ConnectionService.class));
            return service.compare(SchemaCompareRequest.builder().sourceConnectionId(1L).targetConnectionId(2L)
                    .sourceCatalog("source").targetCatalog("target").build());
        }
    }
    private ColumnSnapshot column(String name,int position,String value,boolean pk) {
        return new ColumnSnapshot(name,position,"VARCHAR",20,0,true,value,null,false,pk);
    }
    private TableSnapshot table(String name,List<ColumnSnapshot> cols,List<IndexSnapshot> indexes,List<ConstraintSnapshot> constraints,String error) {
        return new TableSnapshot(name,null,cols,indexes,constraints,null,error);
    }
}
