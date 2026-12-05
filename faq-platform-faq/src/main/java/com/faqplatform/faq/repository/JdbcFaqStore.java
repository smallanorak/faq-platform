package com.faqplatform.faq.repository;

import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.repository.FaqStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 基于 JdbcTemplate 的 FAQ 读取实现。
 * <p>所有 SQL 显式携带 tenant_id，不允许出现无租户条件的查询。</p>
 */
public class JdbcFaqStore implements FaqStore {

    private static final String COLUMNS =
            "id, tenant_id, question, answer, answer_type, category_id, tags, weight, status, effective_from, effective_to";

    private static final String SQL_LIST_PUBLISHED =
            "SELECT " + COLUMNS + " FROM faq_item WHERE tenant_id = ? AND deleted = 0 AND status = 'PUBLISHED' "
                    + "AND (effective_from IS NULL OR effective_from <= CURRENT_TIMESTAMP(3)) "
                    + "AND (effective_to IS NULL OR effective_to >= CURRENT_TIMESTAMP(3))";

    private static final String SQL_FIND_BY_ID =
            "SELECT " + COLUMNS + " FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_COUNT = "SELECT COUNT(1) FROM faq_item WHERE tenant_id = ? AND deleted = 0";

    private static final String SQL_SYNONYMS =
            "SELECT faq_id, synonym FROM faq_synonym WHERE tenant_id = ? AND deleted = 0 ORDER BY sort_no, id";

    private static final String SQL_SYNONYMS_BY_ID =
            "SELECT synonym FROM faq_synonym WHERE tenant_id = ? AND faq_id = ? AND deleted = 0 ORDER BY sort_no, id";

    private final JdbcTemplate jdbcTemplate;

    public JdbcFaqStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<FaqDoc> listPublished(Long tenantId) {
        List<FaqDoc> docs = jdbcTemplate.query(SQL_LIST_PUBLISHED, FaqRowMapper.INSTANCE, tenantId);
        if (docs.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> synonyms = loadSynonyms(tenantId);
        List<FaqDoc> result = new ArrayList<>(docs.size());
        for (FaqDoc doc : docs) {
            result.add(doc.withSynonyms(synonyms.getOrDefault(doc.id(), List.of())));
        }
        return result;
    }

    @Override
    public Optional<FaqDoc> findById(Long tenantId, Long faqId) {
        List<FaqDoc> docs = jdbcTemplate.query(SQL_FIND_BY_ID, FaqRowMapper.INSTANCE, tenantId, faqId);
        if (docs.isEmpty()) {
            return Optional.empty();
        }
        List<String> synonyms = jdbcTemplate.queryForList(SQL_SYNONYMS_BY_ID, String.class, tenantId, faqId);
        return Optional.of(docs.get(0).withSynonyms(synonyms));
    }

    @Override
    public long countByTenant(Long tenantId) {
        Long count = jdbcTemplate.queryForObject(SQL_COUNT, Long.class, tenantId);
        return count == null ? 0L : count;
    }

    private Map<Long, List<String>> loadSynonyms(Long tenantId) {
        Map<Long, List<String>> result = new HashMap<>();
        jdbcTemplate.query(
                SQL_SYNONYMS,
                rs -> {
                    result.computeIfAbsent(rs.getLong("faq_id"), key -> new ArrayList<>())
                            .add(rs.getString("synonym"));
                },
                tenantId);
        return result;
    }
}
