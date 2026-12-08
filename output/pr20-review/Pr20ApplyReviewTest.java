package edu.zsc.ai.domain.service.db.impl;
import edu.zsc.ai.plugin.capability.TableStructureManager;
import edu.zsc.ai.plugin.manager.DefaultPluginManager;
import edu.zsc.ai.plugin.model.structure.*;
import edu.zsc.ai.domain.service.db.*;
import edu.zsc.ai.domain.model.context.DbContext;
import edu.zsc.ai.domain.exception.BusinessException;
import java.sql.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class Pr20ApplyReviewTest {
    @Test void staleBaselineMustBeRejectedBeforeAnyDdlIsExecuted() throws Exception {
        var baseline=table("varchar(20)","old");
        var current=table("varchar(200)","another user's change");
        var draft=table("varchar(20)","my comment edit");
        var manager=mock(TableStructureManager.class);
        var plugin=mock(DefaultPluginManager.class);
        var active=mock(ActiveConnectionRegistry.ActiveConnection.class);
        var borrowed=mock(ActiveConnectionRegistry.BorrowedConnection.class);
        var connection=mock(Connection.class); var statement=mock(Statement.class);
        when(active.pluginId()).thenReturn("mysql"); when(active.borrowConnection()).thenReturn(borrowed);
        when(borrowed.connection()).thenReturn(connection); when(connection.createStatement()).thenReturn(statement);
        when(plugin.getTableStructureManagerByPluginId("mysql")).thenReturn(manager);
        when(manager.preview("db",null,baseline,draft)).thenReturn(new StructurePreview(
                List.of("ALTER TABLE t MODIFY code varchar(20) COMMENT 'my comment edit'"),List.of(),List.of()));
        when(manager.load(connection,"db",null,"t")).thenReturn(current);
        try(var registry=mockStatic(ActiveConnectionRegistry.class);var plugins=mockStatic(DefaultPluginManager.class)){
            var db=new DbContext(1L,"db",null);
            registry.when(()->ActiveConnectionRegistry.getOwnedConnection(db)).thenReturn(active);
            plugins.when(DefaultPluginManager::getInstance).thenReturn(plugin);
            var service=new TableStructureServiceImpl(mock(ConnectionService.class),mock(SqlCompletionService.class));
            assertThrows(BusinessException.class,()->service.apply(db,baseline,draft),"A stale schema must never be applied");
        }
    }
    private TableStructure table(String type,String comment){
        var c=new TableStructure.Column("code","code","varchar",type,20,null,true,false,false,"NONE",null,null,comment,null,null);
        return new TableStructure("t","","InnoDB","utf8mb4","utf8mb4_unicode_ci",List.of(c),null,List.of(),List.of(),List.of());
    }
}
