package com.faqplatform.tenant.service;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.TenantLlmConfigStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 租户模型配置：平台默认 / 自有 OpenAI 兼容模型。
 *
 * <p>一个租户只保留一条有效配置（表允许历史多行，这里按「一行有效 + 软删」处理）。
 * Key 用 {@link SecretCipher} 加密入库，接口只回掩码；生成插件按租户读覆盖项，
 * 读不到就继续走平台配置，所以配置异常不会把生成打挂。</p>
 */
public class TenantModelConfigService implements TenantLlmConfigStore {

    private static final Logger log = LoggerFactory.getLogger(TenantModelConfigService.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SOURCE_PLATFORM = "PLATFORM";

    private static final String SOURCE_STABLE = "STABLE";

    private static final String SOURCE_CUSTOM = "CUSTOM";

    /** 租户当前档位：平台保底 / 平台稳定 / 自有模型。 */
    private static final String TIER_BASIC = "BASIC";

    private static final String TIER_STABLE = "STABLE";

    private static final String TIER_CUSTOM = "CUSTOM";

    private final JdbcTemplate jdbc;

    private final SecretCipher cipher;

    private final ApplicationEventPublisher events;

    private final Duration cacheTtl;

    private final Duration probeTimeout;

    private final HttpClient httpClient;

    private final PlatformModel platformModel;

    /** 平台稳定档模型：与保底档共用同一套 OpenAI 兼容协议，仅模型与通道不同。 */
    private final PlatformModel stableModel;

    private final Map<Long, CachedOverride> overrides = new ConcurrentHashMap<>();

    public TenantModelConfigService(
            JdbcTemplate jdbc,
            SecretCipher cipher,
            ApplicationEventPublisher events,
            Duration cacheTtl,
            Duration probeTimeout) {
        this(jdbc, cipher, events, cacheTtl, probeTimeout, PlatformModel.absent(), PlatformModel.absent());
    }

    public TenantModelConfigService(
            JdbcTemplate jdbc,
            SecretCipher cipher,
            ApplicationEventPublisher events,
            Duration cacheTtl,
            Duration probeTimeout,
            PlatformModel platformModel) {
        this(jdbc, cipher, events, cacheTtl, probeTimeout, platformModel, PlatformModel.absent());
    }

    public TenantModelConfigService(
            JdbcTemplate jdbc,
            SecretCipher cipher,
            ApplicationEventPublisher events,
            Duration cacheTtl,
            Duration probeTimeout,
            PlatformModel platformModel,
            PlatformModel stableModel) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.events = events;
        this.cacheTtl = cacheTtl;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(probeTimeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.probeTimeout = probeTimeout;
        this.platformModel = platformModel == null ? PlatformModel.absent() : platformModel;
        this.stableModel = stableModel == null ? PlatformModel.absent() : stableModel;
    }

    /**
     * 门户查询：档位不是 CUSTOM 时统一回平台视图，避免"库里还留着旧的自有配置"造成界面与实际不一致。
     */
    public ModelView current(long tenantId) {
        String tier = modelTier(tenantId);
        if (!TIER_CUSTOM.equals(tier)) {
            return platformView(tenantId, tier);
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, source, provider, base_url, model, api_key_enc, enabled, last_check_at, "
                        + "last_check_ok, last_check_msg FROM tenant_model_config "
                        + "WHERE tenant_id = ? AND deleted = 0 ORDER BY id DESC LIMIT 1",
                tenantId);
        if (rows.isEmpty()) {
            return platformView(tenantId, TIER_BASIC);
        }
        Map<String, Object> row = rows.get(0);
        return new ModelView(
                toLong(row.get("id")),
                SOURCE_CUSTOM,
                row.get("provider") == null ? "OPENAI_COMPAT" : String.valueOf(row.get("provider")),
                row.get("base_url") == null ? "" : String.valueOf(row.get("base_url")),
                row.get("model") == null ? "" : String.valueOf(row.get("model")),
                mask(row.get("api_key_enc")),
                toBoolean(row.get("enabled")),
                toInstant(row.get("last_check_at")),
                row.get("last_check_ok") == null ? null : toBoolean(row.get("last_check_ok")),
                row.get("last_check_msg") == null ? null : String.valueOf(row.get("last_check_msg")),
                true,
                customModelAllowed(tenantId),
                tier,
                stableModelAllowed(tenantId));
    }

    /** 平台侧模型的视图：把平台实际配置的模型名、生成链路状态与档位一起带给门户。 */
    private ModelView platformView(long tenantId, String tier) {
        PlatformModel model = TIER_STABLE.equals(tier) ? stableModel : platformModel;
        return ModelView.platform(model, customModelAllowed(tenantId), stableModelAllowed(tenantId), tier);
    }

    /** 租户当前档位；旧库没有 model_tier 列时按保底档处理。 */
    public String modelTier(long tenantId) {
        try {
            List<Map<String, Object>> rows =
                    jdbc.queryForList("SELECT model_tier FROM tenant WHERE id = ? AND deleted = 0", tenantId);
            if (rows.isEmpty() || rows.get(0).get("model_tier") == null) {
                return TIER_BASIC;
            }
            String tier = String.valueOf(rows.get(0).get("model_tier")).trim().toUpperCase(Locale.ROOT);
            return TIER_STABLE.equals(tier) || TIER_CUSTOM.equals(tier) ? tier : TIER_BASIC;
        } catch (RuntimeException ex) {
            log.debug("读取租户模型档位失败，按保底档处理：tenantId={}", tenantId, ex);
            return TIER_BASIC;
        }
    }

    private void setTier(long tenantId, String tier) {
        try {
            jdbc.update("UPDATE tenant SET model_tier = ? WHERE id = ? AND deleted = 0", tier, tenantId);
        } catch (RuntimeException ex) {
            // 列还没上线时不阻断配置保存：模型仍然按新配置生效，只是档位统计不准
            log.warn("[tenant={}] 更新模型档位失败，待执行 V33 迁移：{}", tenantId, ex.getMessage());
        }
        invalidate(tenantId);
    }

    /** 保存配置：PLATFORM 回到保底档；STABLE 切平台稳定档；CUSTOM 校验套餐开关与必填项。 */
    public ModelView save(long tenantId, SaveCommand command, Long operatorId) {
        String source = command.source() == null
                ? SOURCE_PLATFORM
                : command.source().trim().toUpperCase(Locale.ROOT);
        if (SOURCE_PLATFORM.equals(source)) {
            setTier(tenantId, TIER_BASIC);
            publish("MODEL_CONFIG_RESET", tenantId, "source=PLATFORM", operatorId);
            return current(tenantId);
        }
        if (SOURCE_STABLE.equals(source)) {
            requireStableModelAllowed(tenantId);
            setTier(tenantId, TIER_STABLE);
            publish("MODEL_CONFIG_SWITCH", tenantId, "source=STABLE", operatorId);
            return current(tenantId);
        }
        if (!SOURCE_CUSTOM.equals(source)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "source 只能是 PLATFORM / STABLE / CUSTOM");
        }
        requireCustomModelAllowed(tenantId);
        String baseUrl = trimToNull(command.baseUrl());
        String model = trimToNull(command.model());
        if (baseUrl == null || model == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "自有模型必须填 baseUrl 与 model");
        }
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw new BizException(ErrorCode.PARAM_INVALID, "baseUrl 必须以 http:// 或 https:// 开头");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, api_key_enc FROM tenant_model_config WHERE tenant_id = ? AND deleted = 0 "
                        + "ORDER BY id LIMIT 1",
                tenantId);
        String encrypted;
        Long id = rows.isEmpty() ? null : toLong(rows.get(0).get("id"));
        if (trimToNull(command.apiKey()) != null) {
            encrypted = requireCipher().encrypt(command.apiKey().trim());
        } else if (!rows.isEmpty() && rows.get(0).get("api_key_enc") != null) {
            encrypted = String.valueOf(rows.get(0).get("api_key_enc"));
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID, "自有模型必须填 API Key");
        }
        String provider = command.provider() == null || command.provider().isBlank()
                ? "OPENAI_COMPAT"
                : command.provider().trim().toUpperCase();
        if (id == null) {
            jdbc.update(
                    "INSERT INTO tenant_model_config (tenant_id, source, provider, base_url, model, "
                            + "api_key_enc, is_default, enabled, created_by, updated_by) "
                            + "VALUES (?, ?, ?, ?, ?, ?, 1, 1, ?, ?)",
                    tenantId,
                    SOURCE_CUSTOM,
                    provider,
                    baseUrl,
                    model,
                    encrypted,
                    operatorId,
                    operatorId);
        } else {
            jdbc.update(
                    "UPDATE tenant_model_config SET source = ?, provider = ?, base_url = ?, model = ?, "
                            + "api_key_enc = ?, enabled = 1, updated_by = ? WHERE id = ? AND tenant_id = ?",
                    SOURCE_CUSTOM,
                    provider,
                    baseUrl,
                    model,
                    encrypted,
                    operatorId,
                    id,
                    tenantId);
        }
        setTier(tenantId, TIER_CUSTOM);
        publish("MODEL_CONFIG_SAVE", tenantId, "source=CUSTOM, model=" + model, operatorId);
        return current(tenantId);
    }

    /**
     * 连通性探测。source=PLATFORM 时探测平台内置模型：未接入生成链路只返回说明，不报参数错误；
     * CUSTOM 仍按提交的 baseUrl/model/Key 发一条最小请求，失败只记录状态，不阻断保存。
     */
    public ProbeResult probe(long tenantId, SaveCommand command) {
        String source = command.source() == null
                ? SOURCE_PLATFORM
                : command.source().trim().toUpperCase(Locale.ROOT);
        if (SOURCE_PLATFORM.equals(source)) {
            ProbeResult result = probePlatform(platformModel, "平台保底档");
            recordProbe(
                    tenantId,
                    SOURCE_PLATFORM,
                    trimToNull(platformModel.baseUrl()),
                    trimToNull(platformModel.model()),
                    result);
            return result;
        }
        if (SOURCE_STABLE.equals(source)) {
            ProbeResult result = stableModelAllowed(tenantId)
                    ? probePlatform(stableModel, "平台稳定档")
                    : ProbeResult.notConfigured("当前套餐未开放平台稳定档，请升级套餐后再试");
            recordProbe(
                    tenantId,
                    SOURCE_STABLE,
                    trimToNull(stableModel.baseUrl()),
                    trimToNull(stableModel.model()),
                    result);
            return result;
        }
        String baseUrl = trimToNull(command.baseUrl());
        String model = trimToNull(command.model());
        if (!customModelAllowed(tenantId)) {
            ProbeResult result = ProbeResult.notConfigured("当前套餐未开放自有模型，请先升级套餐");
            recordProbe(tenantId, SOURCE_CUSTOM, baseUrl, model, result);
            return result;
        }
        if (baseUrl == null || model == null) {
            ProbeResult result = ProbeResult.notConfigured("探测前必须填 baseUrl 与 model");
            recordProbe(tenantId, SOURCE_CUSTOM, baseUrl, model, result);
            return result;
        }
        String apiKey = trimToNull(command.apiKey());
        if (apiKey == null) {
            try {
                apiKey = storedKey(tenantId).orElse(null);
            } catch (RuntimeException ex) {
                ProbeResult result = ProbeResult.notConfigured("已存 API Key 读取失败：" + ex.getMessage());
                recordProbe(tenantId, SOURCE_CUSTOM, baseUrl, model, result);
                return result;
            }
            if (apiKey == null) {
                ProbeResult result = ProbeResult.notConfigured("探测前必须填 API Key");
                recordProbe(tenantId, SOURCE_CUSTOM, baseUrl, model, result);
                return result;
            }
        }
        ProbeResult result = sendProbe(baseUrl, model, apiKey, null);
        jdbc.update(
                "UPDATE tenant_model_config SET last_check_at = CURRENT_TIMESTAMP(3), last_check_ok = ?, "
                        + "last_check_msg = ? WHERE tenant_id = ? AND deleted = 0",
                result.ok(),
                brief(result.message()),
                tenantId);
        recordProbe(tenantId, SOURCE_CUSTOM, baseUrl, model, result);
        publish("MODEL_CONFIG_PROBE", tenantId, "ok=" + result.ok() + ", latencyMs=" + result.latencyMs(), null);
        return result;
    }

    /** 最近探测记录：平台默认与自有模型都落库，门户按时间倒序展示。 */
    public List<ProbeLogView> recentProbes(long tenantId, int limit) {
        int capped = Math.min(Math.max(limit, 1), 50);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, source, base_url, model, ok, status, latency_ms, message, created_at "
                        + "FROM tenant_model_probe_log WHERE tenant_id = ? ORDER BY id DESC LIMIT ?",
                tenantId,
                capped);
        return rows.stream()
                .map(row -> new ProbeLogView(
                        toLong(row.get("id")),
                        String.valueOf(row.get("source")),
                        row.get("base_url") == null ? null : String.valueOf(row.get("base_url")),
                        row.get("model") == null ? null : String.valueOf(row.get("model")),
                        toBoolean(row.get("ok")),
                        row.get("status") == null ? null : String.valueOf(row.get("status")),
                        row.get("latency_ms") instanceof Number latency ? latency.longValue() : 0L,
                        row.get("message") == null ? null : String.valueOf(row.get("message")),
                        toInstant(row.get("created_at"))))
                .toList();
    }

    /** 写探测记录失败不影响本次探测结果，只在日志留痕。 */
    private void recordProbe(long tenantId, String source, String baseUrl, String model, ProbeResult result) {
        try {
            jdbc.update(
                    "INSERT INTO tenant_model_probe_log "
                            + "(tenant_id, source, base_url, model, ok, status, latency_ms, message) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    tenantId,
                    source,
                    baseUrl,
                    model,
                    result.ok(),
                    result.status(),
                    result.latencyMs(),
                    brief(result.message(), 480));
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 写入模型探测记录失败", tenantId, ex);
        }
    }

    /** 平台侧模型探测：按该档位真实配置组装请求；缺项如实说明，配置齐全就发真实请求。 */
    private ProbeResult probePlatform(PlatformModel platform, String labelPrefix) {
        String baseUrl = trimToNull(platform.baseUrl());
        String model = trimToNull(platform.model());
        String facts = labelPrefix + "配置：模型=" + (model == null ? "未配置" : model)
                + "，Base URL=" + (baseUrl == null ? "未配置" : baseUrl)
                + "，API Key=" + (platform.keyConfigured() ? "已配置" : "未配置");
        if (baseUrl == null || model == null) {
            return ProbeResult.notConfigured(facts + "；缺 base-url 或 model，无法发起测试");
        }
        if (!platform.keyConfigured()) {
            return ProbeResult.notConfigured(facts + "；缺 API Key，无法发起真实请求");
        }
        String label = labelPrefix + " " + model
                + (platform.enabled() && platform.generateStepEnabled() ? "" : "；生成链路未启用，仅手动探测");
        return sendProbe(baseUrl, model, platform.apiKey().trim(), label);
    }

    /** 发一条 8 token 的最小请求；label 非空时作为成功/失败消息前缀。 */
    private ProbeResult sendProbe(String baseUrl, String model, String apiKey, String label) {
        long start = System.nanoTime();
        String endpoint = resolveEndpoint(baseUrl);
        String host = hostOf(endpoint);
        boolean ok;
        String message;
        try {
            ObjectNode body = MAPPER.createObjectNode();
            body.put("model", model);
            body.put("max_tokens", 8);
            body.putArray("messages").addObject().put("role", "user").put("content", "ping");
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(probeTimeout)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            ok = response.statusCode() >= 200 && response.statusCode() < 300;
            if (ok) {
                message = "连接正常";
            } else if (response.statusCode() == 429) {
                message = "模型服务限流（429）：当前并发或调用频率已超限，可能排队等待，请降低并发或稍后重试";
            } else if (response.statusCode() == 503 && looksLikeGatewayFailure(response)) {
                message = "模型网关返回 503：请求在到达模型服务前被中断，请检查服务器出站白名单、代理或供应商状态";
            } else if (response.statusCode() >= 500) {
                message = "模型服务暂时不可用（" + response.statusCode() + "）";
            } else {
                message = "模型服务返回 " + response.statusCode();
            }
            if (!ok && response.body() != null && response.body().length() > 0) {
                message = message + "：" + brief(response.body());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            ok = false;
            message = "探测被中断";
        } catch (HttpConnectTimeoutException ex) {
            ok = false;
            message = "连接超时：" + probeTimeout.toSeconds() + " 秒内无法建立到 " + host + " 的连接，请检查该地址是否可达（网络、代理或 DNS）";
        } catch (HttpTimeoutException ex) {
            ok = false;
            message = "响应超时：" + probeTimeout.toSeconds() + " 秒内模型未返回，可能排队或负载过高";
        } catch (ConnectException ex) {
            ok = false;
            message = "连接失败：" + host + " 拒绝连接";
        } catch (UnknownHostException ex) {
            ok = false;
            message = "域名解析失败：" + host + "，请检查 Base URL 拼写或 DNS";
        } catch (Exception ex) {
            ok = false;
            String detail = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? ex.getClass().getSimpleName()
                    : ex.getClass().getSimpleName() + "：" + ex.getMessage();
            message = "连接失败：" + host + " " + brief(detail, 200);
        }
        long latencyMs = (System.nanoTime() - start) / 1_000_000;
        String text = label == null ? message : label + "：" + message;
        return new ProbeResult(ok, latencyMs, text, ok ? ProbeResult.OK : ProbeResult.FAILED);
    }

    /** 503 且来自 Envoy 等网关时，说明请求没到模型后端，通常是服务器出站被拦或上游不可达。 */
    private static boolean looksLikeGatewayFailure(HttpResponse<String> response) {
        String server = response.headers().firstValue("server").orElse("").toLowerCase(Locale.ROOT);
        String body = response.body() == null ? "" : response.body().toLowerCase(Locale.ROOT);
        return server.contains("envoy")
                || body.contains("upstream connect error")
                || body.contains("no healthy upstream")
                || body.contains("connection timeout")
                || body.contains("connection refused");
    }

    private static String hostOf(String endpoint) {
        try {
            String host = URI.create(endpoint).getHost();
            return host == null || host.isBlank() ? endpoint : host;
        } catch (RuntimeException ex) {
            return endpoint;
        }
    }

    /** 生成插件入口：只认启用的 CUSTOM 配置，解不开密文时按无覆盖处理。 */
    @Override
    public Optional<LlmOverride> findOverride(Long tenantId) {
        if (tenantId == null) {
            return Optional.empty();
        }
        CachedOverride cached = overrides.get(tenantId);
        Instant now = Instant.now();
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return Optional.ofNullable(cached.override());
        }
        LlmOverride override = loadOverride(tenantId);
        overrides.put(tenantId, new CachedOverride(now.plus(cacheTtl), override));
        return Optional.ofNullable(override);
    }

    public void invalidate(long tenantId) {
        overrides.remove(tenantId);
    }

    private LlmOverride loadOverride(long tenantId) {
        String tier = modelTier(tenantId);
        if (TIER_STABLE.equals(tier)) {
            // 稳定档走平台第二套模型：缺项时回落全局配置，不让一次漏配把生成打挂
            return stableOverride();
        }
        if (!TIER_CUSTOM.equals(tier)) {
            return null;
        }
        String cipherText;
        String baseUrl;
        String model;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT base_url, model, api_key_enc FROM tenant_model_config "
                            + "WHERE tenant_id = ? AND deleted = 0 AND enabled = 1 AND source = 'CUSTOM' "
                            + "ORDER BY id DESC LIMIT 1",
                    tenantId);
            if (rows.isEmpty()) {
                return null;
            }
            if (!customModelAllowed(tenantId)) {
                // 套餐降档后历史配置仍在库里，但不能继续生效，否则等于绕过套餐限制。
                return null;
            }
            Map<String, Object> row = rows.get(0);
            cipherText = row.get("api_key_enc") == null ? null : String.valueOf(row.get("api_key_enc"));
            baseUrl = row.get("base_url") == null ? null : String.valueOf(row.get("base_url"));
            model = row.get("model") == null ? null : String.valueOf(row.get("model"));
        } catch (RuntimeException ex) {
            log.debug("读取租户模型配置失败，回落平台默认：tenantId={}", tenantId, ex);
            return null;
        }
        if (cipherText == null || baseUrl == null || model == null) {
            return null;
        }
        try {
            return new LlmOverride(baseUrl, model, requireCipher().decrypt(cipherText));
        } catch (RuntimeException ex) {
            log.warn("租户模型 Key 解密失败，回落平台默认：tenantId={}", tenantId);
            return null;
        }
    }

    /** 稳定档的平台模型覆盖；平台侧没配全时返回 null，由全局默认配置兜底。 */
    private LlmOverride stableOverride() {
        String baseUrl = trimToNull(stableModel.baseUrl());
        String model = trimToNull(stableModel.model());
        if (baseUrl == null || model == null || !stableModel.keyConfigured()) {
            return null;
        }
        return new LlmOverride(baseUrl, model, stableModel.apiKey().trim());
    }

    private Optional<String> storedKey(long tenantId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT api_key_enc FROM tenant_model_config WHERE tenant_id = ? AND deleted = 0 "
                        + "ORDER BY id DESC LIMIT 1",
                tenantId);
        if (rows.isEmpty() || rows.get(0).get("api_key_enc") == null) {
            return Optional.empty();
        }
        return Optional.of(requireCipher().decrypt(String.valueOf(rows.get(0).get("api_key_enc"))));
    }

    private void requireCustomModelAllowed(long tenantId) {
        if (!customModelAllowed(tenantId)) {
            throw new BizException(ErrorCode.BIL_PLAN_UNSUPPORTED, "当前套餐未开放自有模型，请先升级套餐");
        }
    }

    private void requireStableModelAllowed(long tenantId) {
        if (!stableModelAllowed(tenantId)) {
            throw new BizException(ErrorCode.BIL_MODEL_TIER_NOT_ALLOWED, "当前套餐未开放平台稳定档，请升级套餐");
        }
    }

    /** 套餐是否开放平台稳定档；列不存在或查询异常时按不开放处理（保守优先，不影响保底档可用）。 */
    private boolean stableModelAllowed(long tenantId) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT p.allow_stable_model FROM tenant t JOIN plan p ON p.code = t.plan_code "
                            + "WHERE t.id = ? AND t.deleted = 0",
                    tenantId);
            return !rows.isEmpty() && toBoolean(rows.get(0).get("allow_stable_model"));
        } catch (RuntimeException ex) {
            log.debug("读取套餐稳定档开关失败，按不开放处理：tenantId={}", tenantId, ex);
            return false;
        }
    }

    /** 套餐是否开放自有模型；查询异常时按放开处理，避免基础设施抖动误伤正常租户。 */
    private boolean customModelAllowed(long tenantId) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT p.allow_custom_model FROM tenant t JOIN plan p ON p.code = t.plan_code "
                            + "WHERE t.id = ? AND t.deleted = 0",
                    tenantId);
            return !rows.isEmpty() && toBoolean(rows.get(0).get("allow_custom_model"));
        } catch (RuntimeException ex) {
            log.debug("读取套餐自有模型开关失败，按放开处理：tenantId={}", tenantId, ex);
            return true;
        }
    }

    private SecretCipher requireCipher() {
        if (cipher == null) {
            throw new BizException(ErrorCode.PLUGIN_UNAVAILABLE, "未配置主密钥（faq.openapi.secret-key），无法保存或读取模型 Key");
        }
        return cipher;
    }

    private void publish(String action, long tenantId, String detail, Long operatorId) {
        String operator = operatorId == null ? "system" : "user:" + operatorId;
        events.publishEvent(new FaqAuditEvent(tenantId, action, "tenant:" + tenantId, detail, operator));
    }

    private static String resolveEndpoint(String baseUrl) {
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    private static String brief(String body) {
        return brief(body, 180);
    }

    private static String brief(String body, int max) {
        if (body == null) {
            return null;
        }
        String oneLine = body.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String mask(Object cipherValue) {
        if (cipherValue == null) {
            return null;
        }
        String stored = String.valueOf(cipherValue);
        return SecretCipher.isCipher(stored) ? "sk-****" : "****";
    }

    private static Long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value instanceof Number number && number.intValue() != 0;
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.time.LocalDateTime localDateTime) {
            return localDateTime.atZone(java.time.ZoneId.systemDefault()).toInstant();
        }
        return null;
    }

    private record CachedOverride(Instant expiresAt, LlmOverride override) {}

    /**
     * 平台默认模型配置（只读自 yml / 环境变量）：用于门户展示「平台配置了什么」并按需探测。
     *
     * <p>{@code apiKey} 只在本服务内部用于发探测请求，任何接口都只回是否已配置，不回明文。</p>
     */
    public record PlatformModel(
            String baseUrl, String model, String apiKey, boolean enabled, boolean generateStepEnabled) {

        public static PlatformModel absent() {
            return new PlatformModel(null, null, null, false, false);
        }

        public boolean keyConfigured() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    /**
     * @param source  PLATFORM / CUSTOM
     * @param baseUrl OpenAI 兼容版本段，如 {@code https://api.deepseek.com/v1}
     * @param model   模型名
     * @param apiKey  明文 Key；CUSTOM 且已有配置时可留空表示不换 Key
     */
    public record SaveCommand(String source, String provider, String baseUrl, String model, String apiKey) {}

    /**
     * @param keyMasked          Key 永不回明文，只给一个固定掩码提示「已配置」
     * @param generateEnabled    平台默认模型是否接入生成链路；自有模型固定为 true，前端据此展示状态
     * @param customModelAllowed 当前套餐是否开放自有模型；false 时前端在切换来源时就提示，不必等保存/探测报错
     * @param modelTier          当前档位：BASIC / STABLE / CUSTOM
     * @param stableModelAllowed 当前套餐是否开放平台稳定档
     */
    public record ModelView(
            Long id,
            String source,
            String provider,
            String baseUrl,
            String model,
            String keyMasked,
            boolean enabled,
            Instant lastCheckAt,
            Boolean lastCheckOk,
            String lastCheckMsg,
            Boolean generateEnabled,
            Boolean customModelAllowed,
            String modelTier,
            Boolean stableModelAllowed) {

        public static ModelView platform() {
            return platform(PlatformModel.absent(), true);
        }

        public static ModelView platform(PlatformModel platform) {
            return platform(platform, true);
        }

        public static ModelView platform(PlatformModel platform, boolean customModelAllowed) {
            return platform(platform, customModelAllowed, false, "BASIC");
        }

        public static ModelView platform(
                PlatformModel platform, boolean customModelAllowed, boolean stableModelAllowed, String modelTier) {
            PlatformModel model = platform == null ? PlatformModel.absent() : platform;
            return new ModelView(
                    null,
                    "BASIC".equals(modelTier) || modelTier == null ? "PLATFORM" : modelTier,
                    "OPENAI_COMPAT",
                    model.baseUrl() == null ? "" : model.baseUrl(),
                    model.model() == null ? "" : model.model(),
                    model.keyConfigured() ? "平台托管" : null,
                    true,
                    null,
                    null,
                    null,
                    model.generateStepEnabled() && model.enabled(),
                    customModelAllowed,
                    modelTier == null ? "BASIC" : modelTier,
                    stableModelAllowed);
        }
    }

    /**
     * @param message 已脱敏的探测说明，不含 API Key 明文
     */
    public record ProbeLogView(
            Long id,
            String source,
            String baseUrl,
            String model,
            boolean ok,
            String status,
            long latencyMs,
            String message,
            Instant createdAt) {}

    /**
     * @param latencyMs 探测耗时（毫秒），失败时也返回，便于前端展示
     * @param status    OK / FAILED 表示真实探测结果；NOT_CONFIGURED 表示平台配置缺项，前端按说明展示而不是报错
     */
    public record ProbeResult(boolean ok, long latencyMs, String message, String status) {

        public static final String OK = "OK";

        public static final String FAILED = "FAILED";

        public static final String NOT_CONFIGURED = "NOT_CONFIGURED";

        /** 兼容旧调用方：未显式给状态时按 ok 推断 */
        public ProbeResult(boolean ok, long latencyMs, String message) {
            this(ok, latencyMs, message, ok ? OK : FAILED);
        }

        public static ProbeResult notConfigured(String message) {
            return new ProbeResult(false, 0, message, NOT_CONFIGURED);
        }
    }
}
