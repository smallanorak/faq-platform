package com.faqplatform.core.context;

import org.springframework.core.task.TaskDecorator;

/**
 * 把提交线程的 traceId 带到工作线程。
 *
 * <p>用于 {@code ThreadPoolTaskExecutor}（问答埋点、统计回写等）：
 * 不装饰的话，{@code qa-event-N} 线程打的日志 traceId 恒为空，
 * 一次问答从接受到落库的链路在日志里断成两截。</p>
 */
public class TraceTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        String traceId = TraceIds.current();
        return () -> {
            TraceIds.put(traceId);
            try {
                runnable.run();
            } finally {
                TraceIds.clear();
            }
        };
    }
}
