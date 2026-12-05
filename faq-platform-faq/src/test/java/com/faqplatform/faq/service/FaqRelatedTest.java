package com.faqplatform.faq.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.model.FaqDoc;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * FAQ 关联问题：整体替换、按序查询、无效目标校验。
 */
class FaqRelatedTest {

    private FaqService faqService;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:related-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        FaqCategoryService categoryService = new FaqCategoryService(jdbcTemplate, e -> {});
        this.faqService = new FaqService(
                jdbcTemplate,
                e -> {},
                null,
                new FaqVersionService(jdbcTemplate),
                categoryService,
                new ObjectMapper(),
                new FaqQueryService(jdbcTemplate));
    }

    @Test
    void replaceAndQueryRelated() {
        Long a = faqService.create(1L, command("如何申请退款", true), null);
        Long b = faqService.create(1L, command("如何修改地址", true), null);
        faqService.replaceRelated(1L, a, List.of(b), null);

        List<FaqDoc> related = faqService.relatedOf(1L, a);

        assertEquals(1, related.size());
        assertEquals(b, related.get(0).id());
    }

    @Test
    void replaceRelatedRejectsInvalidTarget() {
        Long a = faqService.create(1L, command("如何申请退款", true), null);

        assertThrows(BizException.class, () -> faqService.replaceRelated(1L, a, List.of(9999L), null));
    }

    private FaqCommand command(String question, boolean publish) {
        return new FaqCommand(question, "答案", FaqDoc.AnswerType.TEXT, null, List.of(), List.of(), 0, publish);
    }
}
