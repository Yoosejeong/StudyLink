package com.studycrew.studyBoard.ai.ratelimit;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.ZoneId;

/**
 * AI 검색 호출 한도. 기본값은 Gemini 무료 쿼터 기준이다 (Flash Lite 분당 15회·하루 500회, 요청 1건당 최악 Chat 3회).
 * 분당 5회 = 15 ÷ 3. 하루 250회는 보통 요청(Chat 2회) 기준이라 운영 전 150회 정도로 낮춰야 한다.
 * application.yml은 git에서 제외되어 배포 시 Secret으로 생성되므로, 설정이 없어도 기동되도록 기본값을 코드에 둔다.
 *
 * @param dailyResetZone 일일 한도가 초기화되는 시간대 (기본값은 Gemini 일일 쿼터 초기화 시간대)
 */
@Validated
@ConfigurationProperties(prefix = "app.ai.rate-limit")
public record AiRateLimitProperties(@DefaultValue("3") @Min(1) int userPerMinute,
                                    @DefaultValue("20") @Min(1) int userPerDay,
                                    @DefaultValue("5") @Min(1) int globalPerMinute,
                                    @DefaultValue("250") @Min(1) int globalPerDay,
                                    @DefaultValue("America/Los_Angeles") @NotNull ZoneId dailyResetZone,
                                    @DefaultValue("300ms") @NotNull @DurationMin(millis = 1) Duration redisCommandTimeout,
                                    @DefaultValue("500ms") @NotNull @DurationMin(millis = 1) Duration redisConnectTimeout) {
}
