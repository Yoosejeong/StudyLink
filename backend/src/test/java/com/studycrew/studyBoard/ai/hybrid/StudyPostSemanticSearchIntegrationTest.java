package com.studycrew.studyBoard.ai.hybrid;

import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.ai.vector.VectorSearchResult;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.support.FulltextIndexTestSupport;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 실제 MySQL(별도 스키마)과 로컬 Qdrant에 키워드 기반 가짜 임베딩으로 색인한 뒤 Hybrid 검색 전체 흐름을 검증한다.
 * 로컬 Qdrant가 없으면 건너뛴다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_hybrid_test?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=" + StudyPostSemanticSearchIntegrationTest.COLLECTION,
        "app.vector.dimensions=" + StudyPostSemanticSearchIntegrationTest.DIMENSIONS,
        "app.vector.embedding-model=test-model",
        "app.vector.gemini-api-key=test-key"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StudyPostSemanticSearchIntegrationTest {

    static final String COLLECTION = "study_posts_hybrid_test";
    static final int DIMENSIONS = 6;
    private static final List<String> KEYWORDS = List.of("React", "Spring", "클라우드", "알고리즘", "프로젝트");

    private static final long REACT_PROJECT = 1;        // FULLTEXT·Vector 모두 상위
    private static final long REACT_ONLY = 2;           // "React"만
    private static final long PROJECT_ONLY = 3;         // "프로젝트"만 (FULLTEXT 키워드 미포함)
    private static final long REACT_CLOSED = 4;         // 모집 마감
    private static final long REACT_DELETED_LATER = 5;  // 색인 후 삭제 (Qdrant에 남은 벡터)
    private static final long UNRELATED = 6;

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired QdrantClient qdrantClient;
    @Autowired StudyPostVectorService vectorService;
    @Autowired StudyPostSemanticSearchService searchService;

    @TestConfiguration
    static class FakeEmbeddingConfig {
        @Bean
        @Primary
        EmbeddingModel keywordEmbeddingModel() {
            return new KeywordEmbeddingModel();
        }
    }

    @BeforeAll
    void setUp() throws Exception {
        assumeTrue(qdrantAvailable(), "로컬 Qdrant(localhost:6334)가 실행 중이 아니어서 건너뜁니다.");
        deleteCollectionIfExists();

        FulltextIndexTestSupport.createTitleContentIndex(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO users (id, email, password, username, nickname, role, created_at, updated_at)
                VALUES (1, 'hybrid@test.com', 'pw', 'tester', '하이브리드', 'ROLE_USER', NOW(), NOW())
                """);
        insertPost(REACT_PROJECT, "React 프로젝트 스터디", "React로 팀 프로젝트를 진행합니다.", StudyStatus.RECRUITING);
        insertPost(REACT_ONLY, "프론트엔드 입문", "React 기초를 공부합니다.", StudyStatus.RECRUITING);
        insertPost(PROJECT_ONLY, "사이드 프로젝트 모임", "주말마다 프로젝트를 만듭니다.", StudyStatus.RECRUITING);
        insertPost(REACT_CLOSED, "React 심화", "마감된 React 모집글입니다.", StudyStatus.CLOSED);
        insertPost(REACT_DELETED_LATER, "React 테스트", "곧 삭제될 React 모집글입니다.", StudyStatus.RECRUITING);
        insertPost(UNRELATED, "알고리즘 문제풀이", "백준 문제를 풉니다.", StudyStatus.RECRUITING);

        vectorService.indexAll();
        jdbcTemplate.update("UPDATE study_posts SET deleted = true WHERE id = ?", REACT_DELETED_LATER);
    }

    @AfterAll
    void tearDown() throws Exception {
        if (qdrantAvailable()) {
            deleteCollectionIfExists();
        }
    }

    @Test
    void Vector_순위로_반환하고_FULLTEXT_결과를_섞지_않는다() {
        List<HybridSearchResult> results = searchService.search("React 프로젝트 하고 싶어", "React", StudyStatus.RECRUITING, 5);

        assertThat(results).extracting(HybridSearchResult::studyPostId).doesNotHaveDuplicates();
        HybridSearchResult top = results.get(0);
        assertThat(top.studyPostId()).isEqualTo(REACT_PROJECT);
        assertThat(top.vectorRank()).isEqualTo(1);
        assertThat(results).allSatisfy(r -> assertThat(r.fulltextRank()).isNull());
    }

    @Test
    void FULLTEXT_키워드에_없는_글도_Vector_후보로_들어온다() {
        // 기술 조건이 없는 질문: FULLTEXT 키워드("입문")와 관계없이 Vector("프로젝트")가 1·3번을 찾는다
        List<HybridSearchResult> results = searchService.search("프로젝트 하고 싶어", "입문", StudyStatus.RECRUITING, 5);

        HybridSearchResult projectOnly = results.stream()
                .filter(r -> r.studyPostId() == PROJECT_ONLY).findFirst().orElseThrow();
        assertThat(projectOnly.fulltextRank()).isNull();
        assertThat(projectOnly.vectorRank()).isNotNull();
    }

    @Test
    void Qdrant에_벡터가_남아있어도_마감글과_삭제글은_MySQL_검증으로_제외된다() {
        List<HybridSearchResult> results = searchService.search("React 프로젝트 하고 싶어", "React", StudyStatus.RECRUITING, 5);

        assertThat(results).extracting(HybridSearchResult::studyPostId)
                .doesNotContain(REACT_CLOSED, REACT_DELETED_LATER);
    }

    @Test
    void Qdrant_조회_단계에서_모집_중인_글만_후보로_가져온다() {
        String query = "React 프로젝트 하고 싶어";
        List<Long> all = vectorService.search(query, 10).stream().map(VectorSearchResult::studyPostId).toList();
        List<Long> recruiting = vectorService.search(query, 10, StudyStatus.RECRUITING).stream()
                .map(VectorSearchResult::studyPostId).toList();

        // 마감 글은 Qdrant 단계에서 빠져 후보 자리를 차지하지 않는다 (#70)
        assertThat(all).contains(REACT_CLOSED);
        assertThat(recruiting).contains(REACT_PROJECT).doesNotContain(REACT_CLOSED);
        // 색인 후 MySQL에서만 삭제된 글은 payload가 모집 중이라 후보에 남지만, 서비스의 MySQL 재검증에서 빠진다
        assertThat(recruiting).contains(REACT_DELETED_LATER);
    }

    @Test
    void FULLTEXT_결과가_없으면_Vector_결과만으로_반환한다() {
        List<HybridSearchResult> results = searchService.search("React 프로젝트 하고 싶어", "없는키워드", StudyStatus.RECRUITING, 5);

        assertThat(results).isNotEmpty();
        assertThat(results).allSatisfy(r -> assertThat(r.fulltextRank()).isNull());
    }

    private void insertPost(long id, String title, String content, StudyStatus status) {
        LocalDateTime createdAt = LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(id);
        jdbcTemplate.update("""
                INSERT INTO study_posts (id, user_id, title, content, max_people, accepted_people,
                                         study_status, deleted, category, created_at, updated_at)
                VALUES (?, 1, ?, ?, 5, 0, ?, false, 'FRONTEND', ?, ?)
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

    // 텍스트에 포함된 키워드 위치를 1로 채우는 가짜 임베딩 (마지막 차원은 0 벡터 방지용)
    static class KeywordEmbeddingModel implements EmbeddingModel {

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> embeddings = new ArrayList<>();
            List<String> texts = request.getInstructions();
            for (int i = 0; i < texts.size(); i++) {
                embeddings.add(new Embedding(vector(texts.get(i)), i));
            }
            return new EmbeddingResponse(embeddings);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        private float[] vector(String text) {
            float[] vector = new float[DIMENSIONS];
            IntStream.range(0, KEYWORDS.size()).filter(i -> text.contains(KEYWORDS.get(i))).forEach(i -> vector[i] = 1f);
            vector[DIMENSIONS - 1] = 0.1f;
            return vector;
        }
    }
}
