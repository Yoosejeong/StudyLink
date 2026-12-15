package com.studycrew.studyBoard.ai.ratelimit;

import com.studycrew.studyBoard.apiPayload.code.status.ErrorStatus;
import com.studycrew.studyBoard.apiPayload.exception.GeneralException;
import com.studycrew.studyBoard.support.RedisTestSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * 실제 Redis에서 Lua 스크립트를 실행해 한도 판정과 장애 분류를 검증한다.
 * 서버별 연결을 흉내 내기 위해 limiter마다 별도 ConnectionFactory를 사용한다.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AiSearchRateLimiterRedisIntegrationTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final int UNLIMITED = 100_000;

    @Container
    static final GenericContainer<?> redisContainer = RedisTestSupport.redisContainer();

    private final List<LettuceConnectionFactory> factories = new ArrayList<>();
    private StringRedisTemplate redis;

    @BeforeEach
    void setUp() {
        redis = template(Duration.ofSeconds(2));
        redis.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
    }

    @AfterEach
    void tearDown() {
        factories.forEach(LettuceConnectionFactory::destroy);
    }

    @Test
    void 사용자별_분당_한도를_초과하면_거절하고_다른_사용자는_통과한다() {
        AiSearchRateLimiter limiter = limiter(2, UNLIMITED, UNLIMITED, UNLIMITED);

        limiter.acquire("a@test.com");
        limiter.acquire("a@test.com");

        assertRejected(limiter, "a@test.com", AiRateLimitScope.USER_MINUTE);
        limiter.acquire("b@test.com");
    }

    @Test
    void 전체_분당_한도를_초과하면_어떤_사용자든_거절한다() {
        AiSearchRateLimiter limiter = limiter(UNLIMITED, UNLIMITED, 2, UNLIMITED);

        limiter.acquire("a@test.com");
        limiter.acquire("b@test.com");

        assertRejected(limiter, "c@test.com", AiRateLimitScope.GLOBAL_MINUTE);
    }

    @Test
    void 일일_한도는_사용자별과_전체를_각각_적용한다() {
        AiSearchRateLimiter limiter = limiter(UNLIMITED, 1, UNLIMITED, 2);

        limiter.acquire("a@test.com");
        assertRejected(limiter, "a@test.com", AiRateLimitScope.USER_DAY);

        limiter.acquire("b@test.com");
        assertRejected(limiter, "c@test.com", AiRateLimitScope.GLOBAL_DAY);
    }

    @Test
    void 사용자_한도로_거절된_요청은_전체_한도를_차감하지_않는다() {
        AiSearchRateLimiter limiter = limiter(1, UNLIMITED, UNLIMITED, UNLIMITED);

        limiter.acquire("a@test.com");
        assertRejected(limiter, "a@test.com", AiRateLimitScope.USER_MINUTE);
        assertRejected(limiter, "a@test.com", AiRateLimitScope.USER_MINUTE);

        assertThat(redis.opsForValue().get("rl:ai:global:day")).isEqualTo("1");
        assertThat(redis.opsForValue().get(userDay("a@test.com"))).isEqualTo("1");
    }

    @Test
    void 전체_한도로_거절된_요청은_사용자_한도를_차감하지_않는다() {
        AiSearchRateLimiter limiter = limiter(UNLIMITED, UNLIMITED, UNLIMITED, 1);

        limiter.acquire("a@test.com");
        assertRejected(limiter, "b@test.com", AiRateLimitScope.GLOBAL_DAY);

        assertThat(redis.hasKey(userMinute("b@test.com"))).isFalse();
        assertThat(redis.hasKey(userDay("b@test.com"))).isFalse();
    }

    @Test
    void 분당_초과의_Retry_After는_토큰_1개가_충전되는_시간이다() {
        AiSearchRateLimiter limiter = limiter(6, UNLIMITED, UNLIMITED, UNLIMITED);
        for (int i = 0; i < 6; i++) {
            limiter.acquire("a@test.com");
        }

        assertThat(rejection(limiter, "a@test.com").getRetryAfterSeconds()).isBetween(9L, 10L);
    }

    @Test
    void 일일_초과의_Retry_After는_초기화_시각까지_남은_시간이다() {
        AiSearchRateLimiter limiter = limiter(UNLIMITED, 1, UNLIMITED, UNLIMITED);
        limiter.acquire("a@test.com");

        long expected = Duration.between(Instant.now(),
                LocalDate.now(SEOUL).plusDays(1).atStartOfDay(SEOUL).toInstant()).toSeconds();

        assertThat(rejection(limiter, "a@test.com").getRetryAfterSeconds()).isCloseTo(expected, within(3L));
        assertThat(redis.getExpire(userDay("a@test.com"))).isCloseTo(expected, within(3L));
    }

    @Test
    void 여러_한도를_초과하면_가장_오래_기다려야_하는_한도를_반환한다() {
        AiSearchRateLimiter limiter = limiter(1, 1, UNLIMITED, UNLIMITED);
        limiter.acquire("a@test.com");

        assertThat(rejection(limiter, "a@test.com").getScope()).isEqualTo(AiRateLimitScope.USER_DAY);
    }

    @Test
    void 토큰이_충전되면_다시_통과한다() throws InterruptedException {
        AiSearchRateLimiter limiter = limiter(60, UNLIMITED, UNLIMITED, UNLIMITED);
        for (int i = 0; i < 60; i++) {
            limiter.acquire("a@test.com");
        }
        assertRejected(limiter, "a@test.com", AiRateLimitScope.USER_MINUTE);

        Thread.sleep(1_100);

        limiter.acquire("a@test.com");
    }

    @Test
    void 모든_키에_만료_시간이_설정된다() {
        limiter(5, 5, 5, 5).acquire("a@test.com");

        assertThat(List.of(userMinute("a@test.com"), "rl:ai:global:minute",
                userDay("a@test.com"), "rl:ai:global:day"))
                .allSatisfy(key -> assertThat(redis.getExpire(key)).isPositive());
    }

    @Test
    void 사용자_키에는_이메일_원문_대신_SHA_256_해시를_사용한다() {
        limiter(5, 5, 5, 5).acquire("a@test.com");

        assertThat(redis.keys("rl:ai:user:*"))
                .containsExactlyInAnyOrder(userMinute("a@test.com"), userDay("a@test.com"))
                .noneMatch(key -> key.contains("a@test.com"));
        assertThat(AiSearchRateLimiter.userKey("a@test.com")).hasSize(64).matches("[0-9a-f]+");
    }

    @Test
    void Redis_재시작으로_스크립트_캐시가_비어도_동작한다() {
        AiSearchRateLimiter limiter = limiter(5, 5, 5, 5);
        limiter.acquire("a@test.com");

        redis.execute((RedisCallback<Void>) connection -> {
            connection.scriptingCommands().scriptFlush();
            return null;
        });

        limiter.acquire("a@test.com");
    }

    @Test
    void 여러_클라이언트가_동시에_요청해도_사용자별_분당_한도를_정확히_적용한다() throws Exception {
        assertThat(concurrentlyAllowed(props(10, UNLIMITED, UNLIMITED, UNLIMITED), i -> "same@test.com")).isEqualTo(10);
    }

    @Test
    void 여러_클라이언트가_동시에_요청해도_전체_분당_한도를_정확히_적용한다() throws Exception {
        assertThat(concurrentlyAllowed(props(UNLIMITED, UNLIMITED, 10, UNLIMITED), i -> "user" + i + "@test.com"))
                .isEqualTo(10);
        assertThat(redis.opsForValue().get("rl:ai:global:day")).isEqualTo("10");
    }

    @Test
    void 여러_클라이언트가_동시에_요청해도_사용자별_일일_한도를_정확히_적용한다() throws Exception {
        assertThat(concurrentlyAllowed(props(UNLIMITED, 7, UNLIMITED, UNLIMITED), i -> "same@test.com")).isEqualTo(7);
        assertThat(redis.opsForValue().get(userDay("same@test.com"))).isEqualTo("7");
    }

    @Test
    void 여러_클라이언트가_동시에_요청해도_전체_일일_한도를_정확히_적용한다() throws Exception {
        assertThat(concurrentlyAllowed(props(UNLIMITED, UNLIMITED, UNLIMITED, 9), i -> "user" + i + "@test.com"))
                .isEqualTo(9);
        assertThat(redis.opsForValue().get("rl:ai:global:day")).isEqualTo("9");
    }

    @Test
    void 연결_실패는_CONNECTION_FAILURE로_기록하고_거절한다(CapturedOutput output) throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        LettuceConnectionFactory factory = RedisTestSupport.connectionFactory("localhost", closedPort, Duration.ofMillis(300));
        factories.add(factory);

        assertUnavailable(limiter(new StringRedisTemplate(factory), 5, 5, 5, 5));

        assertThat(output).contains("failure=CONNECTION_FAILURE");
    }

    @Test
    void 응답_지연은_TIMEOUT으로_기록하고_빠르게_거절한다(CapturedOutput output) {
        AiSearchRateLimiter limiter = limiter(template(Duration.ofMillis(300)), 5, 5, 5, 5);
        limiter.acquire("a@test.com");

        long start = System.currentTimeMillis();
        RedisTestSupport.pause(redisContainer);
        try {
            assertUnavailable(limiter);
        } finally {
            RedisTestSupport.unpause(redisContainer);
        }

        assertThat(System.currentTimeMillis() - start).isLessThan(2_000);
        assertThat(output).contains("failure=TIMEOUT");
    }

    @Test
    void Lua_실행_오류는_SCRIPT_ERROR로_기록하고_어떤_한도도_차감하지_않는다(CapturedOutput output) {
        redis.opsForHash().put(userDay("a@test.com"), "wrong", "type"); // GET이 WRONGTYPE으로 실패

        assertUnavailable(limiter(5, 5, 5, 5));

        assertThat(output).contains("failure=SCRIPT_ERROR");
        assertThat(redis.hasKey("rl:ai:global:day")).isFalse();
        assertThat(redis.hasKey("rl:ai:global:minute")).isFalse();
    }

    private static String userMinute(String email) {
        return AiSearchRateLimiter.USER_MINUTE_KEY + AiSearchRateLimiter.userKey(email);
    }

    private static String userDay(String email) {
        return AiSearchRateLimiter.USER_DAY_KEY + AiSearchRateLimiter.userKey(email);
    }

    /** 서버 3대가 요청 60건을 동시에 처리했을 때 통과한 건수를 반환한다. */
    private int concurrentlyAllowed(AiRateLimitProperties props, IntFunction<String> emailOfRequest) throws Exception {
        List<AiSearchRateLimiter> limiters = List.of(
                new AiSearchRateLimiter(template(Duration.ofSeconds(2)), props, new SimpleMeterRegistry()),
                new AiSearchRateLimiter(template(Duration.ofSeconds(2)), props, new SimpleMeterRegistry()),
                new AiSearchRateLimiter(template(Duration.ofSeconds(2)), props, new SimpleMeterRegistry()));

        int requests = 60;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(requests)) {
            for (int i = 0; i < requests; i++) {
                AiSearchRateLimiter limiter = limiters.get(i % limiters.size());
                String email = emailOfRequest.apply(i);
                results.add(executor.submit((Callable<Boolean>) () -> {
                    start.await();
                    try {
                        limiter.acquire(email);
                        return true;
                    } catch (AiRateLimitExceededException e) {
                        return false;
                    }
                }));
            }
            start.countDown();

            int allowed = 0;
            for (Future<Boolean> result : results) {
                allowed += result.get() ? 1 : 0;
            }
            return allowed;
        }
    }

    private AiSearchRateLimiter limiter(int userPerMinute, int userPerDay, int globalPerMinute, int globalPerDay) {
        return limiter(redis, userPerMinute, userPerDay, globalPerMinute, globalPerDay);
    }

    private AiSearchRateLimiter limiter(StringRedisTemplate template, int userPerMinute, int userPerDay,
                                        int globalPerMinute, int globalPerDay) {
        return new AiSearchRateLimiter(template, props(userPerMinute, userPerDay, globalPerMinute, globalPerDay),
                new SimpleMeterRegistry());
    }

    private AiRateLimitProperties props(int userPerMinute, int userPerDay, int globalPerMinute, int globalPerDay) {
        return new AiRateLimitProperties(userPerMinute, userPerDay, globalPerMinute, globalPerDay, SEOUL,
                Duration.ofMillis(300), Duration.ofMillis(500));
    }

    private StringRedisTemplate template(Duration commandTimeout) {
        LettuceConnectionFactory factory = RedisTestSupport.connectionFactory(redisContainer.getHost(),
                redisContainer.getMappedPort(RedisTestSupport.REDIS_PORT), commandTimeout);
        factories.add(factory);
        return new StringRedisTemplate(factory);
    }

    private void assertRejected(AiSearchRateLimiter limiter, String email, AiRateLimitScope scope) {
        assertThat(rejection(limiter, email).getScope()).isEqualTo(scope);
    }

    private AiRateLimitExceededException rejection(AiSearchRateLimiter limiter, String email) {
        try {
            limiter.acquire(email);
        } catch (AiRateLimitExceededException e) {
            return e;
        }
        throw new AssertionError("한도 초과로 거절되어야 합니다");
    }

    private void assertUnavailable(AiSearchRateLimiter limiter) {
        assertThatThrownBy(() -> limiter.acquire("a@test.com"))
                .isExactlyInstanceOf(GeneralException.class)
                .satisfies(e -> assertThat(((GeneralException) e).getCode()).isEqualTo(ErrorStatus._AI_SEARCH_UNAVAILABLE));
    }
}
