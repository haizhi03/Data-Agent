package edu.zsc.ai.plugin.mysql.structure;
import edu.zsc.ai.plugin.model.structure.*;
import edu.zsc.ai.plugin.model.structure.TableStructure.*;
import java.sql.ResultSet;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Pr20MysqlReviewTest {
    @Test void commentOnlyEditMustPreserveCustomCollation() throws Exception {
        var loaded = load("", "varchar", "varchar(20)", null);
        var base = table(List.of(loaded), List.of());
        var next = table(List.of(comment(loaded, "new comment")), List.of());
        var preview = MysqlTableStructureDialect.preview("db",null,base,next);
        assertTrue(preview.statements().stream().anyMatch(sql -> sql.contains("COLLATE utf8mb4_bin")), preview.statements().toString());
    }
    @Test void storedGeneratedColumnMustNotBecomeOrdinaryAfterCommentEdit() throws Exception {
        var loaded = load("STORED GENERATED", "int", "int", null);
        var preview = MysqlTableStructureDialect.preview("db",null,table(List.of(loaded),List.of()),
                table(List.of(comment(loaded,"new comment")),List.of()));
        assertTrue(preview.statements().isEmpty() || preview.statements().stream().allMatch(sql -> sql.contains("GENERATED")),
                "Must preserve generated definition or block editing: " + preview.statements());
    }
    @Test void numericLookingVarcharDefaultMustRemainAString() {
        var c = new Column("code","code","varchar","varchar(20)",20,null,true,false,false,"VALUE","0001",null,"",null,null);
        var preview = MysqlTableStructureDialect.preview("db",null,table(List.of(c),List.of()),table(List.of(comment(c,"new")),List.of()));
        assertTrue(preview.statements().get(0).contains("DEFAULT '0001'"),preview.statements().toString());
    }
    @Test void incompleteIndexEditMustNotExecuteAnUnconfirmedDrop() {
        var c = new Column("code","code","varchar","varchar(20)",20,null,true,false,false,"NONE",null,null,"",null,null);
        var base = table(List.of(c),List.of(new Index("idx_code","idx_code",false,"BTREE",List.of("code"),List.of())));
        var next = table(List.of(c),List.of(new Index("idx_code","idx_code",false,"BTREE",List.of(),List.of())));
        var preview = MysqlTableStructureDialect.preview("db",null,base,next);
        assertTrue(preview.statements().isEmpty(), "Invalid edit must block, not silently DROP: " + preview);
    }
    private Column load(String extra,String type,String columnType,String defaultValue) throws Exception {
        var rs=mock(ResultSet.class);
        when(rs.getString(anyString())).thenAnswer(call -> switch((String)call.getArgument(0)) {
            case "COLUMN_NAME" -> "code"; case "DATA_TYPE" -> type; case "COLUMN_TYPE" -> columnType;
            case "EXTRA" -> extra; case "COLUMN_DEFAULT" -> defaultValue;
            case "CHARACTER_SET_NAME" -> "utf8mb4"; case "COLLATION_NAME" -> "utf8mb4_bin";
            case "IS_NULLABLE" -> "YES"; case "COLUMN_COMMENT" -> ""; default -> null;
        });
        return ReflectionTestUtils.invokeMethod(new MysqlTableStructureLoader(),"readColumn",rs,"utf8mb4");
    }
    private Column comment(Column c,String text) {
        return new Column(c.name(),c.originalName(),c.typeName(),c.columnType(),c.length(),c.scale(),c.nullable(),c.autoIncrement(),c.unsigned(),
                c.defaultKind(),c.defaultValue(),c.onUpdate(),text,c.charset(),c.collation());
    }
    private TableStructure table(List<Column> columns,List<Index> indexes) {
        return new TableStructure("t","","InnoDB","utf8mb4","utf8mb4_unicode_ci",columns,null,indexes,List.of(),List.of());
    }
}
