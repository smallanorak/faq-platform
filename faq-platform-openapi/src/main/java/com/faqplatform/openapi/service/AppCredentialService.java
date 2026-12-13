package com.faqplatform.openapi.service;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.net.CidrBlock;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.AppCredentialStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 接入应用凭据治理：平台端开通/改配额式地管理 appId 与密钥。
 *
 * <p>为什么密钥不落明文：一旦库被拖走，明文密钥等于所有接入方通行证。
 * 这里用 {@link SecretCipher}（AES-256-GCM）加密后只存密文，主密钥只存在于部署环境变量。</p>
 *
 * <p>为什么 appId 不可改：appId 参与签名串，改了等于换一个应用；需要换标识就新建一个再停用旧的，
 * 这样审计与历史调用日志都还能对上号。</p>
 */
public class AppCredentialService {

    private static final Logger log = LoggerFactory.getLogger(AppCredentialService.class);

    private static final Pattern APP_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,63}$");

    private static final int MIN_SECRET_LENGTH = 16;

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /** 门户自助应用的默认 QPS：凭据一旦外发就在公网裸奔，默认值必须有限。 */
    private static final int SELF_SERVICE_DEFAULT_QPS = 10;

    private static final String SQL_INSERT_SELF = "INSERT INTO tenant_app (tenant_id, app_id, app_secret_cipher, "
            + "name, status, max_qps, expires_at, remark, created_by, secret_rotated_at) "
            + "VALUES (?, ?, ?, ?, 'ENABLED', ?, NULL, ?, ?, CURRENT_TIMESTAMP(3))";

    private static final String SQL_LIST = "SELECT app_id, tenant_id, name, status, max_qps, expires_at, "
            + "ip_policy_mode, app_secret, app_secret_cipher, secret_rotated_at, updated_at FROM tenant_app "
            + "WHERE deleted = 0 ORDER BY id";

    private static final String SQL_FIND = "SELECT id FROM tenant_app WHERE app_id = ? AND deleted = 0";

    private static final String SQL_INSERT = "INSERT INTO tenant_app (tenant_id, app_id, app_secret_cipher, "
            + "name, status, max_qps, expires_at, secret_rotated_at) VALUES (?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3))";

    private static final String SQL_UPDATE = "UPDATE tenant_app SET tenant_id = ?, name = ?, status = ?, "
            + "max_qps = ?, expires_at = ? WHERE app_id = ? AND deleted = 0";

    private static final String SQL_ROTATE = "UPDATE tenant_app SET app_secret_cipher = ?, app_secret = NULL, "
            + "secret_rotated_at = CURRENT_TIMESTAMP(3) WHERE app_id = ? AND deleted = 0";

    private static final String SQL_DELETE = "UPDATE tenant_app SET deleted = 1 WHERE app_id = ? AND deleted = 0";

    private static final String SQL_LIST_TENANT = "SELECT app_id, name, status, max_qps, expires_at, created_at, "
            + "last_used_at, remark, ip_policy_mode, app_secret, app_secret_cipher FROM tenant_app "
            + "WHERE tenant_id = ? AND deleted = 0 ORDER BY id";

    private static final String SQL_COUNT_TENANT =
            "SELECT COUNT(*) FROM tenant_app WHERE tenant_id = ? AND deleted = 0";

    private final JdbcTemplate jdbc;

    private final OpenApiProperties properties;

    private final SecretCipher cipher;

    private final TenantGuard tenantGuard;

    private final AppCredentialStore store;

    private final ApplicationEventPublisher eventPublisher;

    public AppCredentialService(
            JdbcTemplate jdbc,
            OpenApiProperties properties,
            SecretCipher cipher,
            TenantGuard tenantGuard,
            AppCredentialStore store,
            ApplicationEventPublisher eventPublisher) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.cipher = cipher;
        this.tenantGuard = tenantGuard;
        this.store = store;
        this.eventPublisher = eventPublisher;
    }

    /** 数据库应用与配置文件应用的合并视图，密钥一律掩码。 */
    public List<AppView> list() {
        Map<String, AppView> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(SQL_LIST)) {
            String appId = String.valueOf(row.get("app_id"));
            merged.put(
                    appId,
                    new AppView(
                            appId,
                            toLong(row.get("tenant_id")),
                            row.get("name") == null ? null : row.get("name").toString(),
                            row.get("status") == null ? null : row.get("status").toString(),
                            maskedSecret(row),
                            "DB",
                            toInstant(row.get("secret_rotated_at")),
                            toInt(row.get("max_qps")),
                            toInstant(row.get("expires_at")),
                            row.get("ip_policy_mode") == null
                                    ? "OFF"
                                    : row.get("ip_policy_mode").toString()));
        }
        for (OpenApiProperties.AppCredential app : properties.apps()) {
            merged.putIfAbsent(
                    app.appId(),
                    new AppView(
                            app.appId(),
                            app.tenantId(),
                            null,
                            "ENABLED",
                            mask(app.appSecret()),
                            "CONFIG",
                            null,
                            app.maxQps(),
                            null,
                            app.ipPolicyMode()));
        }
        return new ArrayList<>(merged.values());
    }

    // ------------------------------------------------------------------
    // 门户自助：租户只能看见、只能改自己的凭据。租户身份来自会话，不由请求参数决定。
    // ------------------------------------------------------------------

    /** 本租户的凭据列表（含配置文件声明的只读凭据），密钥一律掩码。 */
    public List<ConsoleAppView> listForTenant(long tenantId) {
        List<ConsoleAppView> views = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(SQL_LIST_TENANT, tenantId)) {
            views.add(new ConsoleAppView(
                    String.valueOf(row.get("app_id")),
                    row.get("name") == null ? null : row.get("name").toString(),
                    row.get("status") == null ? null : row.get("status").toString(),
                    maskedSecret(row),
                    "DB",
                    toInt(row.get("max_qps")),
                    toInstant(row.get("expires_at")),
                    toInstant(row.get("created_at")),
                    toInstant(row.get("last_used_at")),
                    row.get("remark") == null ? null : row.get("remark").toString(),
                    row.get("ip_policy_mode") == null
                            ? "OFF"
                            : row.get("ip_policy_mode").toString()));
        }
        for (OpenApiProperties.AppCredential app : properties.apps()) {
            if (app.tenantId() == null || app.tenantId() != tenantId) {
                continue;
            }
            views.add(new ConsoleAppView(
                    app.appId(),
                    null,
                    "ENABLED",
                    mask(app.appSecret()),
                    "CONFIG",
                    app.maxQps(),
                    null,
                    null,
                    null,
                    "由配置文件 faq.openapi.apps 管理",
                    app.ipPolicyMode()));
        }
        return views;
    }

    public int countForTenant(long tenantId) {
        Integer count = jdbc.queryForObject(SQL_COUNT_TENANT, Integer.class, tenantId);
        return count == null ? 0 : count;
    }

    /**
     * 门户申请凭据：appId 与 secret 全部服务端生成，明文只在本次响应出现。
     *
     * <p>没有配置主密钥时直接拒绝：签发了也存不下密文，宁可当场报错也不给一个用不了的凭据。</p>
     */
    @Transactional
    public IssuedApp createForTenant(
            long tenantId,
            String name,
            String remark,
            List<IpRuleCommand> ipRules,
            String ipPolicyMode,
            Long createdBy,
            String operator) {
        requireCipherConfigured();
        // 门户申请同样是“白名单必填”：先把规则校验完，再生成 appId 落库
        List<NormalizedRule> initialRules = normalizeRules(ipRules);
        IpPolicy.Mode initialMode = ipPolicyMode == null ? IpPolicy.Mode.ENFORCE : parseMode(ipPolicyMode);
        if (!hasEffectiveRule(initialRules)) {
            throw new BizException(
                    ErrorCode.PARAM_INVALID, "申请接入凭据必须配置至少一条已启用且未过期的 IP 白名单（CIDR 或单个 IP）");
        }
        String appId = generateAppId();
        String secret = generateSecret();
        String displayName = name == null || name.isBlank() ? "默认应用" : name.trim();
        jdbc.update(
                SQL_INSERT_SELF,
                tenantId,
                appId,
                cipher.encrypt(secret),
                displayName,
                SELF_SERVICE_DEFAULT_QPS,
                remark,
                createdBy);
        store.invalidate(appId);
        applyIpPolicy(tenantId, appId, initialMode, initialRules, createdBy, operator);
        publish("APP_SELF_CREATE", appId, tenantId, "name=" + nullToDash(displayName) + ", source=CONSOLE", operator);
        log.info("门户申请接入应用：appId={}, tenantId={}, operator={}", appId, tenantId, operator);
        return new IssuedApp(findConsoleView(tenantId, appId), secret);
    }

    /** 兼容旧调用：没有白名单参数时按“缺规则”直接拒绝，避免绕过必填校验。 */
    public IssuedApp createForTenant(long tenantId, String name, String remark, Long createdBy, String operator) {
        return createForTenant(tenantId, name, remark, null, null, createdBy, operator);
    }

    /** 门户轮换密钥：旧密钥立即失效（双活窗口见方案，需新增列，放到后续批次）。 */
    public IssuedApp rotateForTenant(long tenantId, String appId, String operator) {
        requireOwned(tenantId, appId);
        requireCipherConfigured();
        String secret = generateSecret();
        jdbc.update(SQL_ROTATE, cipher.encrypt(secret), appId);
        store.invalidate(appId);
        publish("APP_SELF_ROTATE", appId, tenantId, "secret=rotated", operator);
        log.info("门户轮换接入密钥：appId={}, tenantId={}, operator={}", appId, tenantId, operator);
        return new IssuedApp(findConsoleView(tenantId, appId), secret);
    }

    /** 门户启停/改名/改过期时间；密钥轮换走独立接口，这里忽略 secret。 */
    public ConsoleAppView updateForTenant(long tenantId, String appId, SelfUpdateCommand command, String operator) {
        Map<String, Object> current = requireOwned(tenantId, appId);
        String name = command.name() != null
                ? command.name()
                : (current.get("name") == null ? null : current.get("name").toString());
        String status = command.enabled() == null
                ? String.valueOf(current.get("status"))
                : (command.enabled() ? "ENABLED" : "DISABLED");
        int maxQps = command.maxQps() == null ? toInt(current.get("max_qps")) : Math.max(command.maxQps(), 0);
        Object expiresAt;
        if (Boolean.TRUE.equals(command.clearExpiresAt())) {
            expiresAt = null;
        } else if (command.expiresAt() != null) {
            expiresAt = toTimestamp(command.expiresAt());
        } else {
            expiresAt = toTimestamp(toInstant(current.get("expires_at")));
        }
        jdbc.update(
                "UPDATE tenant_app SET name = ?, status = ?, max_qps = ?, expires_at = ? "
                        + "WHERE app_id = ? AND tenant_id = ? AND deleted = 0",
                name,
                status,
                maxQps,
                expiresAt,
                appId,
                tenantId);
        store.invalidate(appId);
        publish("APP_SELF_UPDATE", appId, tenantId, "status=" + status + ", maxQps=" + maxQps, operator);
        return findConsoleView(tenantId, appId);
    }

    /**
     * 读取应用 IP 策略。数据库应用返回真实规则；配置文件应用只读返回 yaml 中的规则。
     */
    public IpPolicyView getIpPolicy(long tenantId, String rawAppId) {
        String appId = normalizeAppId(rawAppId);
        Map<String, Object> row = findDbPolicyRow(appId);
        if (row == null) {
            OpenApiProperties.AppCredential app = properties
                    .find(appId)
                    .filter(item -> item.tenantId() != null && item.tenantId() == tenantId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId));
            List<IpRuleView> rules = new ArrayList<>();
            long id = 0;
            for (String cidr : app.allowedCidrs()) {
                rules.add(new IpRuleView(--id, cidr, null, true, null));
            }
            return new IpPolicyView(appId, app.ipPolicyMode(), "CONFIG", rules);
        }
        requireOwner(row, tenantId, appId);
        List<IpRuleView> rules = jdbc.query(
                "SELECT id, cidr, remark, enabled, expires_at FROM tenant_app_ip_rule "
                        + "WHERE tenant_id = ? AND app_id = ? ORDER BY id",
                (rs, rowNum) -> new IpRuleView(
                        rs.getLong("id"),
                        rs.getString("cidr"),
                        rs.getString("remark"),
                        rs.getBoolean("enabled"),
                        toInstant(rs.getObject("expires_at"))),
                tenantId,
                appId);
        return new IpPolicyView(
                appId,
                row.get("ip_policy_mode") == null
                        ? "OFF"
                        : row.get("ip_policy_mode").toString(),
                "DB",
                rules);
    }

    /**
     * 覆盖式保存 IP 策略：先整体校验，再在同一事务里改模式并重建规则。
     *
     * <p>采用覆盖而不是逐条增删，避免控制台保存到一半留下“模式已开、规则只写了一半”的中间态。</p>
     */
    @Transactional
    public IpPolicyView updateIpPolicy(
            long tenantId, String rawAppId, IpPolicyCommand command, Long userId, String operator) {
        String appId = normalizeAppId(rawAppId);
        Map<String, Object> row = findDbPolicyRow(appId);
        if (row == null) {
            if (properties.find(appId).isPresent()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "appId " + appId + " 由配置文件管理，不能在此修改 IP 策略");
            }
            throw new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId);
        }
        requireOwner(row, tenantId, appId);
        IpPolicy.Mode mode = parseMode(command.mode());
        List<NormalizedRule> normalized = normalizeRules(command.rules());
        if (mode != IpPolicy.Mode.OFF && !hasEffectiveRule(normalized)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "启用 IP 策略时至少需要一条已启用且未过期的 CIDR 规则");
        }
        applyIpPolicy(tenantId, appId, mode, normalized, userId, operator);
        return getIpPolicy(tenantId, appId);
    }

    /**
     * 覆盖式写入 IP 策略：改模式 + 重建规则 + 失效缓存 + 审计。
     *
     * <p>调用方负责校验归属与规则有效性；创建凭据时复用本方法写入初始白名单。</p>
     */
    private void applyIpPolicy(
            long tenantId,
            String appId,
            IpPolicy.Mode mode,
            List<NormalizedRule> normalized,
            Long userId,
            String operator) {
        List<String> previousCidrs = jdbc.queryForList(
                "SELECT cidr FROM tenant_app_ip_rule WHERE tenant_id = ? AND app_id = ?",
                String.class,
                tenantId,
                appId);
        Set<String> previous = new HashSet<>(previousCidrs);
        Set<String> next = new HashSet<>();
        for (NormalizedRule rule : normalized) {
            next.add(rule.cidr());
        }
        int added = (int) next.stream().filter(cidr -> !previous.contains(cidr)).count();
        int removed =
                (int) previous.stream().filter(cidr -> !next.contains(cidr)).count();
        jdbc.update(
                "UPDATE tenant_app SET ip_policy_mode = ? WHERE app_id = ? AND tenant_id = ? AND deleted = 0",
                mode.name(),
                appId,
                tenantId);
        jdbc.update("DELETE FROM tenant_app_ip_rule WHERE tenant_id = ? AND app_id = ?", tenantId, appId);
        for (NormalizedRule rule : normalized) {
            jdbc.update(
                    "INSERT INTO tenant_app_ip_rule "
                            + "(tenant_id, app_id, cidr, remark, enabled, expires_at, created_by) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    tenantId,
                    appId,
                    rule.cidr(),
                    rule.remark(),
                    rule.enabled() ? 1 : 0,
                    toTimestamp(rule.expiresAt()),
                    userId);
        }
        store.invalidate(appId);
        publish(
                "APP_IP_POLICY_UPDATE",
                appId,
                tenantId,
                "mode=" + mode.name() + ", rules=" + normalized.size() + ", added=" + added + ", removed=" + removed,
                operator);
        log.info(
                "更新接入应用 IP 策略：appId={}, tenantId={}, mode={}, rules={}, operator={}",
                appId,
                tenantId,
                mode,
                normalized.size(),
                operator);
    }

    /** 平台端应急关闭 IP 策略：只改模式，不删除规则，便于租户恢复后重新开启。 */
    @Transactional
    public AppView forceIpPolicyOff(String rawAppId, String operator) {
        String appId = normalizeAppId(rawAppId);
        if (properties.find(appId).isPresent()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "appId " + appId + " 由配置文件管理，不能强制修改 IP 策略");
        }
        Map<String, Object> current = requireDbApp(appId);
        Long tenantId = toLong(current.get("tenant_id"));
        jdbc.update("UPDATE tenant_app SET ip_policy_mode = 'OFF' WHERE app_id = ? AND deleted = 0", appId);
        store.invalidate(appId);
        publish("APP_IP_POLICY_FORCE_OFF", appId, tenantId, "mode=OFF", operator);
        log.warn("平台端强制关闭接入应用 IP 策略：appId={}, tenantId={}, operator={}", appId, tenantId, operator);
        return findView(appId);
    }

    /** 应用归属迁移时同步规则表租户，避免规则仍在旧租户下被新租户读到或漏读。 */
    private void moveRulesToTenant(String appId, Long oldTenantId, Long newTenantId) {
        if (oldTenantId == null || newTenantId == null || Objects.equals(oldTenantId, newTenantId)) {
            return;
        }
        jdbc.update(
                "UPDATE tenant_app_ip_rule SET tenant_id = ? WHERE app_id = ? AND tenant_id = ?",
                newTenantId,
                appId,
                oldTenantId);
    }

    private Map<String, Object> findDbPolicyRow(String appId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT tenant_id, ip_policy_mode FROM tenant_app WHERE app_id = ? AND deleted = 0", appId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 按 appId 反查归属租户：平台端没有租户上下文，签发凭据后要直接配 IP 白名单，
     * 需要先拿到归属租户再走同一套 IP 策略读写（审计里也能对上 tenantId）。
     */
    public long tenantIdOf(String rawAppId) {
        String appId = normalizeAppId(rawAppId);
        Map<String, Object> row = findDbPolicyRow(appId);
        Long tenantId = row == null ? null : toLong(row.get("tenant_id"));
        if (tenantId == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId);
        }
        return tenantId;
    }

    private static void requireOwner(Map<String, Object> row, long tenantId, String appId) {
        Long owner = toLong(row.get("tenant_id"));
        if (owner == null || owner != tenantId) {
            throw new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId);
        }
    }

    private static IpPolicy.Mode parseMode(String raw) {
        try {
            return IpPolicy.parseMode(raw);
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, ex.getMessage());
        }
    }

    /** 有效规则：已启用且未过期；防止把 ENFORCE/OBSERVE 保存成“必然全拒”或“全部 WOULD_DENY”。 */
    private static boolean hasEffectiveRule(List<NormalizedRule> rules) {
        Instant now = Instant.now();
        return rules.stream()
                .anyMatch(rule -> rule.enabled()
                        && (rule.expiresAt() == null || rule.expiresAt().isAfter(now)));
    }

    private static List<NormalizedRule> normalizeRules(List<IpRuleCommand> rawRules) {
        if (rawRules == null || rawRules.isEmpty()) {
            return List.of();
        }
        if (rawRules.size() > IpPolicy.MAX_RULES) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单个应用最多 " + IpPolicy.MAX_RULES + " 条 IP 规则");
        }
        List<NormalizedRule> result = new ArrayList<>(rawRules.size());
        Set<String> seen = new HashSet<>();
        for (IpRuleCommand raw : rawRules) {
            if (raw == null || raw.cidr() == null || raw.cidr().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "CIDR 不能为空");
            }
            CidrBlock block;
            try {
                block = CidrBlock.parse(withImplicitPrefix(raw.cidr()));
            } catch (IllegalArgumentException ex) {
                throw new BizException(ErrorCode.PARAM_INVALID, ex.getMessage());
            }
            if (!seen.add(block.canonical())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "重复的 CIDR：" + block.canonical());
            }
            String remark = raw.remark() == null ? null : raw.remark().trim();
            if (remark != null && remark.length() > 255) {
                throw new BizException(ErrorCode.PARAM_INVALID, "规则备注不能超过 255 字");
            }
            result.add(new NormalizedRule(
                    block.canonical(),
                    remark == null || remark.isEmpty() ? null : remark,
                    raw.enabled() == null || raw.enabled(),
                    raw.expiresAt()));
        }
        return result;
    }

    private record NormalizedRule(String cidr, String remark, boolean enabled, Instant expiresAt) {}

    /** 只填单个 IP 时按主机地址补齐前缀，和页面提示「CIDR 或单个 IP」保持一致。 */
    private static String withImplicitPrefix(String raw) {
        String value = raw.trim();
        if (value.isEmpty() || value.indexOf('/') >= 0) {
            return value;
        }
        return value + (value.indexOf(':') >= 0 ? "/128" : "/32");
    }

    public record IpRuleCommand(String cidr, String remark, Boolean enabled, Instant expiresAt) {}

    public record IpRuleView(long id, String cidr, String remark, boolean enabled, Instant expiresAt) {}

    public record IpPolicyView(String appId, String mode, String source, List<IpRuleView> rules) {}

    public record IpPolicyCommand(String mode, List<IpRuleCommand> rules) {}

    /** 门户删除：软删，历史调用日志仍能解析 appId。 */
    public void deleteForTenant(long tenantId, String appId, String operator) {
        requireOwned(tenantId, appId);
        jdbc.update(
                "UPDATE tenant_app SET deleted = 1 WHERE app_id = ? AND tenant_id = ? AND deleted = 0",
                appId,
                tenantId);
        store.invalidate(appId);
        publish("APP_SELF_DELETE", appId, tenantId, "deleted=1", operator);
        log.info("门户删除接入应用：appId={}, tenantId={}, operator={}", appId, tenantId, operator);
    }

    /** 归属校验：不属于本租户一律按「不存在」处理，不泄露别家 appId 是否存在。 */
    private Map<String, Object> requireOwned(long tenantId, String rawAppId) {
        String appId = normalizeAppId(rawAppId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT tenant_id, name, status, max_qps, expires_at FROM tenant_app WHERE app_id = ? AND deleted = 0",
                appId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId);
        }
        Long owner = toLong(rows.get(0).get("tenant_id"));
        if (owner == null || owner != tenantId) {
            throw new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId);
        }
        return rows.get(0);
    }

    private ConsoleAppView findConsoleView(long tenantId, String appId) {
        return listForTenant(tenantId).stream()
                .filter(view -> view.appId().equals(appId))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId));
    }

    /** 门户 appId：{@code faq_} + 16 位 [a-z0-9]，天然满足全局唯一与签名串友好。 */
    private static String generateAppId() {
        String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
        java.security.SecureRandom random = RANDOM;
        StringBuilder builder = new StringBuilder("faq_");
        for (int i = 0; i < 16; i++) {
            builder.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return builder.toString();
    }

    /** 32 字节随机数转 base64url（43 位），满足签名密钥的最小长度与熵要求。 */
    private static String generateSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Transactional
    public AppView create(CreateCommand command, String operator) {
        String appId = normalizeAppId(command.appId());
        String secret = requireSecret(command.secret());
        requireCipherConfigured();
        if (properties.find(appId).isPresent()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "appId " + appId + " 由配置文件 faq.openapi.apps 管理，不能在平台端重复创建");
        }
        if (!jdbc.queryForList(SQL_FIND, appId).isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "appId " + appId + " 已存在");
        }
        requireActiveTenant(command.tenantId());
        // 白名单在创建时就是必填项：先把 CIDR 校验完再落库，避免应用建出来却没有一条可用规则
        List<NormalizedRule> initialRules = normalizeRules(command.ipRules());
        IpPolicy.Mode initialMode =
                command.ipPolicyMode() == null ? IpPolicy.Mode.ENFORCE : parseMode(command.ipPolicyMode());
        if (!hasEffectiveRule(initialRules)) {
            throw new BizException(
                    ErrorCode.PARAM_INVALID, "创建接入凭据必须配置至少一条已启用且未过期的 IP 白名单（CIDR 或单个 IP）");
        }
        int maxQps = command.maxQps() == null ? 0 : Math.max(command.maxQps(), 0);
        jdbc.update(
                SQL_INSERT,
                command.tenantId(),
                appId,
                cipher.encrypt(secret),
                command.name(),
                command.enabled() ? "ENABLED" : "DISABLED",
                maxQps,
                toTimestamp(command.expiresAt()));
        store.invalidate(appId);
        // 同一事务内写入初始白名单；失败则整笔回滚，不留下“能调用但没白名单”的凭据
        applyIpPolicy(command.tenantId(), appId, initialMode, initialRules, null, operator);
        publish(
                "APP_CREATE",
                appId,
                command.tenantId(),
                "name=" + nullToDash(command.name()) + ", status=" + (command.enabled() ? "ENABLED" : "DISABLED")
                        + ", maxQps=" + maxQps
                        + ", expiresAt="
                        + nullToDash(
                                command.expiresAt() == null
                                        ? null
                                        : command.expiresAt().toString()),
                operator);
        log.info("平台端创建接入应用：appId={}, tenantId={}, operator={}", appId, command.tenantId(), operator);
        return findView(appId);
    }

    /** 更新元信息（租户、名称、启停）；密钥轮换走独立分支，改名不影响密钥。 */
    @Transactional
    public AppView update(String rawAppId, UpdateCommand command, String operator) {
        String appId = normalizeAppId(rawAppId);
        Map<String, Object> current = requireDbApp(appId);
        Long tenantId = command.tenantId() != null ? command.tenantId() : toLong(current.get("tenant_id"));
        if (command.tenantId() != null) {
            requireActiveTenant(tenantId);
        }
        String name = command.name() != null ? command.name() : null;
        String status = command.enabled() != null ? (command.enabled() ? "ENABLED" : "DISABLED") : null;
        // 配额与过期时间均为「不传即不改」：max_qps 传 0 表示显式取消应用级覆盖
        int maxQps = command.maxQps() == null ? toInt(current.get("max_qps")) : Math.max(command.maxQps(), 0);
        Object expiresAt;
        if (Boolean.TRUE.equals(command.clearExpiresAt())) {
            expiresAt = null;
        } else if (command.expiresAt() != null) {
            expiresAt = toTimestamp(command.expiresAt());
        } else {
            expiresAt = toTimestamp(toInstant(current.get("expires_at")));
        }
        jdbc.update(
                SQL_UPDATE,
                tenantId,
                name == null
                        ? (current.get("name") == null
                                ? null
                                : current.get("name").toString())
                        : name,
                status == null ? String.valueOf(current.get("status")) : status,
                maxQps,
                expiresAt,
                appId);
        moveRulesToTenant(appId, toLong(current.get("tenant_id")), tenantId);
        boolean rotated = command.secret() != null && !command.secret().isBlank();
        if (rotated) {
            requireCipherConfigured();
            jdbc.update(SQL_ROTATE, cipher.encrypt(requireSecret(command.secret())), appId);
        }
        store.invalidate(appId);
        publish(
                "APP_UPDATE",
                appId,
                tenantId,
                "status=" + (status == null ? String.valueOf(current.get("status")) : status)
                        + ", maxQps=" + maxQps
                        + (rotated ? ", secret=rotated" : ""),
                operator);
        return findView(appId);
    }

    /** 软删：保留行以便审计与历史调用日志仍能解析 appId。 */
    public void delete(String rawAppId, String operator) {
        String appId = normalizeAppId(rawAppId);
        Long tenantId = currentTenant(appId);
        int changed = jdbc.update(SQL_DELETE, appId);
        if (changed == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId);
        }
        store.invalidate(appId);
        publish("APP_DELETE", appId, tenantId, "deleted=1", operator);
        log.info("平台端删除接入应用：appId={}, operator={}", appId, operator);
    }

    /** 手动失效缓存：多实例下其余实例仍需等 TTL。 */
    public void invalidate(String rawAppId) {
        store.invalidate(normalizeAppId(rawAppId));
    }

    private AppView findView(String appId) {
        return list().stream()
                .filter(view -> view.appId().equals(appId))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId));
    }

    /** 取数据库里的应用行；不在库里时区分「由配置管理」与「不存在」，给出不同的错误文案。 */
    private Map<String, Object> requireDbApp(String appId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT tenant_id, name, status, max_qps, expires_at FROM tenant_app WHERE app_id = ? AND deleted = 0",
                appId);
        if (rows.isEmpty()) {
            if (properties.find(appId).isPresent()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "appId " + appId + " 由配置文件管理，平台端不能修改");
            }
            throw new BizException(ErrorCode.NOT_FOUND, "接入应用不存在：" + appId);
        }
        return rows.get(0);
    }

    private void requireActiveTenant(Long tenantId) {
        if (tenantId == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "tenantId 不能为空");
        }
        if (tenantGuard != null) {
            tenantGuard.requireActive(tenantId);
        }
    }

    private void requireCipherConfigured() {
        if (cipher == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "未配置 FAQ_APP_SECRET_KEY（64 位十六进制），无法加密存储应用密钥");
        }
    }

    private String requireSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "appSecret 不能为空");
        }
        if (secret.length() < MIN_SECRET_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "appSecret 长度不能少于 " + MIN_SECRET_LENGTH + " 位");
        }
        return secret;
    }

    private String normalizeAppId(String rawAppId) {
        String appId = rawAppId == null ? null : rawAppId.trim();
        if (appId == null || !APP_ID_PATTERN.matcher(appId).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "appId 只能是小写字母、数字、下划线与中划线，长度 2-64，且以字母或数字开头");
        }
        return appId;
    }

    private Long currentTenant(String appId) {
        List<Map<String, Object>> rows =
                jdbc.queryForList("SELECT tenant_id FROM tenant_app WHERE app_id = ? AND deleted = 0", appId);
        return rows.isEmpty() ? null : toLong(rows.get(0).get("tenant_id"));
    }

    private void publish(String action, String appId, Long tenantId, String detail, String operator) {
        eventPublisher.publishEvent(new FaqAuditEvent(tenantId, action, "app:" + appId, detail, operator));
    }

    /** 列表展示用：密文行只回一个标记，明文行回掩码；任何情况下都不解密。 */
    private String maskedSecret(Map<String, Object> row) {
        Object cipherValue = row.get("app_secret_cipher");
        if (cipherValue != null && SecretCipher.isCipher(cipherValue.toString())) {
            return "v1:cipher";
        }
        Object plain = row.get("app_secret");
        return mask(plain == null ? null : plain.toString());
    }

    private static String mask(String secret) {
        if (secret == null || secret.isBlank()) {
            return "未配置";
        }
        if (secret.length() <= 8) {
            return "****";
        }
        return secret.substring(0, 4) + "****" + secret.substring(secret.length() - 4);
    }

    private static Long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static int toInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static Timestamp toTimestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    /**
     * 时间列转 Instant。MySQL Connector/J 对 {@code DATETIME} 默认返回 {@link LocalDateTime}
     * 而不是 {@link Timestamp}，只认 Timestamp 会让过期时间、轮换时间永远显示为空。
     */
    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime.atZone(ZoneId.systemDefault()).toInstant();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }
        return null;
    }

    private static String nullToDash(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    /**
     * @param appId     应用标识：小写字母/数字/下划线/中划线，2-64 位
     * @param tenantId  绑定租户
     * @param name      应用名称，可空
     * @param secret    签名密钥明文，≥16 位
     * @param enabled   是否立即启用
     * @param maxQps    应用级 QPS 上限，null 或 0 表示不覆盖租户配额
     * @param expiresAt 凭据过期时间，null 表示永不过期
     * @param ipPolicyMode 初始 IP 策略：null 按 ENFORCE 处理
     * @param ipRules      初始白名单，创建时必填且至少一条启用且未过期
     */
    public record CreateCommand(
            String appId,
            Long tenantId,
            String name,
            String secret,
            boolean enabled,
            Integer maxQps,
            Instant expiresAt,
            String ipPolicyMode,
            List<IpRuleCommand> ipRules) {

        public CreateCommand(String appId, Long tenantId, String name, String secret, boolean enabled) {
            this(appId, tenantId, name, secret, enabled, null, null, null, null);
        }

        public CreateCommand(
                String appId,
                Long tenantId,
                String name,
                String secret,
                boolean enabled,
                Integer maxQps,
                Instant expiresAt) {
            this(appId, tenantId, name, secret, enabled, maxQps, expiresAt, null, null);
        }

        public CreateCommand(
                String appId,
                Long tenantId,
                String name,
                String secret,
                boolean enabled,
                Integer maxQps,
                Instant expiresAt,
                List<IpRuleCommand> ipRules) {
            this(appId, tenantId, name, secret, enabled, maxQps, expiresAt, null, ipRules);
        }
    }

    /**
     * @param tenantId       新租户，null 表示不改
     * @param name           新名称，null 表示不改
     * @param enabled        启停，null 表示不改
     * @param secret         新密钥，null/空表示不轮换
     * @param maxQps         应用级 QPS 上限，null 不改；0 表示取消覆盖
     * @param expiresAt      新的过期时间，null 不改
     * @param clearExpiresAt true 表示清成「永不过期」，优先于 expiresAt
     */
    public record UpdateCommand(
            Long tenantId,
            String name,
            Boolean enabled,
            String secret,
            Integer maxQps,
            Instant expiresAt,
            Boolean clearExpiresAt) {

        public UpdateCommand(Long tenantId, String name, Boolean enabled, String secret) {
            this(tenantId, name, enabled, secret, null, null, null);
        }
    }

    /**
     * @param appId           应用标识
     * @param tenantId        绑定租户
     * @param name            应用名称
     * @param status          ENABLED / DISABLED
     * @param secretMasked    掩码后的密钥，密文行固定显示 v1:cipher
     * @param source          凭据来源：DB / CONFIG
     * @param secretRotatedAt 最近一次密钥轮换时间
     * @param maxQps          应用级 QPS 上限，0 表示跟随租户配额
     * @param expiresAt       凭据过期时间，null 表示永不过期
     * @param ipPolicyMode    IP 策略：OFF / OBSERVE / ENFORCE
     */
    public record AppView(
            String appId,
            Long tenantId,
            String name,
            String status,
            String secretMasked,
            String source,
            Instant secretRotatedAt,
            int maxQps,
            Instant expiresAt,
            String ipPolicyMode) {

        public AppView(
                String appId,
                Long tenantId,
                String name,
                String status,
                String secretMasked,
                String source,
                Instant secretRotatedAt) {
            this(appId, tenantId, name, status, secretMasked, source, secretRotatedAt, 0, null, "OFF");
        }
    }

    /**
     * 门户视角的凭据：不带 tenantId（会话已经固定了租户），补上创建时间、最近调用与备注。
     *
     * @param appId        应用标识
     * @param name         应用名称
     * @param status       ENABLED / DISABLED
     * @param secretMasked 掩码后的密钥
     * @param source       DB / CONFIG
     * @param maxQps       应用级 QPS 上限，0 表示跟随租户配额
     * @param expiresAt    凭据到期时间
     * @param createdAt    创建时间
     * @param lastUsedAt   最近一次签名调用时间
     * @param remark       备注
     * @param ipPolicyMode IP 策略：OFF / OBSERVE / ENFORCE
     */
    public record ConsoleAppView(
            String appId,
            String name,
            String status,
            String secretMasked,
            String source,
            int maxQps,
            Instant expiresAt,
            Instant createdAt,
            Instant lastUsedAt,
            String remark,
            String ipPolicyMode) {

        public ConsoleAppView(
                String appId,
                String name,
                String status,
                String secretMasked,
                String source,
                int maxQps,
                Instant expiresAt,
                Instant createdAt,
                Instant lastUsedAt,
                String remark) {
            this(appId, name, status, secretMasked, source, maxQps, expiresAt, createdAt, lastUsedAt, remark, "OFF");
        }
    }

    /**
     * @param app    刚签发/轮换后的凭据视图
     * @param secret 明文密钥，只在本次响应出现一次，之后无法再取
     */
    public record IssuedApp(ConsoleAppView app, String secret) {}

    /**
     * @param name           新名称，null 不改
     * @param enabled        启停，null 不改
     * @param maxQps         应用级 QPS，null 不改；0 取消覆盖
     * @param expiresAt      新过期时间，null 不改
     * @param clearExpiresAt true 表示清成永不过期
     */
    public record SelfUpdateCommand(
            String name, Boolean enabled, Integer maxQps, Instant expiresAt, Boolean clearExpiresAt) {}
}
