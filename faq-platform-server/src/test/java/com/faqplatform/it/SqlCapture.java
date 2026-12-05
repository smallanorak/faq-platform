package com.faqplatform.it;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.sql.DataSource;

/**
 * 记录通过 {@link DataSource} 真正下发的 SQL。
 *
 * <p>租户隔离契约测试不读源码字符串（拼接、动态 WHERE 会误判），
 * 而是在数据源边界拦截，验证"实际执行的 SQL"是否带 {@code tenant_id}——
 * 这才对应线上真实行为。</p>
 *
 * <p>只记录 {@code prepareStatement}/{@code createStatement} 收到的 SQL 文本；
 * 参数值不记录，避免测试日志里出现密钥与问题原文。</p>
 */
public final class SqlCapture {

    private static final List<String> STATEMENTS = Collections.synchronizedList(new ArrayList<>());

    private SqlCapture() {}

    public static void reset() {
        STATEMENTS.clear();
    }

    public static List<String> statements() {
        synchronized (STATEMENTS) {
            return List.copyOf(STATEMENTS);
        }
    }

    public static DataSource wrap(DataSource delegate) {
        return (DataSource) Proxy.newProxyInstance(
                SqlCapture.class.getClassLoader(),
                new Class<?>[] {DataSource.class, AutoCloseable.class},
                (proxy, method, args) -> {
                    if ("close".equals(method.getName()) && (args == null || args.length == 0)) {
                        ((AutoCloseable) delegate).close();
                        return null;
                    }
                    if ("getConnection".equals(method.getName()) && (args == null || args.length == 0)) {
                        Connection connection = (Connection) invoke(delegate, method, args);
                        return wrapConnection(connection);
                    }
                    return invoke(delegate, method, args);
                });
    }

    private static Connection wrapConnection(Connection delegate) {
        return (Connection) Proxy.newProxyInstance(
                SqlCapture.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (args != null
                            && args.length > 0
                            && args[0] instanceof String sql
                            && method.getName().startsWith("prepare")) {
                        record(sql);
                    }
                    if ("createStatement".equals(method.getName())) {
                        Statement statement = (Statement) invoke(delegate, method, args);
                        return wrapStatement(statement);
                    }
                    return invoke(delegate, method, args);
                });
    }

    private static Statement wrapStatement(Statement delegate) {
        return (Statement) Proxy.newProxyInstance(
                SqlCapture.class.getClassLoader(), new Class<?>[] {Statement.class}, (proxy, method, args) -> {
                    if (args != null && args.length > 0 && args[0] instanceof String sql) {
                        String name = method.getName();
                        if (name.startsWith("execute") || "addBatch".equals(name)) {
                            record(sql);
                        }
                    }
                    return invoke(delegate, method, args);
                });
    }

    private static void record(String sql) {
        if (sql != null && !sql.isBlank()) {
            STATEMENTS.add(sql);
        }
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw ex.getTargetException();
        }
    }
}
