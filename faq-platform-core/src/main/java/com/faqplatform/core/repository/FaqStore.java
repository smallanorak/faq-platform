package com.faqplatform.core.repository;

import com.faqplatform.core.model.FaqDoc;

import java.util.List;
import java.util.Optional;

/**
 * FAQ 读取端口。插件层通过该接口取数，不直接依赖业务模块的 DAO。
 */
public interface FaqStore {

    /** 拉取租户下全部已发布 FAQ（Lite 模式索引构建用）。 */
    List<FaqDoc> listPublished(Long tenantId);

    Optional<FaqDoc> findById(Long tenantId, Long faqId);

    /** 租户 FAQ 总数，用于配额校验。 */
    long countByTenant(Long tenantId);
}
