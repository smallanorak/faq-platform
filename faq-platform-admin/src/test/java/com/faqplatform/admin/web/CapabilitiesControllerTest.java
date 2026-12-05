package com.faqplatform.admin.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.core.pipeline.PipelineProperties;
import com.faqplatform.core.pipeline.PluginRegistry;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 版本号注入：显式配置优先，未配置时回落 classpath 的 build-info，都没有才是 dev。
 *
 * <p>单测里没有 build-info.properties（那是 package 阶段生成的），所以「未配置」这一支
 * 正好验证 IDE / 单测场景的降级行为。</p>
 */
class CapabilitiesControllerTest {

    private static CapabilitiesController controller(String configured) {
        PipelineProperties pipeline = new PipelineProperties(
                5,
                3,
                0.55,
                3000,
                500,
                "不知道",
                new PipelineProperties.Steps(true, false, false),
                PipelineProperties.AnswerStrategy.FAQ_FIRST,
                3,
                512);
        return new CapabilitiesController(new PluginRegistry(List.of()), pipeline, configured);
    }

    @Test
    @DisplayName("显式配置（容器打标签）优先，且去掉首尾空白")
    void configuredVersionWins() {
        assertThat(controller("  v1.2.3  ").capabilities().data().buildVersion())
                .isEqualTo("v1.2.3");
    }

    @Test
    @DisplayName("未配置且无 build-info 时回落 dev，不返回空串")
    void fallsBackToDev() {
        assertThat(controller("").capabilities().data().buildVersion()).isEqualTo("dev");
        assertThat(controller(null).capabilities().data().buildVersion()).isEqualTo("dev");
    }
}
