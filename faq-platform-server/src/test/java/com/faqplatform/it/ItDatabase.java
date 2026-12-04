package com.faqplatform.it;

import org.testcontainers.DockerClientFactory;

/**
 * 集成测试的运行条件与数据库来源。
 *
 * <p>优先使用 Docker 里的 MySQL 容器（Testcontainers）；没有 Docker 时，若显式传了
 * {@code -Dfaq.it.jdbc.url} 则连外部 MySQL（CI 用 service container，本地用已装的 MySQL）。
 * 两者都没有时整个集成测试类跳过，而不是失败——这样在只有 JDK 的机器上 `mvn verify` 仍然全绿。</p>
 */
public final class ItDatabase {

    private static String url;
    private static String username;
    private static String password;

    private ItDatabase() {
    }

    public static synchronized boolean available() {
        if (externalUrl() != null) {
            assignExternal();
            return true;
        }
        try {
            if (!DockerClientFactory.instance().isDockerAvailable()) {
                return false;
            }
            org.testcontainers.containers.MySQLContainer<?> container =
                    new org.testcontainers.containers.MySQLContainer<>("mysql:8.0")
                            .withDatabaseName("faq_platform_it")
                            .withUsername("faq")
                            .withPassword("faq123456")
                            .withCommand("--character-set-server=utf8mb4",
                                    "--collation-server=utf8mb4_general_ci");
            container.start();
            url = container.getJdbcUrl();
            username = container.getUsername();
            password = container.getPassword();
            Runtime.getRuntime().addShutdownHook(new Thread(container::stop));
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    static synchronized String url() {
        if (url == null) {
            assignExternal();
        }
        return url;
    }

    static synchronized String username() {
        if (username == null) {
            assignExternal();
        }
        return username;
    }

    static synchronized String password() {
        if (password == null) {
            assignExternal();
        }
        return password;
    }

    private static void assignExternal() {
        url = externalUrl() == null
                ? "jdbc:mysql://127.0.0.1:3306/faq_platform_it"
                        + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                        + "&allowPublicKeyRetrieval=true&useSSL=false"
                : externalUrl();
        username = envOrProperty("FAQ_IT_JDBC_USERNAME", "faq.it.jdbc.username", "faq");
        password = envOrProperty("FAQ_IT_JDBC_PASSWORD", "faq.it.jdbc.password", "faq123456");
    }

    /** 系统属性优先，其次环境变量；Windows 上命令行里的 & 会被 cmd 截断，集成测试建议用环境变量。 */
    private static String externalUrl() {
        String property = System.getProperty("faq.it.jdbc.url");
        if (property != null && !property.isBlank()) {
            return property;
        }
        String env = System.getenv("FAQ_IT_JDBC_URL");
        return env == null || env.isBlank() ? null : env;
    }

    private static String envOrProperty(String envName, String propertyName, String fallback) {
        String property = System.getProperty(propertyName);
        if (property != null && !property.isBlank()) {
            return property;
        }
        String env = System.getenv(envName);
        return env == null || env.isBlank() ? fallback : env;
    }
}
