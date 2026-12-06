package edu.zsc.ai.domain.service.db;

import edu.zsc.ai.domain.model.entity.db.SqlSnippet;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the built-in snippet catalogue and its dialect-specific bodies
 * (DBX-style row-limit and ALTER TABLE variants).
 */
class SqlSnippetTemplatesTest {

    private static SqlSnippet byKey(String dbType, String key) {
        return SqlSnippetTemplates.defaults(dbType).stream()
                .filter(s -> s.getTriggerKey().equals(key)).findFirst().orElseThrow();
    }

    @Test void catalogueMatchesDbxBuiltins() {
        List<String> keys = SqlSnippetTemplates.defaults("mysql").stream().map(SqlSnippet::getTriggerKey).toList();
        assertEquals(List.of("sel", "ins", "upd", "cte", "join", "case", "ct", "ex", "nex", "at", "ci"), keys);
    }

    @Test void selectUsesLimitOnMysql() {
        assertEquals("SELECT ${2:*}\nFROM ${1:table}\nLIMIT 100;", byKey("mysql", "sel").getTemplate());
    }

    @Test void selectUsesRownumOnDameng() {
        assertEquals("SELECT ${2:*}\nFROM ${1:table}\nWHERE ROWNUM <= 100;", byKey("dm", "sel").getTemplate());
    }

    @Test void addColumnUsesParenthesesOnDameng() {
        assertEquals("ALTER TABLE ${1:table}\nADD (${2:column} ${3:type});", byKey("dm", "at").getTemplate());
        assertEquals("ALTER TABLE ${1:table}\nADD COLUMN ${2:column} ${3:type};", byKey("mysql", "at").getTemplate());
    }

    @Test void otherBuiltinsAreDialectIndependent() {
        assertEquals(byKey("mysql", "upd").getTemplate(), byKey("dm", "upd").getTemplate());
        assertEquals(byKey("mysql", "cte").getTemplate(), byKey("dm", "cte").getTemplate());
    }

    @Test void unknownDialectFallsBackToMysql() {
        assertEquals(byKey("mysql", "sel").getTemplate(), byKey("oracle", "sel").getTemplate());
        assertEquals(byKey("mysql", "sel").getTemplate(), byKey(null, "sel").getTemplate());
    }
}
