package com.studycrew.studyBoard.ai;

import com.google.genai.Client;
import com.studycrew.studyBoard.ai.AiSearchResponse.Recommendation;
import com.studycrew.studyBoard.ai.AiSearchResponse.Status;
import com.studycrew.studyBoard.ai.hybrid.HybridSearchResult;
import com.studycrew.studyBoard.ai.hybrid.StudyPostSemanticSearchService;
import com.studycrew.studyBoard.ai.ratelimit.AiSearchRateLimiter;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.support.FulltextIndexTestSupport;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 가짜 Gemini HTTP 서버로 실제 지연·오류를 재현해 Chat·Embedding의 요청별 timeout, 재시도 비활성화, 대체 검색을 검증한다.
 * 서버가 받은 요청 수로 SDK(RetryInterceptor)·Spring AI(RetryTemplate)·애플리케이션 재시도가 꺼졌는지 확인한다.
 * 실제 Gemini는 호출하지 않으며, MySQL은 별도 스키마를 사용한다 (Qdrant는 임베딩 단계에서 실패하므로 필요 없음).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_timeout_test?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.vector.enabled=true",
        "app.vector.sync.scheduler-enabled=false",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=study_posts_timeout_test",
        "app.vector.dimensions=768",
        "app.vector.embedding-model=gemini-embedding-001",
        "app.vector.gemini-api-key=test-key",
        "app.ai.chat.timeout-ms=" + GeminiTimeoutHttpIntegrationTest.CHAT_TIMEOUT_MS,
        "app.vector.embedding-timeout-ms=" + GeminiTimeoutHttpIntegrationTest.EMBEDDING_TIMEOUT_MS
})
@ExtendWith(OutputCaptureExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GeminiTimeoutHttpIntegrationTest {

    static final int CHAT_TIMEOUT_MS = 1000;
    static final int EMBEDDING_TIMEOUT_MS = 500;
    private static final long SERVER_DELAY_MS = 3000;

    private static final long JAVA = 1;
    private static final long JAVASCRIPT = 2;

    private static final FakeGemini GEMINI = new FakeGemini();

    @Autowired AiSearchService aiSearchService;
    @MockitoSpyBean StudyPostSemanticSearchService searchService;
    @MockitoBean AiSearchRateLimiter aiSearchRateLimiter;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ApplicationContext context;

    @DynamicPropertySource
    static void geminiBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("app.ai.gemini.base-url", GEMINI::baseUrl);
    }

    @BeforeAll
    void setUpData() {
        FulltextIndexTestSupport.createTitleContentIndex(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO users (id, email, password, username, nickname, role, created_at, updated_at)
                VALUES (1, 'timeout@test.com', 'pw', 'tester', '타임아웃', 'ROLE_USER', NOW(), NOW())
                """);
        insertPost(JAVA, "Java 백엔드 스터디", "자바로 서버를 만듭니다.");
        insertPost(JAVASCRIPT, "JavaScript 입문 스터디", "자바스크립트 기초 문법을 공부합니다.");
    }

    @BeforeEach
    void reset() {
        GEMINI.reset();
        clearInvocations(searchService);
    }

    @AfterAll
    void stopServer() {
        GEMINI.stop();
    }

    @Test
    void Chat은_직접_등록한_Client와_재시도_1회_RetryTemplate을_사용한다() {
        assertThat(context.getBeansOfType(Client.class)).containsOnlyKeys("googleGenAiClient");
        assertThat(context.getBeansOfType(RetryTemplate.class)).containsOnlyKeys("retryTemplate");
    }

    @Test
    void 검색_질문_임베딩이_지연되면_한_번만_요청하고_timeout_후_FULLTEXT와_기술_조건으로_대체한다(CapturedOutput output) {
        GEMINI.embedding = Step.DELAY;

        long start = System.currentTimeMillis();
        List<Long> ids = searchService.searchWithCondition("Java 스터디 찾아줘", "Java", StudyStatus.RECRUITING, 5)
                .results().stream().map(HybridSearchResult::studyPostId).toList();
        long elapsed = System.currentTimeMillis() - start;

        assertThat(ids).containsExactly(JAVA);   // FULLTEXT "Java"는 JavaScript 글도 찾지만 기술 조건으로 제외
        assertThat(GEMINI.embeddingRequests.get()).isEqualTo(1);
        assertThat(elapsed).isLessThan(EMBEDDING_TIMEOUT_MS + 1500);
        assertThat(output).contains("vectorFallback=TIMEOUT");
    }

    @Test
    void 임베딩이_503이면_SDK와_애플리케이션_재시도_없이_한_번만_요청한다(CapturedOutput output) {
        GEMINI.embedding = Step.UNAVAILABLE;

        long start = System.currentTimeMillis();
        searchService.searchWithCondition("Java 스터디 찾아줘", "Java", StudyStatus.RECRUITING, 5);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(GEMINI.embeddingRequests.get()).isEqualTo(1);
        // SDK가 503 뒤 재시도 대기(0~2초)를 하면 timeout으로 바뀌므로 오류 응답이 즉시 반환되는지 함께 확인
        assertThat(elapsed).isLessThan(EMBEDDING_TIMEOUT_MS);
        assertThat(output).contains("vectorFallback=ERROR");
    }

    @Test
    void Chat_1차_요청이_지연되면_한_번만_요청하고_timeout_후_대체_검색_결과를_반환한다(CapturedOutput output) {
        GEMINI.chat.add(Step.DELAY);
        GEMINI.embedding = Step.DELAY;

        long start = System.currentTimeMillis();
        AiSearchResponse response = aiSearchService.search("user@test.com", "Java 스터디 찾아줘");
        long elapsed = System.currentTimeMillis() - start;

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(ids(response)).containsExactly(JAVA);
        assertThat(GEMINI.chatRequests.get()).isEqualTo(1);
        assertThat(elapsed).isLessThan(CHAT_TIMEOUT_MS + EMBEDDING_TIMEOUT_MS + 2000);
        assertThat(output).contains("cause=GEMINI_TIMEOUT_BEFORE_TOOL");
    }

    @Test
    void Chat이_503이면_SDK와_Spring_AI_재시도_없이_한_번만_요청한다(CapturedOutput output) {
        GEMINI.chat.add(Step.UNAVAILABLE);
        GEMINI.embedding = Step.UNAVAILABLE;

        aiSearchService.search("user@test.com", "Java 스터디 찾아줘");

        assertThat(GEMINI.chatRequests.get()).isEqualTo(1);
        assertThat(output).contains("cause=GEMINI_CALL_FAILED_BEFORE_TOOL").doesNotContain("cause=GEMINI_TIMEOUT");
    }

    @Test
    void Chat과_임베딩이_모두_실패하고_기술_조건이_없으면_결과_없음이_아니라_검색_불가로_응답한다(CapturedOutput output) {
        GEMINI.chat.add(Step.UNAVAILABLE);
        GEMINI.embedding = Step.UNAVAILABLE;

        // 기술 조건이 없어 FULLTEXT 키워드도 없다. 예전에는 "조건에 맞는 스터디가 없다"고 안내했다 (#70)
        AiSearchResponse response = aiSearchService.search("user@test.com", "코딩테스트 같이 준비할 사람");

        assertThat(response.status()).isEqualTo(Status.SEARCH_UNAVAILABLE);
        assertThat(response.recommendations()).isEmpty();
        assertThat(output).contains("cause=GEMINI_CALL_FAILED_BEFORE_TOOL").contains("source=UNAVAILABLE");
    }

    @Test
    void Chat과_임베딩이_모두_실패해도_기술_조건이_있으면_FULLTEXT로_찾은_결과를_반환한다() {
        GEMINI.chat.add(Step.UNAVAILABLE);
        GEMINI.embedding = Step.UNAVAILABLE;

        // 기술 조건이 있으면 질문 전체를 FULLTEXT 키워드로 써서 검색할 수 있으므로 검색 불가가 아니다
        AiSearchResponse response = aiSearchService.search("user@test.com", "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(ids(response)).containsExactly(JAVA);
    }

    @Test
    void Tool_호출_후_Chat_2차_요청이_지연되면_다시_검색하지_않고_검증된_후보를_반환한다(CapturedOutput output) {
        GEMINI.chat.add(Step.CALL_SEARCH_TOOL);
        GEMINI.chat.add(Step.DELAY);
        GEMINI.embedding = Step.DELAY;

        AiSearchResponse response = aiSearchService.search("user@test.com", "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(ids(response)).containsExactly(JAVA);
        assertThat(GEMINI.chatRequests.get()).isEqualTo(2);
        // Tool 안에서 한 번만 검색하고, Chat 실패 후 대체 검색을 다시 하지 않는다
        verify(searchService, times(1)).searchWithCondition(anyString(), any(), any(), anyInt());
        assertThat(output).contains("AI searchStudies completed").contains("cause=GEMINI_TIMEOUT_AFTER_TOOL");
    }

    private List<Long> ids(AiSearchResponse response) {
        return response.recommendations().stream().map(Recommendation::studyPostId).toList();
    }

    private void insertPost(long id, String title, String content) {
        LocalDateTime createdAt = LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(id);
        jdbcTemplate.update("""
                INSERT INTO study_posts (id, user_id, title, content, max_people, accepted_people,
                                         study_status, deleted, category, created_at, updated_at)
                VALUES (?, 1, ?, ?, 5, 0, 'RECRUITING', false, 'BACKEND', ?, ?)
                """, id, title, content, createdAt, createdAt);
    }

    enum Step { DELAY, UNAVAILABLE, CALL_SEARCH_TOOL }

    /** generateContent(Chat)와 embedContent(Embedding) 요청을 받아 시나리오대로 응답하는 가짜 Gemini 서버 */
    static class FakeGemini {
        private final HttpServer server;
        final Deque<Step> chat = new ArrayDeque<>();
        volatile Step embedding = Step.DELAY;
        final AtomicInteger chatRequests = new AtomicInteger();
        final AtomicInteger embeddingRequests = new AtomicInteger();

        FakeGemini() {
            try {
                server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/", this::handle);
            server.start();
        }

        String baseUrl() {
            return "http://localhost:" + server.getAddress().getPort() + "/";
        }

        synchronized void reset() {
            chat.clear();
            embedding = Step.DELAY;
            chatRequests.set(0);
            embeddingRequests.set(0);
        }

        void stop() {
            server.stop(0);
        }

        private void handle(HttpExchange exchange) throws IOException {
            exchange.getRequestBody().readAllBytes();
            String path = exchange.getRequestURI().getPath();
            Step step;
            if (path.contains("generateContent")) {
                chatRequests.incrementAndGet();
                synchronized (this) {
                    step = chat.isEmpty() ? Step.UNAVAILABLE : chat.poll();
                }
            } else if (path.contains("mbed")) {
                embeddingRequests.incrementAndGet();
                step = embedding;
            } else {
                respond(exchange, 404, "{}");
                return;
            }
            switch (step) {
                case DELAY -> {
                    sleep();
                    respond(exchange, 200, "{}");
                }
                case UNAVAILABLE -> respond(exchange, 503,
                        "{\"error\":{\"code\":503,\"message\":\"fake unavailable\",\"status\":\"UNAVAILABLE\"}}");
                case CALL_SEARCH_TOOL -> respond(exchange, 200, """
                        {"candidates":[{"content":{"role":"model","parts":[
                          {"functionCall":{"name":"searchStudies","args":{"keyword":"Java"}}}]},
                          "finishReason":"STOP","index":0}],
                         "modelVersion":"fake-gemini",
                         "usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":5,"totalTokenCount":15}}
                        """);
            }
        }

        private void sleep() {
            try {
                Thread.sleep(SERVER_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void respond(HttpExchange exchange, int status, String body) {
            try (exchange) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } catch (IOException e) {
                // 클라이언트가 timeout으로 연결을 끊은 경우
            }
        }
    }
}
