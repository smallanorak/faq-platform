package com.faqplatform.it;

import com.faqplatform.openapi.support.AppCredentialStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 连真实 MySQL 的集成测试基类。
 *
 * <p>租户固定为 9001 / 9002 并复用现成令牌，避免污染演示租户 1；每个用例前后清理这两个租户的数据。
 * 数据库来源见 {@link ItDatabase}：Docker 优先，其次外部 JDBC，都没有时整个类跳过。</p>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "faq.admin.tokens[0].name=it-admin",
            "faq.admin.tokens[0].token=it-admin-token",
            "faq.admin.tokens[0].tenant-id=9001",
            "faq.admin.tokens[0].role=TENANT_ADMIN",
            "faq.openapi.store=memory",
            "faq.billing.mock-enabled=true",
            "faq.webhook.enabled=false",
            "faq.stat.aggregation.enabled=false",
            "faq.cluster.enabled=false",
            "springdoc.api-docs.enabled=false"
        })
@Import(CaptureDataSourceConfig.class)
public abstract class MySqlItBase {

    protected static final long TENANT_A = 9001L;
    protected static final long TENANT_B = 9002L;
    protected static final String ADMIN_TOKEN = "it-admin-token";
    protected static final String PLATFORM_TOKEN = "local-platform-token";
    protected static final String APP_ID = "it-app-a";
    protected static final String APP_SECRET = "it-secret-a";

    @LocalServerPort
    protected int port;

    @Autowired
    protected TestRestTemplate http;

    @Autowired
    protected JdbcTemplate jdbc;

    /** 凭据与 IP 策略在内存 store 里有缓存，跨用例改了库必须让缓存失效，否则读到上一类的状态。 */
    @Autowired(required = false)
    protected AppCredentialStore appCredentialStore;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", ItDatabase::url);
        registry.add("spring.datasource.username", ItDatabase::username);
        registry.add("spring.datasource.password", ItDatabase::password);
    }

    @BeforeEach
    void prepareTenants() {
        SqlCapture.reset();
        upsertTenant(TENANT_A, "it-tenant-a", "集成测试租户 A");
        upsertTenant(TENANT_B, "it-tenant-b", "集成测试租户 B");
        upsertCredential();
    }

    /**
     * 用表内明文凭据走真实解析路径（表优先、配置文件兜底）。
     * 集成测试不依赖主密钥，也就不会因为环境变量没配而跳过鉴权链路。
     */
    private void upsertCredential() {
        jdbc.update(
                "INSERT INTO tenant_app (tenant_id, app_id, app_secret, name, status, deleted) "
                        + "VALUES (?, ?, ?, 'IT App', 'ENABLED', 0) "
                        + "ON DUPLICATE KEY UPDATE tenant_id = VALUES(tenant_id), app_secret = VALUES(app_secret), "
                        + "app_secret_cipher = NULL, status = 'ENABLED', deleted = 0, ip_policy_mode = 'OFF'",
                TENANT_A,
                APP_ID,
                APP_SECRET);
        jdbc.update("DELETE FROM tenant_app_ip_rule WHERE tenant_id = ?", TENANT_A);
        if (appCredentialStore != null) {
            appCredentialStore.invalidate(APP_ID);
        }
    }

    @AfterEach
    void cleanTenants() {
        SqlCapture.reset();
        for (long tenantId : new long[] {TENANT_A, TENANT_B}) {
            jdbc.update("DELETE FROM user_session WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM webhook_delivery WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM tenant_webhook WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_synonym WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_version WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_item WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_category WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM tenant_phrase WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM qa_call_log WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM faq_feedback WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM audit_log WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM qa_stat_daily WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM tenant_app_ip_rule WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM tenant_app WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM admin_token WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM tenant WHERE id = ?", tenantId);
        }
    }

    private void upsertTenant(long id, String code, String name) {
        jdbc.update(
                "INSERT INTO tenant (id, code, name, isolation, status, max_faq, max_qps, deleted) "
                        + "VALUES (?, ?, ?, 'ROW', 'ENABLED', 5000, 50, 0) "
                        + "ON DUPLICATE KEY UPDATE status = 'ENABLED', deleted = 0, name = VALUES(name)",
                id,
                code,
                name);
    }

    protected String baseUrl() {
        return "http://127.0.0.1:" + port;
    }
}
