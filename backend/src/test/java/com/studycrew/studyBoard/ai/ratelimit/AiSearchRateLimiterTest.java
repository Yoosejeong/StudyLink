package com.studycrew.studyBoard.ai.ratelimit;

import com.studycrew.studyBoard.apiPayload.code.status.ErrorStatus;
import com.studycrew.studyBoard.apiPayload.exception.GeneralException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class AiSearchRateLimiterTest {

    private static final AiRateLimitProperties PROPS =
            new AiRateLimitProperties(3, 20, 5, 250, ZoneId.of("America/Los_Angeles"), Duration.ofMillis(300), Duration.ofMillis(500));

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final AiSearchRateLimiter limiter = new AiSearchRateLimiter(redis, PROPS, meterRegistry);

    @Test
    void 스크립트_반환값이_올바르지_않으면_스크립트_오류로_기록하고_거절한다(CapturedOutput output) {
        scriptReturns(List.of(1L));

        assertUnavailable();

        assertThat(output).contains("failure=SCRIPT_ERROR");
        assertThat(meterRegistry.counter("ai.ratelimit.redis.failure", "failure", "SCRIPT_ERROR").count()).isEqualTo(1);
    }

    @Test
    void 스크립트가_알_수_없는_한도를_반환해도_스크립트_오류로_거절한다(CapturedOutput output) {
        scriptReturns(List.of(0L, "UNKNOWN_SCOPE", 3L));

        assertUnavailable();

        assertThat(output).contains("failure=SCRIPT_ERROR");
    }

    @Test
    void 분류되지_않은_Redis_예외도_거절한다(CapturedOutput output) {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("unknown"));

        assertUnavailable();

        assertThat(output).contains("failure=UNKNOWN");
    }

    @Test
    void 거절_한도별_지표를_남긴다() {
        scriptReturns(Arrays.asList(0L, "GLOBAL_DAY", 7L));

        assertThatThrownBy(() -> limiter.acquire("user@test.com"))
                .isInstanceOfSatisfying(AiRateLimitExceededException.class, e -> {
                    assertThat(e.getScope()).isEqualTo(AiRateLimitScope.GLOBAL_DAY);
                    assertThat(e.getRetryAfterSeconds()).isEqualTo(7);
                    assertThat(e.getCode()).isEqualTo(ErrorStatus._AI_SEARCH_GLOBAL_LIMIT_EXCEEDED);
                });

        assertThat(meterRegistry.counter("ai.ratelimit.rejected", "scope", "GLOBAL_DAY").count()).isEqualTo(1);
    }

    private void scriptReturns(List<?> result) {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(result);
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> limiter.acquire("user@test.com"))
                .isInstanceOfSatisfying(GeneralException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorStatus._AI_SEARCH_UNAVAILABLE));
    }
}
