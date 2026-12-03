package com.faqplatform.openapi.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 缓存请求体，供签名校验与后续业务读取（请求体只能读一次）。
 * <p>读取带硬上限：开放接口是问答请求，1MB 足以容纳任何正常报文。无上限的全量读入
 * 是一个内存放大入口——攻击者用一个几十 MB 的 body 就能把堆吃满，而这一步发生在
 * 鉴权之前、还没有任何限流保护。超限抛 {@link BodyTooLargeException}，过滤器返回 413。</p>
 */
public class CachedBodyRequestWrapper extends HttpServletRequestWrapper {

    /** 默认请求体上限：1MB。 */
    public static final int MAX_BODY_BYTES = 1024 * 1024;

    private final byte[] body;

    public CachedBodyRequestWrapper(HttpServletRequest request) throws IOException {
        this(request, MAX_BODY_BYTES);
    }

    public CachedBodyRequestWrapper(HttpServletRequest request, int maxBodyBytes) throws IOException {
        super(request);
        this.body = readCapped(request, maxBodyBytes);
    }

    /**
     * 先看 Content-Length 快速拒绝，再在读取过程中累计校验——Content-Length 缺失
     * （分块传输）或伪造时，只能靠读取上限兜底。
     */
    private static byte[] readCapped(HttpServletRequest request, int maxBodyBytes) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > maxBodyBytes) {
            throw new BodyTooLargeException(maxBodyBytes);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(declared > 0 ? (int) declared : 1024);
        byte[] buffer = new byte[8192];
        try (InputStream in = request.getInputStream()) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + read > maxBodyBytes) {
                    throw new BodyTooLargeException(maxBodyBytes);
                }
                out.write(buffer, 0, read);
            }
        }
        return out.toByteArray();
    }

    public byte[] cachedBody() {
        return body;
    }

    public String bodyAsString() {
        return new String(body, StandardCharsets.UTF_8);
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream source = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return source.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("签名过滤器不支持异步读取");
            }

            @Override
            public int read() {
                return source.read();
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
    }

    /**
     * 请求体超限。继承 {@link IOException} 是为了不改变包装器「读失败」的签名，
     * 调用方可以只 catch 这一种并返回 413。
     */
    public static class BodyTooLargeException extends IOException {

        private final int maxBodyBytes;

        public BodyTooLargeException(int maxBodyBytes) {
            super("request body exceeds " + maxBodyBytes + " bytes");
            this.maxBodyBytes = maxBodyBytes;
        }

        public int maxBodyBytes() {
            return maxBodyBytes;
        }
    }
}
