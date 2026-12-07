package com.faqplatform.it;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class TenantSqlContractTest {

    private static final Set<String> TABLES = Set.of("faq_item", "bill", "user_session");

    @Test
    void selectMustFilterAfterWhereOrJoinOn() {
        assertTrue(violations("SELECT * FROM faq_item WHERE tenant_id = ?").isEmpty());
        assertTrue(violations("SELECT * FROM faq_item i JOIN bill b ON b.tenant_id = i.tenant_id")
                .isEmpty());
        assertTrue(violations(
                        "SELECT t.id, SUM(b.amount) FROM bill b JOIN faq_item i ON i.tenant_id = b.tenant_id WHERE i.id = ?")
                .isEmpty());
        assertFalse(violations("SELECT tenant_id, question FROM faq_item").isEmpty());
        assertFalse(violations("SELECT * FROM faq_item i JOIN bill b ON b.id = i.id")
                .isEmpty());
    }

    @Test
    void insertMustListTenantColumn() {
        assertTrue(violations("INSERT INTO faq_item (tenant_id, question) VALUES (?, ?)")
                .isEmpty());
        assertFalse(violations("INSERT INTO faq_item (question) VALUES (?)").isEmpty());
    }

    @Test
    void updateAndDeleteMustFilterByTenant() {
        assertTrue(violations("UPDATE faq_item SET question = ? WHERE tenant_id = ? AND id = ?")
                .isEmpty());
        assertFalse(violations("UPDATE faq_item SET tenant_id = ? WHERE id = ?").isEmpty());
        assertTrue(violations("DELETE FROM faq_item WHERE tenant_id = ? AND id = ?")
                .isEmpty());
        assertFalse(violations("DELETE FROM faq_item WHERE id = ?").isEmpty());
    }

    @Test
    void whitelistOnlySuppressesMatchingStatement() {
        List<TenantSqlContract.Allowed> allowed = List.of(new TenantSqlContract.Allowed(
                Pattern.compile("(?i)FROM\\s+USER_SESSION\\b.*\\bWHERE\\b.*\\bTOKEN_HASH\\b"), "会话摘要查找"));
        assertTrue(TenantSqlContract.violations(
                        List.of("SELECT * FROM user_session WHERE token_hash = ?"), TABLES, allowed)
                .isEmpty());
        assertFalse(TenantSqlContract.violations(List.of("SELECT * FROM user_session"), TABLES, allowed)
                .isEmpty());
    }

    @Test
    void stringLiteralsAndCommentsDoNotCreateFalseMatches() {
        assertTrue(violations("SELECT * FROM faq_item WHERE question = 'from bill' AND tenant_id = ?")
                .isEmpty());
        assertTrue(violations("/* FROM bill */ SELECT * FROM faq_item WHERE tenant_id = ?")
                .isEmpty());
    }

    private static List<String> violations(String sql) {
        return TenantSqlContract.violations(List.of(sql), TABLES, List.of());
    }
}
