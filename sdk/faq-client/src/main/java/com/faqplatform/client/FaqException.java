package com.faqplatform.client;

/**
 * 客户端抛出的唯一受检语义异常（运行时）。
 *
 * <p>三种来源：</p>
 * <ul>
 *   <li>服务端返回了非 {@code OK} 的业务码 —— {@link #code()} 是服务端的错误码，
 *       如 {@code AUTH401}、{@code TENANT429}；</li>
 *   <li>传输层失败（连接不上、读超时）—— {@code code} 为 {@code NETWORK}，
 *       {@code httpStatus} 为 {@code -1}；</li>
 *   <li>本地参数或签名计算问题 —— {@code SIGN_FAILED} / {@code INVALID_CONFIG}。</li>
 * </ul>
 */
public class FaqException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 传输层失败：连接拒绝、超时、TLS 握手失败等，没有 HTTP 状态码。 */
    public static final String CODE_NETWORK = "NETWORK";

    private final String code;
    private final int httpStatus;
    private final boolean retryable;

    public FaqException(String code, int httpStatus, String message, boolean retryable) {
        this(code, httpStatus, message, retryable, null);
    }

    public FaqException(String code, int httpStatus, String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    /** 服务端错误码；传输失败为 {@link #CODE_NETWORK}。 */
    public String code() {
        return code;
    }

    /** HTTP 状态码；传输失败为 {@code -1}。 */
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * 该错误按客户端的判定是否值得重试。
     *
     * <p>注意：客户端在抛错前已经按这个判断重试过了，最外层拿到的异常通常是
     * 「重试耗尽」之后的最后一次失败。这个标记留给调用方做更上层的策略
     * （比如放进 MQ 延迟重投）。</p>
     */
    public boolean retryable() {
        return retryable;
    }

    @Override
    public String toString() {
        return "FaqException{code=" + code + ", httpStatus=" + httpStatus
                + ", retryable=" + retryable + ", message=" + getMessage() + '}';
    }
}
