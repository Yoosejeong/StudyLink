package com.studycrew.studyBoard.ai;

import com.studycrew.studyBoard.ai.AiSearchResponse.Recommendation;
import com.studycrew.studyBoard.ai.AiSearchResponse.Status;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation.Pick;
import com.studycrew.studyBoard.ai.StudySearchTool.SearchResult;
import com.studycrew.studyBoard.ai.StudySearchTool.StudySummary;
import com.studycrew.studyBoard.ai.hybrid.KeywordEmbeddingModel;
import com.studycrew.studyBoard.ai.ratelimit.AiSearchRateLimiter;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.ai.vector.VectorSearchException;
import com.studycrew.studyBoard.enums.Category;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.support.FulltextIndexTestSupport;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

/**
 * AI 검색 전체 흐름을 실제 MySQL(별도 스키마)·Qdrant·Hybrid 검색·Tool로 검증한다.
 * Gemini Chat 대신 Tool을 직접 호출하는 가짜 추천기를, Gemini Embedding 대신 키워드 기반 가짜 임베딩을 사용한다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_ai_test?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=" + AiSearchIntegrationTest.COLLECTION,
        "app.vector.dimensions=" + AiSearchIntegrationTest.DIMENSIONS,
        "app.vector.embedding-model=test-model",
        "app.vector.gemini-api-key=test-key"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiSearchIntegrationTest {

    static final String COLLECTION = "study_posts_ai_test";
    private static final List<String> KEYWORDS = List.of("java", "react", "서버", "개발", "프로젝트", "rust", "스터디");
    static final int DIMENSIONS = 8;

    private static final long JAVA = 1;
    private static final long JAVASCRIPT = 2;
    private static final long REACT = 3;
    private static final long REACT_NATIVE = 4;
    private static final long SERVER_PROJECT = 5;
    private static final long JAVA_CLOSED = 6;
    private static final long JAVA_DELETED_LATER = 7;

    @MockitoBean AiSearchRateLimiter aiSearchRateLimiter;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired QdrantClient qdrantClient;
    @MockitoSpyBean StudyPostVectorService vectorService;
    @Autowired AiSearchService aiSearchService;
    @Autowired FakeRecommender recommender;

    @TestConfiguration
    static class FakeAiConfig {
        @Bean
        @Primary
        EmbeddingModel keywordEmbeddingModel() {
            return new KeywordEmbeddingModel(KEYWORDS);
        }

        @Bean
        @Primary
        FakeRecommender fakeRecommender(StudySearchTool tool) {
            return new FakeRecommender(tool);
        }
    }

    /** Gemini처럼 키워드를 정해 Tool을 호출하고, Tool 결과로 추천 목록을 만든다. */
    static class FakeRecommender implements StudyRecommender {
        private final StudySearchTool tool;
        String keyword;
        Function<SearchResult, List<Pick>> picker = result -> result.studies().stream()
                .map(study -> new Pick(study.studyPostId(), study.title() + " 추천")).toList();
        RuntimeException failure;
        final List<SearchResult> toolResults = new ArrayList<>();

        FakeRecommender(StudySearchTool tool) {
            this.tool = tool;
        }

        @Override
        public AiRecommendation recommend(AiSearchSession session) {
            if (failure != null) {
                throw failure;
            }
            SearchResult result = tool.searchStudies(keyword, new ToolContext(session.toolContext()));
            toolResults.add(result);
            return new AiRecommendation("추천 결과", picker.apply(result));
        }
    }

    @BeforeAll
    void setUp() throws Exception {
        assumeTrue(qdrantAvailable(), "로컬 Qdrant(localhost:6334)가 실행 중이 아니어서 건너뜁니다.");
        deleteCollectionIfExists();

        FulltextIndexTestSupport.createTitleContentIndex(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO users (id, email, password, username, nickname, role, created_at, updated_at)
                VALUES (1, 'ai@test.com', 'pw', 'tester', 'AI검색', 'ROLE_USER', NOW(), NOW())
                """);
        insertPost(JAVA, "Java 백엔드 스터디", "자바로 서버를 만듭니다.", StudyStatus.RECRUITING);
        insertPost(JAVASCRIPT, "JavaScript 입문 스터디", "자바스크립트 기초 문법을 공부합니다.", StudyStatus.RECRUITING);
        insertPost(REACT, "React 협업 프로젝트", "React로 웹 프로젝트를 진행합니다.", StudyStatus.RECRUITING);
        insertPost(REACT_NATIVE, "React Native 앱 프로젝트", "React Native로 모바일 앱을 만듭니다.", StudyStatus.RECRUITING);
        insertPost(SERVER_PROJECT, "백엔드 서버 개발 프로젝트", "API 서버를 함께 개발합니다.", StudyStatus.RECRUITING);
        insertPost(JAVA_CLOSED, "Java 심화 스터디", "마감된 자바 모집글입니다.", StudyStatus.CLOSED);
        insertPost(JAVA_DELETED_LATER, "Java 테스트 스터디", "곧 삭제될 자바 모집글입니다.", StudyStatus.RECRUITING);

        vectorService.indexAll();
        jdbcTemplate.update("UPDATE study_posts SET deleted = true WHERE id = ?", JAVA_DELETED_LATER);
    }

    @BeforeEach
    void resetRecommender() {
        recommender.failure = null;
        recommender.toolResults.clear();
        recommender.picker = result -> result.studies().stream()
                .map(study -> new Pick(study.studyPostId(), study.title() + " 추천")).toList();
    }

    @AfterAll
    void tearDown() throws Exception {
        if (qdrantAvailable()) {
            deleteCollectionIfExists();
        }
    }

    @Test
    void 일반_자연어_질문은_의미_검색_결과를_추천한다() {
        AiSearchResponse response = search("서버 개발 프로젝트 하고 싶어", "서버 개발");

        assertThat(response.status()).isEqualTo(Status.RECOMMENDED);
        assertThat(ids(response)).contains(SERVER_PROJECT);
    }

    @Test
    void 정확한_기술명은_해당_기술_글만_추천하고_DB의_제목을_사용한다() {
        AiSearchResponse response = search("React 프로젝트 하고 싶어", "React");

        assertThat(ids(response)).containsExactly(REACT);
        assertThat(response.recommendations().get(0).title()).isEqualTo("React 협업 프로젝트");
        assertThat(response.recommendations().get(0).reason()).isEqualTo("React 협업 프로젝트 추천");
    }

    @Test
    void Rust는_Gemini가_글을_지어내도_결과_없음이다() {
        recommender.picker = result -> List.of(new Pick(999L, "Rust 스터디를 추천합니다"));

        AiSearchResponse response = search("Rust 스터디 찾아줘", "Rust");

        assertThat(recommender.toolResults.get(0).status()).isEqualTo("NO_RESULT");
        assertThat(response.status()).isEqualTo(Status.NO_RESULT);
        assertThat(response.recommendations()).isEmpty();
    }

    @Test
    void Java와_JavaScript를_구분한다() {
        assertThat(ids(search("Java 스터디 찾아줘", "Java"))).containsExactly(JAVA);
        assertThat(ids(search("JavaScript 스터디 찾아줘", "JavaScript"))).containsExactly(JAVASCRIPT);
    }

    @Test
    void 모집_마감글과_삭제글은_Gemini에_전달하지도_추천하지도_않는다() {
        recommender.picker = result -> List.of(new Pick(JAVA_CLOSED, "마감글"), new Pick(JAVA_DELETED_LATER, "삭제글"),
                new Pick(JAVA, "자바"));

        AiSearchResponse response = search("Java 스터디 찾아줘", "Java");

        assertThat(recommender.toolResults.get(0).studies()).extracting(StudySummary::studyPostId)
                .doesNotContain(JAVA_CLOSED, JAVA_DELETED_LATER);
        assertThat(ids(response)).containsExactly(JAVA);
    }

    @Test
    void Gemini에는_추천에_필요한_최소_정보만_전달한다() {
        search("Java 스터디 찾아줘", "Java");

        StudySummary study = recommender.toolResults.get(0).studies().get(0);
        assertThat(study).isEqualTo(new StudySummary(JAVA, "Java 백엔드 스터디",
                Category.BACKEND, "자바로 서버를 만듭니다."));
    }

    @Test
    void 기술_조건이_불명확하면_추천하지_않고_조건_확인을_요청한다() {
        AiSearchResponse response = search("Java와 Kotlin 또는 React 스터디", "Java");

        assertThat(response.status()).isEqualTo(Status.NEEDS_CLARIFICATION);
        assertThat(response.recommendations()).isEmpty();
        assertThat(recommender.toolResults).isEmpty();
    }

    @Test
    void Qdrant_장애면_FULLTEXT로_대체하고_기술_조건과_모집_상태_검증을_유지한다() {
        doThrow(new VectorSearchException("Qdrant down")).when(vectorService).search(anyString(), anyInt(), any());

        AiSearchResponse response = search("Java 스터디 찾아줘", "Java");

        // FULLTEXT "Java"는 JavaScript 글도 찾지만 기술 조건으로 제외되고, 마감·삭제글도 제외된다
        assertThat(response.status()).isEqualTo(Status.RECOMMENDED);
        assertThat(ids(response)).containsExactly(JAVA);
    }

    @Test
    void Gemini_오류면_검증된_검색_결과만_추천_이유_없이_반환한다() {
        recommender.failure = new IllegalStateException("Gemini 503");

        AiSearchResponse response = search("Java 스터디 찾아줘", "Java");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(ids(response)).containsExactly(JAVA);
        assertThat(response.recommendations()).allSatisfy(r -> assertThat(r.reason()).isNull());
    }

    @Test
    void Gemini가_잘못된_ID를_섞어_반환하면_검증된_ID만_추천한다() {
        recommender.picker = result -> List.of(new Pick(999L, "없는 글"), new Pick(REACT_NATIVE, "후보 아님"),
                new Pick(REACT, "React 프로젝트"));

        AiSearchResponse response = search("React 프로젝트 하고 싶어", "React");

        assertThat(response.status()).isEqualTo(Status.RECOMMENDED);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(REACT);
    }

    private AiSearchResponse search(String message, String keyword) {
        recommender.keyword = keyword;
        return aiSearchService.search("user@test.com", message);
    }

    private List<Long> ids(AiSearchResponse response) {
        return response.recommendations().stream().map(Recommendation::studyPostId).toList();
    }

    private void insertPost(long id, String title, String content, StudyStatus status) {
        LocalDateTime createdAt = LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(id);
        jdbcTemplate.update("""
                INSERT INTO study_posts (id, user_id, title, content, max_people, accepted_people,
                                         study_status, deleted, category, created_at, updated_at)
                VALUES (?, 1, ?, ?, 5, 0, ?, false, 'BACKEND', ?, ?)
                """, id, title, content, status.name(), createdAt, createdAt);
    }

    private boolean qdrantAvailable() {
        try {
            qdrantClient.collectionExistsAsync(COLLECTION, Duration.ofSeconds(2)).get();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void deleteCollectionIfExists() throws Exception {
        if (qdrantClient.collectionExistsAsync(COLLECTION).get()) {
            qdrantClient.deleteCollectionAsync(COLLECTION).get();
        }
    }
}
