package com.faqplatform.tenant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.tenant.web.AdminProperties;
import com.faqplatform.tenant.web.AdminTokenStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 管理端令牌在线治理：创建/轮换/吊销的语义，以及「不能把管理台锁死」的两条防呆。
 */
class AdminTokenServiceTest {

    private static final String DDL = "CREATE TABLE admin_token ("
            + "id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(64) NOT NULL, "
            + "token_hash VARCHAR(64) NOT NULL, tenant_id BIGINT, "
            + "role VARCHAR(16) NOT NULL DEFAULT 'TENANT_ADMIN', enabled TINYINT NOT NULL DEFAULT 1, "
            + "remark VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
            + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, deleted TINYINT NOT NULL DEFAULT 0)";

    private JdbcTemplate jdbc;
    private AdminTokenStore store;
    private AdminTokenService service;
    private final List<FaqAuditEvent> audits = new ArrayList<>();

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:admin_token_service;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS admin_token");
        jdbc.execute(DDL);
        AdminProperties properties = new AdminProperties(true, "X-Admin-Token", List.of(), true);
        store = new AdminTokenStore(jdbc, properties, Duration.ZERO);
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof FaqAuditEvent audit) {
                audits.add(audit);
            }
        };
        service = new AdminTokenService(jdbc, store, null, publisher);
    }

    @Test
    @DisplayName("创建：自动生成 faq_ 前缀的高熵令牌，明文只在响应里出现一次")
    void createsGeneratedToken() {
        AdminTokenService.IssuedToken issued = service.create(
                new AdminTokenService.CreateCommand("reader", null, 1L, "READONLY", null, "给客服只读"), "tester");

        assertThat(issued.token()).startsWith("faq_").hasSizeGreaterThan(40);
        assertThat(issued.role()).isEqualTo("READONLY");
        AdminProperties.AdminToken resolved = store.find(issued.token()).orElseThrow();
        assertThat(resolved.tenantId()).isEqualTo(1L);
        assertThat(resolved.readonly()).isTrue();
        assertThat(resolved.displayName()).isEqualTo("reader");

        // 列表不含明文，也不含摘要
        AdminTokenService.TokenView view = service.list().get(0);
        assertThat(view.name()).isEqualTo("reader");
        assertThat(view.enabled()).isTrue();
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).action()).isEqualTo("TOKEN_CREATE");
        assertThat(audits.get(0).detail()).doesNotContain(issued.token());
    }

    @Test
    @DisplayName("创建：自定义明文可用；重名与缺 tenantId 被拒")
    void rejectsInvalidCreate() {
        service.create(
                new AdminTokenService.CreateCommand("ops", "custom-token-at-least-16", 1L, null, null, null), "tester");
        assertThat(store.find("custom-token-at-least-16")).isPresent();

        assertThatThrownBy(() -> service.create(
                        new AdminTokenService.CreateCommand("ops", "another-token-16-chars", 1L, null, null, null),
                        "tester"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已存在");
        assertThatThrownBy(() -> service.create(
                        new AdminTokenService.CreateCommand("noTenant", null, null, null, null, null), "tester"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("tenantId");
        assertThatThrownBy(() -> service.create(
                        new AdminTokenService.CreateCommand("bad/name", null, 1L, null, null, null), "tester"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("令牌名");
    }

    @Test
    @DisplayName("轮换：旧令牌立刻失效，新令牌可用")
    void rotateReplacesToken() {
        AdminTokenService.IssuedToken first =
                service.create(new AdminTokenService.CreateCommand("ops", null, 1L, null, null, null), "tester");
        AdminTokenService.IssuedToken rotated = service.rotate(first.id(), "tester");

        assertThat(rotated.token()).isNotEqualTo(first.token());
        assertThat(store.find(first.token())).isEmpty();
        assertThat(store.find(rotated.token())).isPresent();
    }

    @Test
    @DisplayName("防呆：不允许吊销或停用最后一个启用中的 TENANT_ADMIN")
    void refusesToLockOutTheLastAdmin() {
        AdminTokenService.IssuedToken only = service.create(
                new AdminTokenService.CreateCommand("only-admin", null, 1L, "TENANT_ADMIN", null, null), "tester");

        assertThatThrownBy(() -> service.delete(only.id(), "tester"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("最后一个");
        assertThatThrownBy(() -> service.update(
                        only.id(), new AdminTokenService.UpdateCommand(null, null, false, null), "tester"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("最后一个");

        // 有第二个启用中的管理令牌后就可以正常吊销
        service.create(new AdminTokenService.CreateCommand("backup-admin", null, 1L, null, null, null), "tester");
        service.delete(only.id(), "tester");
        assertThat(service.list()).extracting(AdminTokenService.TokenView::name).containsExactly("backup-admin");
    }

    @Test
    @DisplayName("只读令牌不参与「最后一个管理令牌」判定，可以随时吊销")
    void readonlyTokenCanAlwaysBeDeleted() {
        service.create(new AdminTokenService.CreateCommand("admin", null, 1L, "TENANT_ADMIN", null, null), "tester");
        AdminTokenService.IssuedToken reader = service.create(
                new AdminTokenService.CreateCommand("reader", null, 1L, "READONLY", null, null), "tester");

        service.delete(reader.id(), "tester");
        assertThat(service.list()).extracting(AdminTokenService.TokenView::name).containsExactly("admin");
    }
}
