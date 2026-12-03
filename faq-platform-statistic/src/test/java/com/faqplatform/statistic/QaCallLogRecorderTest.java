package com.faqplatform.statistic;

import com.faqplatform.core.event.AnswerCompletedEvent;
import com.faqplatform.core.model.AnswerResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class QaCallLogRecorderTest {

    @Test
    void rejectedQuestionIsNotPersistedInPlainText() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        QaCallLogRecorder recorder = new QaCallLogRecorder(jdbc);
        String sensitive = "这是一句包含敏感词的问题";

        recorder.onAnswerCompleted(new AnswerCompletedEvent(1L, "demo-app", sensitive,
                new AnswerResult(AnswerResult.Source.REJECTED, "内容不合规", List.of(), "trace-1", 5L)));

        String persisted = capturedQuestion(jdbc);
        assertThat(persisted).startsWith(QaCallLogRecorder.REJECTED_MARK);
        assertThat(persisted).contains("长度=" + sensitive.length());
        assertThat(persisted).doesNotContain("敏感词");
    }

    @Test
    void normalQuestionIsPersisted() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        QaCallLogRecorder recorder = new QaCallLogRecorder(jdbc);

        recorder.onAnswerCompleted(new AnswerCompletedEvent(1L, "demo-app", "密码忘了怎么办",
                new AnswerResult(AnswerResult.Source.FALLBACK, "抱歉", List.of(), "trace-2", 8L)));

        assertThat(capturedQuestion(jdbc)).isEqualTo("密码忘了怎么办");
    }

    @Test
    void longQuestionIsTruncatedTo500() {
        String longQuestion = "问".repeat(600);
        String persisted = QaCallLogRecorder.loggableQuestion(longQuestion, AnswerResult.Source.FAQ);

        assertThat(persisted).hasSize(500);
    }

    @Test
    void rejectedNullQuestionIsSafe() {
        assertThat(QaCallLogRecorder.loggableQuestion(null, AnswerResult.Source.REJECTED))
                .isEqualTo(QaCallLogRecorder.REJECTED_MARK + " 长度=0");
    }

    private String capturedQuestion(JdbcTemplate jdbc) {
        ArgumentCaptor<String> question = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(anyString(), eq(1L), eq("demo-app"), anyString(),
                question.capture(), anyString(), any(), any(), any());
        return question.getValue();
    }
}
