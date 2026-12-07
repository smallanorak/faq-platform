package com.faqplatform.account.config;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class LoggingSmsSenderTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(LoggingSmsSender.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;

    @BeforeEach
    void attach() {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
        logger.setLevel(previousLevel);
    }

    @Test
    void doesNotLogCodeByDefault() {
        new LoggingSmsSender(false).send("13800138000", "LOGIN", "123456");

        assertThat(messages()).contains("138****8000").doesNotContain("123456");
    }

    @Test
    void logsCodeOnlyWhenExplicitlyEnabled() {
        new LoggingSmsSender(true).send("13800138000", "LOGIN", "123456");

        assertThat(messages()).contains("138****8000", "123456");
    }

    private String messages() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + b);
    }
}
