package com.faqplatform.account.web;

import com.faqplatform.account.service.SmsChannelService;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台-短信通道：运营维护多条通道，按优先级自动 failover。
 *
 * <p>密钥只写不读：列表只回 {@code secretConfigured}，更新时留空表示沿用旧密钥。
 * 路径在 {@code /api/v1/platform/*} 下，由 {@code PlatformAuthFilter} 校验平台令牌。</p>
 */
@Tag(name = "平台-短信通道", description = "通道优先级、免费额度、启停与熔断状态")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/sms/channels")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PlatformSmsChannelController {

    private final SmsChannelService service;

    public PlatformSmsChannelController(SmsChannelService service) {
        this.service = service;
    }

    @Operation(summary = "通道列表", description = "按 priority 升序；含当日用量与连续失败次数")
    @GetMapping
    public ApiResponse<List<SmsChannelService.ChannelView>> list() {
        return ApiResponse.ok(service.list());
    }

    @Operation(summary = "新建通道")
    @PostMapping
    public ApiResponse<SmsChannelService.ChannelView> create(@Valid @RequestBody ChannelRequest request) {
        return ApiResponse.ok(service.create(request.toCommand(), null));
    }

    @Operation(summary = "修改通道", description = "appSecret 留空表示沿用旧密钥；保存后清零熔断计数")
    @PutMapping("/{id}")
    public ApiResponse<SmsChannelService.ChannelView> update(
            @PathVariable long id, @Valid @RequestBody ChannelRequest request) {
        return ApiResponse.ok(service.update(id, request.toCommand(), null));
    }

    @Operation(summary = "删除通道", description = "软删；已发出的验证码不受影响")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id, null);
        return ApiResponse.ok(null);
    }

    /**
     * @param name         通道名，如「阿里云-主」
     * @param provider     GENERIC_HTTP / ALIYUN / TENCENT
     * @param endpoint     网关地址；GENERIC_HTTP 必填，阿里云可空走默认域名
     * @param appKey       AccessKeyId 或网关 key
     * @param appSecret    密钥；更新时留空表示沿用
     * @param signName     短信签名
     * @param templateCode 模板编号
     * @param templateBody 模板正文，含 {code} 占位
     * @param extJson      扩展参数
     * @param priority     越小越先尝试
     * @param enabled      是否启用
     * @param dailyQuota   每日额度，0 不限
     * @param remark       备注
     */
    public record ChannelRequest(
            @NotBlank(message = "通道名不能为空") @Size(max = 64, message = "通道名不超过 64 字") String name,
            @NotBlank(message = "通道协议不能为空") String provider,
            String endpoint,
            String appKey,
            String appSecret,
            String signName,
            String templateCode,
            String templateBody,
            String extJson,
            int priority,
            boolean enabled,
            int dailyQuota,
            String remark) {

        SmsChannelService.SaveCommand toCommand() {
            return new SmsChannelService.SaveCommand(
                    name,
                    provider,
                    endpoint,
                    appKey,
                    appSecret,
                    signName,
                    templateCode,
                    templateBody,
                    extJson,
                    priority,
                    enabled,
                    dailyQuota,
                    remark);
        }
    }
}
