package com.studycrew.studyBoard.ai.ratelimit;

import com.studycrew.studyBoard.apiPayload.code.status.ErrorStatus;
import com.studycrew.studyBoard.apiPayload.exception.GeneralException;
import io.lettuce.core.RedisCommandExecutionException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

/**
 * 사용자별·서비스 전체 AI 검색 호출 제한. 여러 서버가 같은 Redis 카운터를 Lua 스크립트로 원자적으로 판정한다.
 * Redis로 한도를 확인할 수 없으면 Gemini 비용을 막기 위해 요청을 거절한다 (Fail-closed).
 */
@Slf4j
@Component
public class AiSearchRateLimiter {

    static final String USER_MINUTE_KEY = "rl:ai:user:minute:";
    static final String USER_DAY_KEY = "rl:ai:user:day:";
    private static final String GLOBAL_MINUTE_KEY = "rl:ai:global:minute";
    private static final String GLOBAL_DAY_KEY = "rl:ai:global:day";

    enum RedisFailure { CONNECTION_FAILURE, TIMEOUT, SCRIPT_ERROR, UNKNOWN }

    private final StringRedisTemplate redis;
    private final AiRateLimitProperties props;
    private final MeterRegistry meterRegistry;
    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> script = new DefaultRedisScript<>();

    public AiSearchRateLimiter(@Qualifier("aiRateLimitRedisTemplate") StringRedisTemplate redis,
                               AiRateLimitProperties props, MeterRegistry meterRegistry) {
        this.redis = redis;
        this.props = props;
        this.meterRegistry = meterRegistry;
        script.setScriptSource(new ResourceScriptSource(new ClassPathResource("scripts/ai-rate-limit.lua")));
        script.setResultType(List.class);
        script.getSha1(); // 스크립트 파일 문제는 요청 시점이 아니라 기동 시점에 드러나도록 미리 읽는다
    }

    /**
     * @param email 로그인 사용자 식별자 (JWT에는 사용자 ID가 없다)
     * @throws AiRateLimitExceededException 한도 초과 (HTTP 429)
     * @throws GeneralException             Redis 장애로 한도를 확인할 수 없음 (HTTP 503)
     */
    public void acquire(String email) {
        List<?> result;
        try {
            result = execute(email);
        } catch (RuntimeException e) {
            throw unavailable(classify(e), e);
        }

        Decision decision;
        try {
            decision = Decision.from(result);
        } catch (RuntimeException e) {
            throw unavailable(RedisFailure.SCRIPT_ERROR, e);
        }
        if (decision.scope() != null) {
            meterRegistry.counter("ai.ratelimit.rejected", "scope", decision.scope().name()).increment();
            log.info("AI search rate limited: scope={}, retryAfterSeconds={}", decision.scope(), decision.retryAfterSeconds());
            throw new AiRateLimitExceededException(decision.scope(), decision.retryAfterSeconds());
        }
    }

    private List<?> execute(String email) {
        int utcOffsetSeconds = props.dailyResetZone().getRules().getOffset(Instant.now()).getTotalSeconds();
        String user = userKey(email);
        return redis.execute(script,
                List.of(USER_MINUTE_KEY + user, GLOBAL_MINUTE_KEY, USER_DAY_KEY + user, GLOBAL_DAY_KEY),
                String.valueOf(props.userPerMinute()), String.valueOf(props.globalPerMinute()),
                String.valueOf(props.userPerDay()), String.valueOf(props.globalPerDay()),
                String.valueOf(utcOffsetSeconds));
    }

    /**
     * Redis 키 조회·모니터링에 이메일이 드러나지 않도록 SHA-256 해시(16진수)를 사용한다.
     * 로그인 식별자와 같은 값을 써야 하므로 대소문자 변환 같은 정규화는 하지 않는다.
     */
    static String userKey(String email) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(email.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e); // 모든 JDK에 포함된 알고리즘
        }
    }

    private RedisFailure classify(RuntimeException e) {
        if (e instanceof RedisConnectionFailureException) {
            return RedisFailure.CONNECTION_FAILURE;
        }
        if (e instanceof QueryTimeoutException) {
            return RedisFailure.TIMEOUT;
        }
        // Redis가 명령 실행 오류로 응답한 경우 (Lua 오류, 키 타입 불일치 등)
        if (e instanceof RedisSystemException && e.getCause() instanceof RedisCommandExecutionException) {
            return RedisFailure.SCRIPT_ERROR;
        }
        return RedisFailure.UNKNOWN;
    }

    private GeneralException unavailable(RedisFailure failure, RuntimeException e) {
        meterRegistry.counter("ai.ratelimit.redis.failure", "failure", failure.name()).increment();
        log.error("AI search rate limiter unavailable: failure={}, exception={}", failure, e.toString());
        return new GeneralException(ErrorStatus._AI_SEARCH_UNAVAILABLE);
    }

    /** @param scope 허용이면 null */
    private record Decision(AiRateLimitScope scope, long retryAfterSeconds) {

        static Decision from(List<?> result) {
            if (result == null || result.size() != 3) {
                throw new IllegalStateException("Lua 스크립트 반환값이 올바르지 않습니다: " + result);
            }
            if ((Long) result.get(0) == 1L) {
                return new Decision(null, 0);
            }
            return new Decision(AiRateLimitScope.valueOf((String) result.get(1)), (Long) result.get(2));
        }
    }
}
