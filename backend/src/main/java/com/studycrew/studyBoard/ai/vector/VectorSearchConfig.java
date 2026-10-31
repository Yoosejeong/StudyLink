package com.studycrew.studyBoard.ai.vector;

import com.google.genai.Client;
import com.studycrew.studyBoard.ai.GeminiHttp;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.google.genai.GoogleGenAiEmbeddingConnectionDetails;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingModel;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring AI의 Gemini Embedding 자동 설정은 API 키가 없는 환경(운영, 테스트)에서 앱 시작을 실패시키므로
 * StudyBoardApplication에서 제외하고, Vector 검색을 켠 환경(local)에서만 직접 생성한다.
 */
@Configuration
@ConditionalOnProperty(prefix = "app.vector", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(VectorSearchProps.class)
@EnableScheduling   // Qdrant 동기화 outbox 처리 (VectorSyncScheduler)
public class VectorSearchConfig {

    @Bean(destroyMethod = "close")
    public QdrantClient qdrantClient(VectorSearchProps props) {
        return new QdrantClient(
                QdrantGrpcClient.newBuilder(props.qdrantHost(), props.qdrantGrpcPort(), false).build());
    }

    @Bean
    public EmbeddingModel geminiEmbeddingModel(VectorSearchProps props,
                                               @Value("${app.vector.embedding-timeout-ms:3000}") int timeoutMs,
                                               @Value("${app.ai.gemini.base-url:}") String baseUrl) {
        Client client = Client.builder()
                .apiKey(props.geminiApiKey())
                .httpOptions(GeminiHttp.options(timeoutMs, baseUrl))
                .build();
        GoogleGenAiEmbeddingConnectionDetails connection = GoogleGenAiEmbeddingConnectionDetails.builder()
                .apiKey(props.geminiApiKey())
                .genAiClient(client)
                .build();
        GoogleGenAiTextEmbeddingOptions options = GoogleGenAiTextEmbeddingOptions.builder()
                .model(props.embeddingModel())
                .dimensions(props.dimensions())
                .build();
        // 검색 질문 임베딩이 실패하면 Hybrid가 FULLTEXT로 바로 대체하도록 재시도하지 않는다.
        // 문서 임베딩(Qdrant 동기화)은 outbox가 백오프로 재시도하므로 여기서 중복 재시도하지 않는다
        RetryTemplate retryTemplate = RetryTemplate.builder().maxAttempts(1).build();
        return new GoogleGenAiTextEmbeddingModel(connection, options, retryTemplate);
    }
}
