package com.faqplatform.openapi.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CachedBodyRequestWrapperTest {

    @Test
    void readsBodyWithinLimit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        byte[] content = "{\"question\":\"测试\"}".getBytes(StandardCharsets.UTF_8);
        request.setContent(content);

        CachedBodyRequestWrapper wrapper = new CachedBodyRequestWrapper(request);

        assertThat(wrapper.cachedBody()).isEqualTo(content);
        assertThat(wrapper.bodyAsString()).isEqualTo("{\"question\":\"测试\"}");
    }

    @Test
    void rejectsByDeclaredContentLength() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContent(new byte[64]);

        assertThatThrownBy(() -> new CachedBodyRequestWrapper(request, 16))
                .isInstanceOf(CachedBodyRequestWrapper.BodyTooLargeException.class)
                .hasMessageContaining("16");
    }

    @Test
    void rejectsWhenReadingPastLimitWithoutContentLength() {
        MockHttpServletRequest request = new MockHttpServletRequest() {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        request.setContent(new byte[64]);

        assertThatThrownBy(() -> new CachedBodyRequestWrapper(request, 16))
                .isInstanceOf(CachedBodyRequestWrapper.BodyTooLargeException.class);
    }

    @Test
    void acceptsBodyExactlyAtLimit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest() {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        request.setContent(new byte[16]);

        CachedBodyRequestWrapper wrapper = new CachedBodyRequestWrapper(request, 16);

        assertThat(wrapper.cachedBody()).hasSize(16);
    }

    @Test
    void defaultLimitIsOneMegabyte() {
        assertThat(CachedBodyRequestWrapper.MAX_BODY_BYTES).isEqualTo(1024 * 1024);
    }
}
