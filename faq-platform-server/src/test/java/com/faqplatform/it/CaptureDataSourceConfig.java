package com.faqplatform.it;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 把数据源换成带 SQL 记录的代理，供租户隔离契约测试断言"实际执行的 SQL"。
 *
 * <p>只影响测试上下文：Flyway 与应用共用同一个代理，因此捕获到的就是真实运行时的语句。</p>
 */
@TestConfiguration(proxyBeanMethods = false)
public class CaptureDataSourceConfig {

    @Bean(destroyMethod = "close")
    @Primary
    public DataSource capturingDataSource(DataSourceProperties properties) {
        HikariDataSource hikari = properties
                .initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
        return SqlCapture.wrap(hikari);
    }
}
