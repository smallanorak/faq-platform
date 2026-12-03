package com.faqplatform.statistic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.LocalDate;

/**
 * 统计聚合定时任务：每 5 分钟重算今天（当天数据持续增长），每天 00:10 补算昨天。
 * <p>聚合幂等，多实例同时运行不会产生脏数据；如需唯一执行可通过
 * {@code faq.stat.aggregation.enabled=false} 在部分实例关闭。</p>
 */
public class QaStatAggregationJob {

    private static final Logger log = LoggerFactory.getLogger(QaStatAggregationJob.class);

    private final QaStatAggregator aggregator;

    public QaStatAggregationJob(QaStatAggregator aggregator) {
        this.aggregator = aggregator;
    }

    @Scheduled(fixedDelayString = "${faq.stat.aggregation.today-interval:PT5M}",
            initialDelayString = "${faq.stat.aggregation.initial-delay:PT1M}")
    public void aggregateToday() {
        run(LocalDate.now());
    }

    @Scheduled(cron = "${faq.stat.aggregation.daily-cron:0 10 0 * * *}")
    public void aggregateYesterday() {
        run(LocalDate.now().minusDays(1));
    }

    private void run(LocalDate date) {
        try {
            aggregator.aggregate(date);
        } catch (RuntimeException ex) {
            log.warn("统计聚合失败：date={}，下次调度重试", date, ex);
        }
    }
}
