package com.studycrew.studyBoard.ai.ratelimit;

import io.lettuce.core.ClientOptions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration.LettuceClientConfigurationBuilder;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration.LettuceSslClientConfigurationBuilder;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Rate Limiter는 Redis 장애 시 빠르게 실패해야 하지만 인증(RefreshService)의 타임아웃은 바꾸면 안 되므로 연결을 분리한다.
 * defaultCandidate=false 빈은 자동 구성의 조건과 일반 주입 대상에서 제외되어, 기존 Redis 빈은 그대로 자동 구성된다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiRateLimitProperties.class)
public class AiRateLimitConfig {

    @Bean(defaultCandidate = false)
    public LettuceConnectionFactory aiRateLimitRedisConnectionFactory(LettuceConnectionFactory shared,
                                                                      AiRateLimitProperties props) {
        return new LettuceConnectionFactory(shared.getStandaloneConfiguration(),
                clientConfiguration(shared.getClientConfiguration(), props));
    }

    @Bean(defaultCandidate = false)
    public StringRedisTemplate aiRateLimitRedisTemplate(
            @Qualifier("aiRateLimitRedisConnectionFactory") LettuceConnectionFactory connectionFactory) {
        return new StringRedisTemplate(connectionFactory);
    }

    // 기존 연결의 설정(SSL, 클라이언트 옵션, 이벤트 루프 등)을 그대로 쓰고 타임아웃만 바꾼다
    private LettuceClientConfiguration clientConfiguration(LettuceClientConfiguration shared, AiRateLimitProperties props) {
        ClientOptions options = shared.getClientOptions().map(ClientOptions.class::cast).orElseGet(ClientOptions::create);
        LettuceClientConfigurationBuilder builder = LettuceClientConfiguration.builder()
                .commandTimeout(props.redisCommandTimeout())
                .clientOptions(options.mutate()
                        .socketOptions(options.getSocketOptions().mutate().connectTimeout(props.redisConnectTimeout()).build())
                        .build());
        shared.getClientResources().ifPresent(builder::clientResources);
        shared.getClientName().ifPresent(builder::clientName);
        if (shared.isUseSsl()) {
            LettuceSslClientConfigurationBuilder ssl = builder.useSsl().verifyPeer(shared.getVerifyMode());
            if (shared.isStartTls()) {
                ssl.startTls();
            }
        }
        return builder.build();
    }
}
