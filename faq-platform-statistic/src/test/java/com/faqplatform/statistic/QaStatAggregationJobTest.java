package com.faqplatform.statistic;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 聚合任务必须回补最近几天：只算今天会漏掉跨零点与晚到写入的数据。
 */
class QaStatAggregationJobTest {

    @Test
    void aggregatesTodayAndBackfillWindow() {
        QaStatAggregator aggregator = mock(QaStatAggregator.class);

        new QaStatAggregationJob(aggregator, 2).aggregateRecent();

        LocalDate today = LocalDate.now();
        verify(aggregator).aggregate(today);
        verify(aggregator).aggregate(today.minusDays(1));
        verify(aggregator).aggregate(today.minusDays(2));
        verify(aggregator, times(3)).aggregate(any());
    }

    @Test
    void defaultWindowIsThreeDays() {
        QaStatAggregator aggregator = mock(QaStatAggregator.class);

        new QaStatAggregationJob(aggregator).aggregateRecent();

        verify(aggregator, times(3)).aggregate(any());
    }

    @Test
    void singleDayFailureDoesNotAbortTheRest() {
        QaStatAggregator aggregator = mock(QaStatAggregator.class);
        when(aggregator.aggregate(any()))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn(1);

        QaStatAggregationJob job = new QaStatAggregationJob(aggregator, 2);

        assertDoesNotThrow(job::aggregateRecent);
        verify(aggregator, times(3)).aggregate(any());
    }

    @Test
    void negativeBackfillIsClampedToToday() {
        QaStatAggregator aggregator = mock(QaStatAggregator.class);

        new QaStatAggregationJob(aggregator, -5).aggregateRecent();

        verify(aggregator, times(1)).aggregate(any());
    }
}
