package edu.zsc.ai.plugin.mysql.parser;

import edu.zsc.ai.plugin.model.sql.CompletionContext;
import edu.zsc.ai.plugin.model.sql.CompletionScope;
import edu.zsc.ai.plugin.model.sql.CompletionTableRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MySqlCompletionParserTest {
    private final MySqlCompletionParser parser = MySqlCompletionParser.INSTANCE;

    private CompletionContext analyze(String sql) {
        return parser.analyze(sql, sql.length());
    }

    @Test
    void emptySqlIsKeywordScope() {
        CompletionContext context = analyze("");
        assertEquals(CompletionScope.KEYWORD, context.scope());
    }

    @Test
    void afterFromIsTableScope() {
        assertEquals(CompletionScope.TABLE, analyze("SELECT * FROM ").scope());
    }

    @Test
    void afterInsertIntoIsTableScope() {
        assertEquals(CompletionScope.TABLE, analyze("INSERT INTO ").scope());
    }

    @Test
    void selectListIsColumnScope() {
        assertEquals(CompletionScope.COLUMN, analyze("SELECT ").scope());
    }

    @Test
    void afterJoinIsJoinScope() {
        CompletionContext context = analyze("SELECT * FROM EMPLOYEE e JOIN ");
        assertEquals(CompletionScope.JOIN, context.scope());
        assertEquals(CompletionTableRef.of(null, "EMPLOYEE"), context.aliases().get("E"));
    }

    @Test
    void backtickQuotedIdentifierResolvesAliasWithExactCase() {
        String sql = "SELECT t. FROM `EMPLOYEE` t";
        int cursor = "SELECT t.".length();
        CompletionContext context = parser.analyze(sql, cursor);
        assertEquals(CompletionScope.QUALIFIED, context.scope());
        assertEquals("T", context.qualifier());
        assertEquals(CompletionTableRef.of(null, "EMPLOYEE"), context.aliases().get("T"));
    }

    @Test
    void backtickPartialWordDefinesReplaceRange() {
        String sql = "SELECT * FROM `Emp";
        CompletionContext context = analyze(sql);
        assertEquals(CompletionScope.TABLE, context.scope());
        assertEquals("SELECT * FROM ".length(), context.replaceStart());
        assertEquals(sql.length(), context.replaceEnd());
        assertTrue(context.quotedPrefix());
    }

    @Test
    void schemaTableDotResolvesToQualifiedTable() {
        // Unquoted identifiers are normalized uppercase (matching DM's shared model).
        CompletionContext context = analyze("SELECT db.EMPLOYEE.");
        assertEquals(CompletionScope.QUALIFIED, context.scope());
        assertEquals(CompletionTableRef.of("DB", "EMPLOYEE"), context.qualifiedTable());
    }

    @Test
    void unionBranchesKeepTheirOwnAliases() {
        String sql = "SELECT a. FROM T1 a UNION SELECT a. FROM T2 a";
        int cursor = sql.lastIndexOf("a.") + 2;
        CompletionContext context = parser.analyze(sql, cursor);
        assertEquals(CompletionScope.QUALIFIED, context.scope());
        assertEquals(CompletionTableRef.of(null, "T2"), context.aliases().get("A"));
    }

    @Test
    void replaceStatementIsRecognizedAsDml() {
        // REPLACE INTO expects a table next.
        assertEquals(CompletionScope.TABLE, analyze("REPLACE INTO ").scope());
    }

    @Test
    void limitIsNotMistakenForATableReference() {
        CompletionContext context = analyze("SELECT * FROM EMPLOYEE ORDER BY id LIMIT ");
        assertNull(context.qualifiedTable());
    }

    @Test
    void cteDefinitionsAreCollected() {
        String sql = "WITH cte AS (SELECT id FROM T) SELECT cte. FROM cte";
        int cursor = sql.lastIndexOf("cte.") + 4;
        CompletionContext context = parser.analyze(sql, cursor);
        assertEquals(CompletionScope.QUALIFIED, context.scope());
        assertEquals("CTE", context.qualifier());
    }

    @Test
    void hashCommentIsIgnored() {
        CompletionContext context = analyze("SELECT * FROM EMPLOYEE # trailing comment\nWHERE ");
        assertEquals(CompletionScope.COLUMN, context.scope());
    }
}
