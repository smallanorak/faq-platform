package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.FallbackPhraseResolver;
import com.faqplatform.core.text.Csv;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

/**
 * 租户场景话术：开场白、兜底、转人工提示、结束语。
 * <p>与 FAQ 的差别是这里的话术不参与召回，只按场景整段取用。
 * 同一租户同一场景最多一条启用记录，避免"到底用哪条"说不清。</p>
 * <p>兜底话术会被 Pipeline 每次问答读取，因此按租户做短缓存；
 * 任何一个写操作都会清掉该租户的缓存，多实例下最多差一个 TTL。</p>
 */
public class TenantPhraseService implements FallbackPhraseResolver {

    public static final String SCENE_GREETING = "GREETING";
    public static final String SCENE_FALLBACK = "FALLBACK";
    public static final String SCENE_TRANSFER_HUMAN = "TRANSFER_HUMAN";
    public static final String SCENE_CLOSING = "CLOSING";
    public static final String SCENE_SERVICE_HOURS = "SERVICE_HOURS";
    public static final String SCENE_ORDER_STATUS = "ORDER_STATUS";
    public static final String SCENE_SHIPPING = "SHIPPING";
    public static final String SCENE_REFUND = "REFUND";
    public static final String SCENE_INVOICE = "INVOICE";
    public static final String SCENE_ACCOUNT = "ACCOUNT";
    public static final String SCENE_PRICE = "PRICE";
    public static final String SCENE_COMPLAINT = "COMPLAINT";
    public static final String SCENE_BUSY = "BUSY";

    /**
     * 支持的话术场景。前四个由引擎消费（开场白、兜底、转人工、结束语），
     * 其余是客服坐席的快捷话术，按场景整段取用，不参与召回。
     */
    public static final Set<String> SCENES = Set.of(
            SCENE_GREETING,
            SCENE_FALLBACK,
            SCENE_TRANSFER_HUMAN,
            SCENE_CLOSING,
            SCENE_SERVICE_HOURS,
            SCENE_ORDER_STATUS,
            SCENE_SHIPPING,
            SCENE_REFUND,
            SCENE_INVOICE,
            SCENE_ACCOUNT,
            SCENE_PRICE,
            SCENE_COMPLAINT,
            SCENE_BUSY);

    private static final int MAX_TITLE = 100;
    private static final int MAX_CONTENT = 2000;
    private static final int MAX_REMARK = 255;
    /** 批量导入单次最大行数：话术是人工维护的文案，2000 条已经远超正常运营量。 */
    private static final int MAX_IMPORT_ROWS = 2000;
    private static final String IMPORT_HEADER = "scene,title,content,sortNo,enabled,remark";
    /** 兜底话术缓存时长；改话术后最迟一个 TTL 生效（单实例写操作会立即清缓存）。 */
    private static final long DEFAULT_CACHE_TTL_MS = 30_000L;

    private static final String SQL_LIST = "SELECT id, scene, title, content, sort_no, enabled, remark, "
            + "created_at, updated_at FROM tenant_phrase "
            + "WHERE tenant_id = ? AND deleted = 0 ORDER BY scene, sort_no, id";

    private static final String SQL_FIND = "SELECT id, scene, title, content, sort_no, enabled, remark, "
            + "created_at, updated_at FROM tenant_phrase "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_INSERT = "INSERT INTO tenant_phrase "
            + "(tenant_id, scene, title, content, sort_no, enabled, remark) VALUES (?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_UPDATE = "UPDATE tenant_phrase SET scene = ?, title = ?, content = ?, "
            + "sort_no = ?, enabled = ?, remark = ? WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_ENABLE =
            "UPDATE tenant_phrase SET enabled = ? " + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_SOFT_DELETE =
            "UPDATE tenant_phrase SET deleted = 1 " + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    /** 同场景其它启用中的记录（启用前置校验用）。 */
    private static final String SQL_COUNT_ENABLED = "SELECT COUNT(1) FROM tenant_phrase "
            + "WHERE tenant_id = ? AND scene = ? AND enabled = 1 AND deleted = 0 AND id <> ?";

    /** 该场景是否已有记录（不论启停），套用模板时判断是否跳过。 */
    private static final String SQL_COUNT_SCENE =
            "SELECT COUNT(1) FROM tenant_phrase " + "WHERE tenant_id = ? AND scene = ? AND deleted = 0";

    private static final String SQL_FALLBACK = "SELECT content FROM tenant_phrase "
            + "WHERE tenant_id = ? AND scene = 'FALLBACK' AND enabled = 1 AND deleted = 0 "
            + "ORDER BY sort_no, id LIMIT 1";

    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final long cacheTtlMs;
    private final Map<Long, CacheEntry> fallbackCache = new ConcurrentHashMap<>();

    /**
     * 通用话术模板：租户未配置话术时使用的默认文案，可直接修改。
     * <p>模板不绑定具体行业与话术风格，联系方式由租户自行补充。</p>
     */
    private static final List<PhraseTemplate> DEFAULT_TEMPLATES = List.of(
            new PhraseTemplate(
                    SCENE_GREETING,
                    "通用开场白",
                    "你好，我是智能客服。请直接描述遇到的问题，带上单号或页面名称会更快定位。",
                    10),
            new PhraseTemplate(
                    SCENE_FALLBACK,
                    "通用兜底",
                    "抱歉，这个问题我暂时没有找到答案。可以换个说法再问一次，或回复「人工」转接人工客服。",
                    20),
            new PhraseTemplate(
                    SCENE_TRANSFER_HUMAN,
                    "通用转人工提示",
                    "正在为你转接人工客服，请稍候。非服务时间可以先留言并留下联系方式，我们会在下一个工作时段回复。",
                    30),
            new PhraseTemplate(
                    SCENE_CLOSING,
                    "通用结束语",
                    "感谢你的咨询。如果问题还没解决，随时可以再问我。",
                    40),
            new PhraseTemplate(
                    SCENE_SERVICE_HOURS,
                    "服务时间说明",
                    "人工客服在线时间为工作日 9:00–18:00（法定节假日除外）。其余时间可以先提问，我看到后会尽快回复。",
                    50),
            new PhraseTemplate(
                    SCENE_ORDER_STATUS,
                    "订单进度查询",
                    "请提供订单号，或者下单时使用的手机号后四位，我帮你查询当前进度。订单一般在支付成功后 24 小时内发出。",
                    60),
            new PhraseTemplate(
                    SCENE_SHIPPING,
                    "发货与物流",
                    "默认 48 小时内发货，偏远地区顺延。发货后可以在「我的订单」里看到物流单号；超过 3 天没有物流更新，请联系客服核查。",
                    70),
            new PhraseTemplate(
                    SCENE_REFUND,
                    "退款与退货",
                    "支持签收后 7 天内无理由退货，商品需保持完好、配件齐全。退款在退货验收通过后 1–3 个工作日退回原支付渠道，到账时间以银行为准。",
                    80),
            new PhraseTemplate(
                    SCENE_INVOICE,
                    "发票开具",
                    "支持开具电子普通发票。下单后在「发票管理」填写抬头、税号和接收邮箱即可，一般 1 个工作日内开出。需要专用发票请提交资质，由财务审核后开具。",
                    90),
            new PhraseTemplate(
                    SCENE_ACCOUNT,
                    "账号与登录",
                    "忘记密码可以在登录页点「忘记密码」，用绑定手机号重置。连续输错 5 次会锁定 15 分钟；账号被停用请联系管理员处理。",
                    100),
            new PhraseTemplate(
                    SCENE_PRICE,
                    "价格与优惠",
                    "价格以页面实时显示为准，活动价与优惠券是否叠加请看活动说明，下单前请确认优惠已生效。批量采购可以提交询价，我们会单独报价。",
                    110),
            new PhraseTemplate(
                    SCENE_COMPLAINT,
                    "投诉安抚",
                    "给你带来不便非常抱歉。请把订单号和具体情况发给我，我会记录下来转交专员跟进，24 小时内给你答复。",
                    120),
            new PhraseTemplate(
                    SCENE_BUSY,
                    "排队与繁忙提示",
                    "当前咨询人数较多，预计等待 1–3 分钟。你可以先把问题发出来，我会按顺序回复，不用重复提交。",
                    130));

    public static List<PhraseTemplate> defaultTemplates() {
        return DEFAULT_TEMPLATES;
    }

    /** CSV 导入模板：列说明以 # 开头，原样上传得 0 条。 */
    public static String importTemplate() {
        StringBuilder builder = new StringBuilder(Csv.BOM).append("scene,title,content,sortNo,enabled,remark\n");
        builder.append(Csv.comment("scene 取 " + String.join("/", SCENES.stream().sorted().toList())))
                .append('\n');
        builder.append(Csv.comment("title 与 content 必填；同一 scene 下 title 重复时按内容更新"))
                .append('\n');
        builder.append(Csv.comment("enabled 填 true/false，留空按 true；同一场景只能有一条启用，与已有启用记录冲突时本条按停用导入"))
                .append('\n');
        builder.append(Csv.comment("sortNo 为整数，留空按 0；remark 可留空；单次上限 " + MAX_IMPORT_ROWS + " 行"))
                .append('\n');
        builder.append(Csv.comment("示例（去掉行首 # 即可使用）：")).append('\n');
        builder.append(Csv.comment(Csv.line(
                        SCENE_GREETING,
                        "开场白",
                        "你好，我是智能客服。请直接描述遇到的问题，带上单号会更快定位。",
                        "10",
                        "true",
                        "")))
                .append('\n');
        return builder.toString();
    }

    public TenantPhraseService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        this(jdbcTemplate, eventPublisher, DEFAULT_CACHE_TTL_MS);
    }

    /** 包级构造器：单测里传 0 关闭缓存，让断言直接反映数据库。 */
    TenantPhraseService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher, long cacheTtlMs) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
        this.cacheTtlMs = cacheTtlMs;
    }

    public List<PhraseView> list(long tenantId) {
        return jdbcTemplate.query(SQL_LIST, ROW_MAPPER, tenantId);
    }

    public PhraseView require(long tenantId, long id) {
        List<PhraseView> rows = jdbcTemplate.query(SQL_FIND, ROW_MAPPER, tenantId, id);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "话术不存在：" + id);
        }
        return rows.get(0);
    }

    public long create(long tenantId, PhraseCommand command, String operator) {
        PhraseCommand cmd = normalize(command);
        if (cmd.enabled()) {
            ensureNoOtherEnabled(tenantId, cmd.scene(), null);
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(
                connection -> {
                    // 明确只取 id：H2 会把带 DEFAULT 的 created_at/updated_at 也当生成列返回，getKey() 会报多键
                    PreparedStatement ps = connection.prepareStatement(SQL_INSERT, new String[] {"id"});
                    ps.setLong(1, tenantId);
                    ps.setString(2, cmd.scene());
                    ps.setString(3, cmd.title());
                    ps.setString(4, cmd.content());
                    ps.setInt(5, cmd.sortNo());
                    ps.setBoolean(6, cmd.enabled());
                    ps.setString(7, cmd.remark());
                    return ps;
                },
                keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "创建话术失败：未获取到主键");
        }
        long id = key.longValue();
        invalidate(tenantId);
        audit(tenantId, AuditAction.PHRASE_CREATE, id, "scene=" + cmd.scene() + ",enabled=" + cmd.enabled(), operator);
        return id;
    }

    public void update(long tenantId, long id, PhraseCommand command, String operator) {
        require(tenantId, id);
        PhraseCommand cmd = normalize(command);
        if (cmd.enabled()) {
            ensureNoOtherEnabled(tenantId, cmd.scene(), id);
        }
        int updated = jdbcTemplate.update(
                SQL_UPDATE,
                cmd.scene(),
                cmd.title(),
                cmd.content(),
                cmd.sortNo(),
                cmd.enabled(),
                cmd.remark(),
                tenantId,
                id);
        if (updated == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "话术不存在：" + id);
        }
        invalidate(tenantId);
        audit(tenantId, AuditAction.PHRASE_UPDATE, id, "scene=" + cmd.scene() + ",enabled=" + cmd.enabled(), operator);
    }

    public void setEnabled(long tenantId, long id, boolean enabled, String operator) {
        PhraseView current = require(tenantId, id);
        if (enabled) {
            ensureNoOtherEnabled(tenantId, current.scene(), id);
        }
        jdbcTemplate.update(SQL_ENABLE, enabled, tenantId, id);
        invalidate(tenantId);
        audit(tenantId, AuditAction.PHRASE_UPDATE, id, "enabled=" + enabled, operator);
    }

    public void delete(long tenantId, long id, String operator) {
        require(tenantId, id);
        jdbcTemplate.update(SQL_SOFT_DELETE, tenantId, id);
        invalidate(tenantId);
        audit(tenantId, AuditAction.PHRASE_DELETE, id, "softDelete=true", operator);
    }

    /** Pipeline 在 FALLBACK 分支调用；返回 null 表示没有租户自定义文案。 */
    @Override
    public String resolveFallback(long tenantId) {
        if (cacheTtlMs > 0) {
            CacheEntry cached = fallbackCache.get(tenantId);
            if (cached != null && cached.expireAt() > System.currentTimeMillis()) {
                return cached.text();
            }
        }
        List<String> rows = jdbcTemplate.query(SQL_FALLBACK, (rs, rowNum) -> rs.getString(1), tenantId);
        String text = rows.isEmpty() ? null : rows.get(0);
        if (cacheTtlMs > 0) {
            // 没配置时也缓存 null，避免每个未命中的问答都打一次库
            fallbackCache.put(tenantId, new CacheEntry(text, System.currentTimeMillis() + cacheTtlMs));
        }
        return text;
    }

    private void invalidate(long tenantId) {
        fallbackCache.remove(tenantId);
    }

    /**
     * 一键套用通用模板：只补「该场景一条未删记录都没有」的场景。
     * <p>已有记录（哪怕停用、哪怕内容被改过）一律跳过，绝不覆盖租户自己的文案，
     * 因此重复点是幂等的。创建出来的都是启用状态——场景本来就是空的，不会撞唯一启用。</p>
     */
    public ApplyResult applyTemplates(long tenantId, String operator) {
        List<PhraseTemplate> created = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (PhraseTemplate template : DEFAULT_TEMPLATES) {
            if (sceneUsed(tenantId, template.scene())) {
                skipped.add(template.scene());
                continue;
            }
            create(
                    tenantId,
                    new PhraseCommand(
                            template.scene(),
                            template.title(),
                            template.content(),
                            template.sortNo(),
                            Boolean.TRUE,
                            "由通用模板创建，可直接修改"),
                    operator);
            created.add(template);
        }
        audit(
                tenantId,
                AuditAction.PHRASE_TEMPLATE_APPLY,
                "phrase:templates",
                "created=" + created.size() + ",skipped=" + skipped,
                operator);
        return new ApplyResult(created.size(), skipped);
    }

    /**
     * CSV 批量导入：按「场景 + 标题」判重，已存在则更新内容/排序/备注/启停。
     *
     * <p>标题与内容必填，标题为空的行直接判为错误不导入——判重键靠它，缺了就没法判断是新增还是更新。
     * 同一场景只能有一条启用记录：CSV 要求启用的行若与已有启用记录冲突，本条按停用导入并记进 warnings，
     * 不整批失败；这是唯一会「降级」的字段，其它字段严格按文件写入。</p>
     *
     * <p>dryRun 只做校验与统计，不写库、不写审计。行号从 2 起（第 1 行是表头），
     * 内容与库中完全一致的行计入 skipped，不产生写操作。</p>
     */
    public PhraseImportReport importCsv(long tenantId, String csvText, boolean dryRun, String operator) {
        List<String> lines = new ArrayList<>();
        String cleaned = csvText == null ? "" : (csvText.startsWith(Csv.BOM) ? csvText.substring(1) : csvText);
        for (String line : cleaned.split("\\r?\\n")) {
            lines.add(line);
        }
        int headerIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (!Csv.ignorable(lines.get(i))) {
                headerIndex = i;
                break;
            }
        }
        if (headerIndex < 0) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "文件为空，首行应为表头：" + IMPORT_HEADER);
        }
        String header = lines.get(headerIndex).replace(Csv.BOM, "").trim().toLowerCase(Locale.ROOT);
        if (!header.startsWith("scene")) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "首行必须为表头：" + IMPORT_HEADER);
        }
        long dataRows = lines.subList(headerIndex + 1, lines.size()).stream()
                .filter(line -> !Csv.ignorable(line))
                .count();
        if (dataRows > MAX_IMPORT_ROWS) {
            throw new BizException(ErrorCode.IMPORT_FAILED, "单次导入不能超过 " + MAX_IMPORT_ROWS + " 行");
        }

        Map<String, PhraseView> existing = new HashMap<>();
        for (PhraseView view : list(tenantId)) {
            existing.put(importKey(view.scene(), view.title()), view);
        }
        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<String> warnings = new ArrayList<>();
        List<RowError> errors = new ArrayList<>();

        for (int i = headerIndex + 1; i < lines.size(); i++) {
            int lineNo = i + 1;
            String raw = lines.get(i);
            if (Csv.ignorable(raw)) {
                continue;
            }
            List<String> cells;
            try {
                cells = Csv.parse(raw);
            } catch (RuntimeException ex) {
                errors.add(new RowError(lineNo, null, null, "CSV 格式错误：" + ex.getMessage()));
                continue;
            }
            if (cells.size() < 3) {
                errors.add(new RowError(lineNo, null, null, "至少需要 scene,title,content 三列"));
                continue;
            }
            String scene = cells.get(0).trim().toUpperCase(Locale.ROOT);
            String title = cells.get(1).trim();
            String content = cells.get(2).trim();
            String sortText = cells.size() > 3 ? cells.get(3).trim() : "";
            String enabledText = cells.size() > 4 ? cells.get(4).trim() : "";
            String remark = cells.size() > 5 ? cells.get(5).trim() : "";
            if (!SCENES.contains(scene)) {
                errors.add(new RowError(lineNo, scene, title, "不支持的话术场景，可选 " + String.join("/", SCENES)));
                continue;
            }
            if (title.isEmpty()) {
                errors.add(new RowError(lineNo, scene, null, "title 不能为空"));
                continue;
            }
            if (content.isEmpty()) {
                errors.add(new RowError(lineNo, scene, title, "content 不能为空"));
                continue;
            }
            Integer sortNo = 0;
            if (!sortText.isEmpty()) {
                try {
                    sortNo = Integer.parseInt(sortText);
                } catch (NumberFormatException ex) {
                    errors.add(new RowError(lineNo, scene, title, "sortNo 必须为整数"));
                    continue;
                }
            }
            Boolean enabled;
            try {
                enabled = parseEnabled(enabledText);
            } catch (BizException ex) {
                errors.add(new RowError(lineNo, scene, title, ex.getMessage()));
                continue;
            }

            PhraseView current = existing.get(importKey(scene, title));
            long excludeId = current == null ? -1L : current.id();
            boolean wantEnabled = Boolean.TRUE.equals(enabled);
            if (wantEnabled && otherEnabled(tenantId, scene, excludeId)) {
                wantEnabled = false;
                warnings.add("第 " + lineNo + " 行（" + scene + " / " + title + "）：该场景已有启用话术，本条按停用导入");
            }
            boolean unchanged = current != null
                    && current.content().equals(content)
                    && current.sortNo() == sortNo
                    && current.enabled() == wantEnabled
                    && java.util.Objects.equals(current.remark(), remark.isEmpty() ? null : remark);
            if (unchanged) {
                skipped++;
                continue;
            }
            PhraseCommand command = new PhraseCommand(
                    scene, title, content, sortNo, wantEnabled, remark.isEmpty() ? null : remark);
            try {
                if (current != null) {
                    if (dryRun) {
                        updated++;
                    } else {
                        update(tenantId, current.id(), command, operator);
                        updated++;
                    }
                } else if (dryRun) {
                    created++;
                    // 同一文件里重复出现的「场景+标题」，第二次起按更新统计
                    existing.put(importKey(scene, title), new PhraseView(
                            -1L, scene, title, content, sortNo, wantEnabled, remark.isEmpty() ? null : remark, null, null));
                } else {
                    long id = create(tenantId, command, operator);
                    existing.put(importKey(scene, title), new PhraseView(
                            id, scene, title, content, sortNo, wantEnabled, remark.isEmpty() ? null : remark, null, null));
                    created++;
                }
            } catch (BizException ex) {
                errors.add(new RowError(lineNo, scene, title, ex.getMessage()));
            }
        }

        if (!dryRun) {
            audit(
                    tenantId,
                    AuditAction.PHRASE_IMPORT,
                    "phrase:import",
                    "created=" + created + ",updated=" + updated + ",skipped=" + skipped + ",errors=" + errors.size(),
                    operator);
        }
        return new PhraseImportReport(dataRows > Integer.MAX_VALUE ? 0 : (int) dataRows,
                created, updated, skipped, dryRun, warnings, errors);
    }

    private static String importKey(String scene, String title) {
        return scene + "\u0001" + (title == null ? "" : title);
    }

    private boolean otherEnabled(long tenantId, String scene, long excludeId) {
        Long count = jdbcTemplate.queryForObject(SQL_COUNT_ENABLED, Long.class, tenantId, scene, excludeId);
        return count != null && count > 0;
    }

    /** enabled 列：空按启用；true/false、1/0、是/否都能认，其它值判为行级错误。 */
    private Boolean parseEnabled(String value) {
        if (value == null || value.isBlank()) {
            return Boolean.TRUE;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "true", "1", "yes", "y", "是" -> Boolean.TRUE;
            case "false", "0", "no", "n", "否" -> Boolean.FALSE;
            default -> throw new BizException(ErrorCode.PARAM_INVALID, "enabled 只能填 true 或 false");
        };
    }

    private boolean sceneUsed(long tenantId, String scene) {
        Long count = jdbcTemplate.queryForObject(SQL_COUNT_SCENE, Long.class, tenantId, scene);
        return count != null && count > 0;
    }

    private void ensureNoOtherEnabled(long tenantId, String scene, Long excludeId) {
        Long count = jdbcTemplate.queryForObject(
                SQL_COUNT_ENABLED, Long.class, tenantId, scene, excludeId == null ? -1L : excludeId);
        if (count != null && count > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "场景 " + scene + " 已有启用中的话术，请先停用再启用本条");
        }
    }

    private PhraseCommand normalize(PhraseCommand raw) {
        String scene = raw.scene() == null ? "" : raw.scene().trim().toUpperCase();
        if (!SCENES.contains(scene)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不支持的话术场景：" + raw.scene() + "，可选 " + SCENES);
        }
        String content = raw.content() == null ? "" : raw.content().trim();
        if (content.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "话术内容不能为空");
        }
        if (content.length() > MAX_CONTENT) {
            throw new BizException(ErrorCode.PARAM_INVALID, "话术内容不能超过 " + MAX_CONTENT + " 字");
        }
        String title = trimToNull(raw.title());
        if (title != null && title.length() > MAX_TITLE) {
            throw new BizException(ErrorCode.PARAM_INVALID, "标题不能超过 " + MAX_TITLE + " 字");
        }
        String remark = trimToNull(raw.remark());
        if (remark != null && remark.length() > MAX_REMARK) {
            throw new BizException(ErrorCode.PARAM_INVALID, "备注不能超过 " + MAX_REMARK + " 字");
        }
        return new PhraseCommand(
                scene,
                title,
                content,
                raw.sortNo() == null ? 0 : raw.sortNo(),
                raw.enabled() == null || raw.enabled(),
                remark);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void audit(long tenantId, AuditAction action, long id, String detail, String operator) {
        audit(tenantId, action, "phrase:" + id, detail, operator);
    }

    private void audit(long tenantId, AuditAction action, String target, String detail, String operator) {
        eventPublisher.publishEvent(
                new FaqAuditEvent(tenantId, action.name(), target, detail, operator == null ? "admin" : operator));
    }

    private static final RowMapper<PhraseView> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp created = rs.getTimestamp("created_at");
        Timestamp updated = rs.getTimestamp("updated_at");
        return new PhraseView(
                rs.getLong("id"),
                rs.getString("scene"),
                rs.getString("title"),
                rs.getString("content"),
                rs.getInt("sort_no"),
                rs.getBoolean("enabled"),
                rs.getString("remark"),
                created == null ? null : created.toLocalDateTime(),
                updated == null ? null : updated.toLocalDateTime());
    };

    /** 新增/修改入参。enabled 为空按 true 处理，避免前端漏传就变成停用。 */
    public record PhraseCommand(
            String scene, String title, String content, Integer sortNo, Boolean enabled, String remark) {}

    /** 管理台列表视图。 */
    public record PhraseView(
            long id,
            String scene,
            String title,
            String content,
            int sortNo,
            boolean enabled,
            String remark,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    /** 通用模板条目：不落库，套用时才会变成真实记录。 */
    public record PhraseTemplate(String scene, String title, String content, int sortNo) {}

    /** 套用结果：created 为新建条数，skippedScenes 为已有记录而跳过的场景。 */
    public record ApplyResult(int created, List<String> skippedScenes) {}

    /**
     * @param total    数据行数（不含表头、注释与空行）
     * @param created  新建条数
     * @param updated  更新条数
     * @param skipped  与库中一致、未产生写入的条数
     * @param dryRun   是否预览模式
     * @param warnings 已导入但字段被降级的行（如同场景启用冲突）
     * @param errors   未导入的行及原因
     */
    public record PhraseImportReport(
            int total,
            int created,
            int updated,
            int skipped,
            boolean dryRun,
            List<String> warnings,
            List<RowError> errors) {}

    /** @param line 行号，表头为第 1 行 */
    public record RowError(int line, String scene, String title, String message) {}

    private record CacheEntry(String text, long expireAt) {}
}
