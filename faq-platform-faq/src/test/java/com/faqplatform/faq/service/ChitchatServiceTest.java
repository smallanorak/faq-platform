package com.faqplatform.faq.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 闲聊问答：精确/包含匹配、启停与软删后缓存失效。
 */
class ChitchatServiceTest {

    private JdbcTemplate jdbcTemplate;
    private ChitchatService chitchatService;
    private final List<Object> events = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:chitchat-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.chitchatService = new ChitchatService(jdbcTemplate, events::add);
    }

    @Test
    void matchReturnsAnswerForExactOrContained() {
        chitchatService.create(1L, new ChitchatService.ChitchatCommand("你好", "你好，请问有什么可以帮你？", 0, true), null);

        assertEquals("你好，请问有什么可以帮你？", chitchatService.match(1L, "你好").orElseThrow());
        assertTrue(chitchatService.match(1L, "你好呀").isPresent(), "包含匹配也应命中");
        assertTrue(chitchatService.match(1L, "退款怎么退").isEmpty());
    }

    @Test
    void disabledEntryDoesNotMatch() {
        long id = chitchatService.create(1L, new ChitchatService.ChitchatCommand("在吗", "在的", 0, true), null);
        chitchatService.setEnabled(1L, id, false, null);

        assertTrue(chitchatService.match(1L, "在吗").isEmpty());
    }

    @Test
    void deleteSoftRemovesAndClearsCache() {
        long id = chitchatService.create(1L, new ChitchatService.ChitchatCommand("谢谢", "不客气", 0, true), null);
        chitchatService.delete(1L, id, null);

        assertTrue(chitchatService.list(1L).isEmpty());
        assertTrue(chitchatService.match(1L, "谢谢").isEmpty());
    }
}
