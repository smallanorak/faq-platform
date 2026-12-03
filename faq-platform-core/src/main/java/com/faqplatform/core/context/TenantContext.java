package com.faqplatform.core.context;

/**
 * 租户上下文。所有入口（管理端、开放接口、异步线程、MQ 消费者）都必须显式写入。
 * <p>注意：异步任务需手工传递，禁止依赖 ThreadLocal 继承。</p>
 */
public final class TenantContext {

    private static final ThreadLocal<TenantInfo> HOLDER = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void set(TenantInfo info) {
        HOLDER.set(info);
    }

    public static TenantInfo get() {
        return HOLDER.get();
    }

    public static Long tenantId() {
        TenantInfo info = HOLDER.get();
        return info == null ? null : info.tenantId();
    }

    public static Long requireTenantId() {
        Long tenantId = tenantId();
        if (tenantId == null) {
            throw new com.faqplatform.core.exception.BizException(
                    com.faqplatform.core.exception.ErrorCode.TENANT_MISSING);
        }
        return tenantId;
    }

    public static String traceId() {
        TenantInfo info = HOLDER.get();
        return info == null ? null : info.traceId();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
