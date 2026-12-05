package com.faqplatform.faq.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 文档导入：markdown 分段、无 LLM 时退化为分段草稿、格式校验。
 */
class FaqDocumentServiceTest {

    private JdbcTemplate jdbcTemplate;
    private FaqService faqService;
    private FaqDocumentService documentService;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:doc-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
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
        this.documentService = new FaqDocumentService(faqService, emptyRegistry(), e -> {});
    }

    @Test
    void importMarkdownCreatesDrafts() {
        String md = "# 如何申请退款\n在订单页点击申请退款。\n\n# 如何修改收货地址\n在个人中心修改。";
        FaqDocumentService.ImportReport report = documentService.importDocument(
                1L, "faq.md", md.getBytes(StandardCharsets.UTF_8), null);

        assertEquals(2, report.created());
        assertEquals(2, report.questions().size());
        FaqDoc first = faqService.require(1L, faqService.findIdByQuestion(1L, "如何申请退款").orElseThrow());
        assertEquals(FaqDoc.Status.DRAFT, first.status(), "文档导入应生成草稿，不直接进线上召回");
    }

    @Test
    void rejectsUnsupportedFormat() {
        assertThrows(
                BizException.class,
                () -> documentService.importDocument(1L, "a.pdf", "x".getBytes(StandardCharsets.UTF_8), null));
    }

    private ObjectProvider<PluginRegistry> emptyRegistry() {
        return new ObjectProvider<>() {
            @Override
            public PluginRegistry getObject() {
                return null;
            }

            @Override
            public PluginRegistry getObject(Object... args) {
                return null;
            }

            @Override
            public PluginRegistry getIfAvailable() {
                return null;
            }

            @Override
            public PluginRegistry getIfUnique() {
                return null;
            }
        };
    }
}
