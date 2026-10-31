package com.studycrew.studyBoard.ai;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.genai.Client;
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiConnectionProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;

/**
 * Gemini Chat의 요청별 timeout과 재시도 설정.
 * Spring AI 자동 설정의 Client·RetryTemplate은 @ConditionalOnMissingBean이라 여기서 등록한 빈이 대신 사용된다.
 * Client 생성 분기(API 키 / Vertex AI)는 GoogleGenAiChatAutoConfiguration과 같고 HTTP 옵션만 추가한다.
 */
@Configuration(proxyBeanMethods = false)
public class GeminiChatConfig {

    @Bean
    public Client googleGenAiClient(GoogleGenAiConnectionProperties connection,
                                    @Value("${app.ai.chat.timeout-ms:6000}") int timeoutMs,
                                    @Value("${app.ai.gemini.base-url:}") String baseUrl) throws IOException {
        Client.Builder builder = Client.builder().httpOptions(GeminiHttp.options(timeoutMs, baseUrl));
        if (StringUtils.hasText(connection.getApiKey())) {
            return builder.apiKey(connection.getApiKey()).build();
        }
        Assert.hasText(connection.getProjectId(), "Google GenAI project-id must be set!");
        Assert.hasText(connection.getLocation(), "Google GenAI location must be set!");
        builder.project(connection.getProjectId()).location(connection.getLocation()).vertexAI(true);
        if (connection.getCredentialsUri() != null) {
            try (InputStream in = connection.getCredentialsUri().getInputStream()) {
                builder.credentials(GoogleCredentials.fromStream(in));
            }
        }
        return builder.build();
    }

    // Spring AI Chat 재시도(기본 최대 10회)를 끈다. 실패 시 AiSearchService가 검증된 검색 결과로 대체한다
    @Bean
    public RetryTemplate retryTemplate() {
        return RetryTemplate.builder().maxAttempts(1).build();
    }
}
