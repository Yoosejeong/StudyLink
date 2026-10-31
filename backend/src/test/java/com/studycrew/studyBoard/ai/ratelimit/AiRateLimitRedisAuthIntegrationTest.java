package com.studycrew.studyBoard.ai.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 비밀번호와 DB 번호를 쓰는 실제 Redis에서 전용 연결이 기존 접속 정보로 동작하는지 검증한다.
 */
@Testcontainers
class AiRateLimitRedisAuthIntegrationTest {

    private static final String PASSWORD = "test-password";
    private static final int PORT = 6379;

    @Container
    static final GenericContainer<?> redisContainer = new GenericContainer<>("redis:8.2-alpine")
            .withCommand("redis-server", "--requirepass", PASSWORD)
            .withExposedPorts(PORT);

    @Test
    void 전용_연결이_기존_비밀번호와_DB_번호로_접속한다() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RedisAutoConfiguration.class))
                .withUserConfiguration(AiRateLimitConfig.class, AiSearchRateLimiter.class)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("spring.data.redis.host=" + redisContainer.getHost(),
                        "spring.data.redis.port=" + redisContainer.getMappedPort(PORT),
                        "spring.data.redis.password=" + PASSWORD,
                        "spring.data.redis.database=3")
                .run(context -> {
                    context.getBean(AiSearchRateLimiter.class).acquire("user@test.com");

                    assertThat(context.getBean(StringRedisTemplate.class).opsForValue().get("rl:ai:global:day"))
                            .isEqualTo("1");
                    assertThat(defaultDatabaseHasCounter()).isFalse();
                });
    }

    private boolean defaultDatabaseHasCounter() {
        RedisStandaloneConfiguration configuration =
                new RedisStandaloneConfiguration(redisContainer.getHost(), redisContainer.getMappedPort(PORT));
        configuration.setPassword(PASSWORD);
        LettuceConnectionFactory factory = new LettuceConnectionFactory(configuration);
        factory.afterPropertiesSet();
        try {
            return new StringRedisTemplate(factory).hasKey("rl:ai:global:day");
        } finally {
            factory.destroy();
        }
    }
}
