package com.studycrew.studyBoard.ai.ratelimit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class AiRateLimitConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RedisAutoConfiguration.class))
            .withUserConfiguration(AiRateLimitConfig.class);

    @Test
    void 설정이_없어도_임시_기본값으로_기동한다() {
        runner.run(context -> assertThat(context.getBean(AiRateLimitProperties.class)).isEqualTo(
                new AiRateLimitProperties(3, 20, 5, 250, ZoneId.of("America/Los_Angeles"),
                        Duration.ofMillis(300), Duration.ofMillis(500))));
    }

    @Test
    void 한도는_설정으로_변경할_수_있고_0_이하는_기동을_막는다() {
        runner.withPropertyValues("app.ai.rate-limit.user-per-minute=7")
                .run(context -> assertThat(context.getBean(AiRateLimitProperties.class).userPerMinute()).isEqualTo(7));
        runner.withPropertyValues("app.ai.rate-limit.user-per-minute=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void 전용_연결만_빠른_타임아웃을_쓰고_기존_연결은_기본값을_유지한다() {
        runner.run(context -> {
            assertThat(commandTimeout(limiterClient(context))).isEqualTo(Duration.ofMillis(300));
            assertThat(connectTimeout(limiterClient(context))).isEqualTo(Duration.ofMillis(500));
            assertThat(commandTimeout(sharedClient(context))).isEqualTo(Duration.ofSeconds(60));
            assertThat(connectTimeout(sharedClient(context))).isEqualTo(Duration.ofSeconds(10));
        });
    }

    @Test
    void 전용_연결의_타임아웃은_설정으로_변경할_수_있고_기존_연결에는_영향이_없다() {
        runner.withPropertyValues("app.ai.rate-limit.redis-command-timeout=1s", "app.ai.rate-limit.redis-connect-timeout=2s")
                .run(context -> {
                    assertThat(commandTimeout(limiterClient(context))).isEqualTo(Duration.ofSeconds(1));
                    assertThat(connectTimeout(limiterClient(context))).isEqualTo(Duration.ofSeconds(2));
                    assertThat(commandTimeout(sharedClient(context))).isEqualTo(Duration.ofSeconds(60));
                });
    }

    @Test
    void 타임아웃을_0으로_설정하면_기동을_막는다() {
        runner.withPropertyValues("app.ai.rate-limit.redis-command-timeout=0ms")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void 공통_타임아웃을_설정해도_전용_연결은_자기_타임아웃을_유지한다() {
        runner.withPropertyValues("spring.data.redis.timeout=5s", "spring.data.redis.connect-timeout=6s")
                .run(context -> {
                    assertThat(commandTimeout(sharedClient(context))).isEqualTo(Duration.ofSeconds(5));
                    assertThat(commandTimeout(limiterClient(context))).isEqualTo(Duration.ofMillis(300));
                    assertThat(connectTimeout(limiterClient(context))).isEqualTo(Duration.ofMillis(500));
                });
    }

    @Test
    void 일반_주입은_자동_구성된_기존_빈만_받는다() {
        runner.run(context -> {
            assertThat(context.getBean(LettuceConnectionFactory.class)).isSameAs(context.getBean("redisConnectionFactory"));
            assertThat(context.getBean(StringRedisTemplate.class)).isSameAs(context.getBean("stringRedisTemplate"));
            assertThat(context.getBean("aiRateLimitRedisTemplate", StringRedisTemplate.class).getConnectionFactory())
                    .isSameAs(context.getBean("aiRateLimitRedisConnectionFactory"));
        });
    }

    @Test
    void 기존_접속_정보를_전용_연결에_동일하게_적용한다() {
        runner.withPropertyValues("spring.data.redis.host=redis.internal", "spring.data.redis.port=6380",
                        "spring.data.redis.database=3", "spring.data.redis.username=app",
                        "spring.data.redis.password=secret", "spring.data.redis.client-name=studylink",
                        "spring.data.redis.ssl.enabled=true")
                .run(context -> {
                    assertSameConnectionInfo(context);
                    assertThat(limiterFactory(context).getHostName()).isEqualTo("redis.internal");
                    assertThat(limiterFactory(context).getDatabase()).isEqualTo(3);
                    assertThat(limiterFactory(context).isUseSsl()).isTrue();
                    assertThat(limiterClient(context).getClientName()).contains("studylink");
                });
    }

    @Test
    void URL로_지정한_접속_정보도_전용_연결에_동일하게_적용한다() {
        runner.withPropertyValues("spring.data.redis.url=rediss://app:secret@redis.internal:6380/2")
                .run(context -> {
                    assertSameConnectionInfo(context);
                    assertThat(limiterFactory(context).getHostName()).isEqualTo("redis.internal");
                    assertThat(limiterFactory(context).isUseSsl()).isTrue();
                });
    }

    @Test
    void 이벤트_루프를_기존_연결과_공유한다() {
        runner.run(context -> assertThat(limiterClient(context).getClientResources())
                .isEqualTo(sharedClient(context).getClientResources()).isPresent());
    }

    private void assertSameConnectionInfo(ApplicationContext context) {
        LettuceConnectionFactory shared = context.getBean("redisConnectionFactory", LettuceConnectionFactory.class);
        LettuceConnectionFactory limiter = limiterFactory(context);

        assertThat(limiter.getStandaloneConfiguration()).isEqualTo(shared.getStandaloneConfiguration());
        assertThat(limiter.isUseSsl()).isEqualTo(shared.isUseSsl());
        assertThat(limiter.getClientConfiguration().getVerifyMode()).isEqualTo(shared.getClientConfiguration().getVerifyMode());
        assertThat(limiter.isStartTls()).isEqualTo(shared.isStartTls());
    }

    private LettuceConnectionFactory limiterFactory(ApplicationContext context) {
        return context.getBean("aiRateLimitRedisConnectionFactory", LettuceConnectionFactory.class);
    }

    private LettuceClientConfiguration limiterClient(ApplicationContext context) {
        return limiterFactory(context).getClientConfiguration();
    }

    private LettuceClientConfiguration sharedClient(ApplicationContext context) {
        return context.getBean("redisConnectionFactory", LettuceConnectionFactory.class).getClientConfiguration();
    }

    private Duration commandTimeout(LettuceClientConfiguration client) {
        return client.getCommandTimeout();
    }

    private Duration connectTimeout(LettuceClientConfiguration client) {
        return client.getClientOptions().orElseThrow().getSocketOptions().getConnectTimeout();
    }
}
