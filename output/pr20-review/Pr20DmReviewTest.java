package edu.zsc.ai.plugin.dm.structure;
import edu.zsc.ai.plugin.model.structure.*;
import edu.zsc.ai.plugin.model.structure.TableStructure.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class Pr20DmReviewTest {
    @Test void newColumnMustBeCreatedBeforeItsIndex() {
        var id=column("ID","ID"); var added=column("CODE",null);
        var base=table(List.of(id),List.of());
        var next=table(List.of(id,added),List.of(new Index("IDX_CODE",null,false,"NORMAL",List.of("CODE"),List.of())));
        var sql=DmTableStructureDialect.preview(null,"APP",base,next).statements();
        int add=-1,index=-1;
        for(int i=0;i<sql.size();i++){if(sql.get(i).contains(" ADD \"CODE\""))add=i;if(sql.get(i).startsWith("CREATE INDEX"))index=i;}
        assertTrue(add>=0 && index>add, "Dependency order is wrong: "+sql);
    }
    @Test void incompleteIndexEditMustNotDropTheExistingIndex() {
        var c=column("CODE","CODE");
        var base=table(List.of(c),List.of(new Index("IDX_CODE","IDX_CODE",true,"NORMAL",List.of("CODE"),List.of())));
        var next=table(List.of(c),List.of(new Index("IDX_CODE","IDX_CODE",true,"NORMAL",List.of(),List.of())));
        var result=DmTableStructureDialect.preview(null,"APP",base,next);
        assertTrue(result.statements().isEmpty(),"Invalid draft must block: "+result);
    }
    private Column column(String name,String original){return new Column(name,original,"VARCHAR","VARCHAR(20)",20,null,true,false,false,"NONE",null,null,"",null,null);}
    private TableStructure table(List<Column> columns,List<Index> indexes){return new TableStructure("T","",null,null,null,columns,null,indexes,List.of(),List.of());}
}
