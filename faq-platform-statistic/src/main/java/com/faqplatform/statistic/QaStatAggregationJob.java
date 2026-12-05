package com.faqplatform.statistic;

import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 统计聚合定时任务。
 * <p>每轮重算「今天 + 最近 N 天」（N 由 {@code faq.stat.aggregation.backfill-days} 指定，默认 2）。
 * 只算今天是不够的：跨零点写入、异步落库延迟、历史补录都可能在当天 00:10 之后才进明细表，
 * 而聚合行一旦写定就不再重算，会造成永久性统计偏差。滚动回补把窗口内的数据始终收敛到一致。</p>
 * <p>聚合幂等，多实例同时运行不会产生脏数据；需要唯一执行时可在部分实例设
 * {@code faq.stat.aggregation.enabled=false}。</p>
 */
public class QaStatAggregationJob {

    private static final Logger log = LoggerFactory.getLogger(QaStatAggregationJob.class);

    private final QaStatAggregator aggregator;
    private final int backfillDays;

    public QaStatAggregationJob(QaStatAggregator aggregator) {
        this(aggregator, 2);
    }

    public QaStatAggregationJob(QaStatAggregator aggregator, int backfillDays) {
        this.aggregator = aggregator;
        this.backfillDays = Math.max(0, backfillDays);
    }

    @Scheduled(
            fixedDelayString = "${faq.stat.aggregation.today-interval:PT5M}",
            initialDelayString = "${faq.stat.aggregation.initial-delay:PT1M}")
    public void aggregateRecent() {
        LocalDate today = LocalDate.now();
        int written = 0;
        for (int offset = 0; offset <= backfillDays; offset++) {
            LocalDate date = today.minusDays(offset);
            try {
                written += aggregator.aggregate(date);
            } catch (RuntimeException ex) {
                log.warn("统计聚合失败：date={}，下一轮重试", date, ex);
            }
        }
        if (written > 0) {
            log.debug("统计聚合完成：{}~{} 共 {} 个租户行", today.minusDays(backfillDays), today, written);
        }
    }
}
