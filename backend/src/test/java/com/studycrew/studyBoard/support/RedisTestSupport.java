package com.studycrew.studyBoard.support;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;

/** 로컬 Redis 데이터를 건드리지 않도록 테스트 전용 컨테이너를 사용한다. */
public final class RedisTestSupport {

    public static final int REDIS_PORT = 6379;

    private RedisTestSupport() {}

    public static GenericContainer<?> redisContainer() {
        return new GenericContainer<>("redis:8.2-alpine").withExposedPorts(REDIS_PORT);
    }

    public static LettuceConnectionFactory connectionFactory(String host, int port, Duration commandTimeout) {
        LettuceClientConfiguration client = LettuceClientConfiguration.builder()
                .commandTimeout(commandTimeout)
                .clientOptions(ClientOptions.builder()
                        .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(500)).build())
                        .build())
                .build();
        LettuceConnectionFactory factory =
                new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port), client);
        factory.afterPropertiesSet();
        return factory;
    }

    /** 프로세스를 멈춰 연결은 유지된 채 응답만 오지 않는 장애를 만든다. */
    public static void pause(GenericContainer<?> redis) {
        redis.getDockerClient().pauseContainerCmd(redis.getContainerId()).exec();
    }

    public static void unpause(GenericContainer<?> redis) {
        redis.getDockerClient().unpauseContainerCmd(redis.getContainerId()).exec();
    }
}
