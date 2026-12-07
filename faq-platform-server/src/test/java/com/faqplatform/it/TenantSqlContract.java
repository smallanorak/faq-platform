package com.faqplatform.it;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 租户隔离 SQL 契约的解析与判定。
 *
 * <p>只做足够保守的语法识别，不追求完整 SQL 解析器：
 * 先去掉注释与字符串字面量，再按首关键字区分读写，最后检查租户表的过滤条件。
 * 宁可对可疑 SQL 报错，也不要用“SQL 里出现了 tenant_id”这种宽松判断放过只查不滤的语句。</p>
 */
final class TenantSqlContract {

    private static final Pattern STRING_LITERAL = Pattern.compile("'(?:''|[^'])*'");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern LINE_COMMENT = Pattern.compile("(?m)--[^\\n]*");
    private static final Pattern FROM_OR_JOIN = Pattern.compile("\\b(?:FROM|JOIN)\\s+([A-Z0-9_]+)");
    private static final Pattern INSERT_TARGET = Pattern.compile("\\bINSERT\\s+INTO\\s+([A-Z0-9_]+)");
    private static final Pattern UPDATE_TARGET = Pattern.compile("\\bUPDATE\\s+([A-Z0-9_]+)");
    private static final Pattern DELETE_TARGET = Pattern.compile("\\bDELETE\\s+FROM\\s+([A-Z0-9_]+)");
    private static final Pattern TENANT_COLUMN = Pattern.compile("\\bTENANT_ID\\b");

    private TenantSqlContract() {}

    static List<String> violations(List<String> statements, Set<String> tenantTables, List<Allowed> allowed) {
        List<String> violations = new ArrayList<>();
        for (String raw : statements) {
            String sql = normalize(raw);
            if (sql.isBlank()) {
                continue;
            }
            String upper = sql.toUpperCase(Locale.ROOT);
            Operation operation = operation(upper);
            if (operation == null) {
                continue;
            }
            Set<String> referenced = referencedTenantTables(upper, tenantTables, operation);
            if (referenced.isEmpty()) {
                continue;
            }
            if (allowed.stream().anyMatch(item -> item.pattern().matcher(upper).find())) {
                continue;
            }
            if (!carriesTenantScope(upper, operation)) {
                violations.add(sql + "  [tables=" + String.join(",", referenced) + "]");
            }
        }
        return violations.stream().distinct().toList();
    }

    private static Operation operation(String upper) {
        if (upper.startsWith("SELECT") || upper.startsWith("WITH")) {
            return Operation.SELECT;
        }
        if (upper.startsWith("INSERT")) {
            return Operation.INSERT;
        }
        if (upper.startsWith("UPDATE")) {
            return Operation.UPDATE;
        }
        if (upper.startsWith("DELETE")) {
            return Operation.DELETE;
        }
        return null;
    }

    private static Set<String> referencedTenantTables(String upper, Set<String> tenantTables, Operation operation) {
        Set<String> found = new LinkedHashSet<>();
        if (operation == Operation.SELECT) {
            Matcher matcher = FROM_OR_JOIN.matcher(upper);
            while (matcher.find()) {
                String table = matcher.group(1).toLowerCase(Locale.ROOT);
                if (tenantTables.contains(table)) {
                    found.add(table);
                }
            }
            return found;
        }
        Matcher target =
                switch (operation) {
                    case INSERT -> INSERT_TARGET.matcher(upper);
                    case UPDATE -> UPDATE_TARGET.matcher(upper);
                    case DELETE -> DELETE_TARGET.matcher(upper);
                    default -> null;
                };
        if (target != null && target.find()) {
            String table = target.group(1).toLowerCase(Locale.ROOT);
            if (tenantTables.contains(table)) {
                found.add(table);
            }
        }
        return found;
    }

    private static boolean carriesTenantScope(String upper, Operation operation) {
        return switch (operation) {
            case SELECT -> filteredSelect(upper);
            case INSERT -> insertCarriesTenantColumn(upper);
            case UPDATE, DELETE -> whereCarriesTenantId(upper);
        };
    }

    /** SELECT 的 tenant_id 必须出现在 WHERE 或某个 JOIN ON 子句里，仅出现在列清单不算过滤。 */
    private static boolean filteredSelect(String upper) {
        int where = indexOfWord(upper, "WHERE");
        if (where >= 0 && TENANT_COLUMN.matcher(upper.substring(where)).find()) {
            return true;
        }
        Matcher joinOn = Pattern.compile("\\bJOIN\\s+[A-Z0-9_]+(?:\\s+[A-Z0-9_]+)?\\s+ON\\b")
                .matcher(upper);
        while (joinOn.find()) {
            int start = joinOn.end();
            int end = upper.length();
            for (String boundary : new String[] {"JOIN", "WHERE", "GROUP", "ORDER", "LIMIT"}) {
                int next = indexOfWord(upper.substring(start), boundary);
                if (next >= 0 && start + next < end) {
                    end = start + next;
                }
            }
            if (TENANT_COLUMN.matcher(upper.substring(start, end)).find()) {
                return true;
            }
        }
        return false;
    }

    /** INSERT 的列清单或 SET 子句必须显式写 tenant_id。 */
    private static boolean insertCarriesTenantColumn(String upper) {
        int targetEnd = upper.indexOf("INTO");
        int open = upper.indexOf('(', targetEnd);
        int values = indexOfWord(upper, "VALUES");
        if (open >= 0 && (values < 0 || open < values)) {
            int close = matchingParen(upper, open);
            if (close > open) {
                String columns = upper.substring(open + 1, close);
                for (String column : columns.split(",")) {
                    if ("TENANT_ID".equals(column.trim().replace("`", ""))) {
                        return true;
                    }
                }
            }
        }
        int set = indexOfWord(upper, "SET");
        return set >= 0 && TENANT_COLUMN.matcher(upper.substring(set)).find();
    }

    private static boolean whereCarriesTenantId(String upper) {
        int where = indexOfWord(upper, "WHERE");
        return where >= 0 && TENANT_COLUMN.matcher(upper.substring(where)).find();
    }

    private static int matchingParen(String sql, int open) {
        int depth = 0;
        for (int i = open; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        // 多行 INSERT 可能带 ON DUPLICATE KEY UPDATE，截到 VALUES 之前也能取到列清单
        int values = indexOfWord(sql, "VALUES");
        return values > open ? values - 1 : -1;
    }

    private static int indexOfWord(String sql, String word) {
        Matcher matcher = Pattern.compile("\\b" + word + "\\b").matcher(sql);
        return matcher.find() ? matcher.start() : -1;
    }

    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String sql = BLOCK_COMMENT.matcher(raw).replaceAll(" ");
        sql = LINE_COMMENT.matcher(sql).replaceAll(" ");
        sql = STRING_LITERAL.matcher(sql).replaceAll("''");
        sql = sql.replace('`', ' ');
        return sql.replaceAll("\\s+", " ").trim();
    }

    enum Operation {
        SELECT,
        INSERT,
        UPDATE,
        DELETE
    }

    /** 显式放行的跨租户语句；理由必须写清楚，条数上限由测试断言。 */
    record Allowed(Pattern pattern, String reason) {}
}
