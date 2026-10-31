package com.studycrew.studyBoard.ai.hybrid;

import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService.HybridSearchOutcome;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Status;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import com.studycrew.studyBoard.support.FulltextIndexTestSupport;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Hybrid 검색의 기술 조건 검증을 실제 MySQL(별도 스키마)과 로컬 Qdrant로 확인한다.
 * 임베딩은 키워드 기반 가짜 모델을 사용하고, 로컬 Qdrant가 없으면 건너뛴다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_tech_test?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=" + StudyPostTechConditionIntegrationTest.COLLECTION,
        "app.vector.dimensions=" + StudyPostTechConditionIntegrationTest.DIMENSIONS,
        "app.vector.embedding-model=test-model",
        "app.vector.gemini-api-key=test-key"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StudyPostTechConditionIntegrationTest {

    static final String COLLECTION = "study_posts_tech_test";
    // 부분 문자열("java"가 "javascript"에도 포함)까지 그대로 반영되는 가짜 임베딩 어휘
    private static final List<String> KEYWORDS = List.of(
            "java", "react", "서버", "개발", "프로젝트", "kotlin", "docker", "elixir", "rust", "스터디");
    static final int DIMENSIONS = 11;

    private static final long JAVA = 1;
    private static final long JAVASCRIPT = 2;
    private static final long REACT = 3;
    private static final long REACT_NATIVE = 4;
    private static final long SERVER_PROJECT = 5;
    private static final long KOTLIN_IN_CONTENT_NO_TAG = 6;
    private static final long DOCKER_TAG_ONLY = 7;
    private static final long JAVA_CLOSED = 8;
    private static final long JAVA_DELETED_LATER = 9;
    private static final long ELIXIR = 10;

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired QdrantClient qdrantClient;
    @Autowired StudyPostVectorService vectorService;
    @Autowired StudyPostHybridSearchService hybridSearchService;
    @Autowired StudyPostRepository studyPostRepository;

    @TestConfiguration
    static class FakeEmbeddingConfig {
        @Bean
        @Primary
        EmbeddingModel keywordEmbeddingModel() {
            return new KeywordEmbeddingModel(KEYWORDS);
        }
    }

    @BeforeAll
    void setUp() throws Exception {
        assumeTrue(qdrantAvailable(), "로컬 Qdrant(localhost:6334)가 실행 중이 아니어서 건너뜁니다.");
        deleteCollectionIfExists();

        FulltextIndexTestSupport.createTitleContentIndex(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO users (id, email, password, username, nickname, role, created_at, updated_at)
                VALUES (1, 'tech@test.com', 'pw', 'tester', '기술조건', 'ROLE_USER', NOW(), NOW())
                """);
        insertPost(JAVA, "Java 백엔드 스터디", "자바로 서버를 만듭니다.", StudyStatus.RECRUITING);
        insertPost(JAVASCRIPT, "JavaScript 입문 스터디", "자바스크립트 기초 문법을 공부합니다.", StudyStatus.RECRUITING);
        insertPost(REACT, "React 협업 프로젝트", "React로 웹 프로젝트를 진행합니다.", StudyStatus.RECRUITING);
        insertPost(REACT_NATIVE, "React Native 앱 프로젝트", "React Native로 모바일 앱을 만듭니다.", StudyStatus.RECRUITING);
        insertPost(SERVER_PROJECT, "백엔드 서버 개발 프로젝트", "API 서버를 함께 개발합니다.", StudyStatus.RECRUITING);
        insertPost(KOTLIN_IN_CONTENT_NO_TAG, "모바일 비동기 스터디", "Kotlin 코루틴을 학습합니다.", StudyStatus.RECRUITING);
        insertPost(DOCKER_TAG_ONLY, "인프라 입문 스터디", "컨테이너 기초를 다룹니다.", StudyStatus.RECRUITING);
        insertPost(JAVA_CLOSED, "Java 심화 스터디", "마감된 자바 모집글입니다.", StudyStatus.CLOSED);
        insertPost(JAVA_DELETED_LATER, "Java 테스트 스터디", "곧 삭제될 자바 모집글입니다.", StudyStatus.RECRUITING);
        insertPost(ELIXIR, "Elixir로 웹 서버", "Phoenix 프레임워크 실습", StudyStatus.RECRUITING);

        jdbcTemplate.update("INSERT INTO tag (id, name) VALUES (1, 'Docker')");
        jdbcTemplate.update("""
                INSERT INTO study_post_tags (study_post_id, tag_id, created_at, updated_at) VALUES (?, 1, NOW(), NOW())
                """, DOCKER_TAG_ONLY);

        vectorService.indexAll();
        jdbcTemplate.update("UPDATE study_posts SET deleted = true WHERE id = ?", JAVA_DELETED_LATER);
    }

    @AfterAll
    void tearDown() throws Exception {
        if (qdrantAvailable()) {
            deleteCollectionIfExists();
        }
    }

    @Test
    void Rust_글이_없으면_무관한_글을_반환하지_않고_빈_목록이다() {
        HybridSearchOutcome outcome = search("Rust 스터디 찾아줘", "Rust");

        assertThat(outcome.condition().status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.results()).isEmpty();
    }

    @Test
    void FULLTEXT는_ngram_특성상_Java에_JavaScript도_매칭하지만_반대는_아니다() {
        assertThat(studyPostRepository.findFulltextIdsByRelevance("Java", StudyStatus.RECRUITING, 10))
                .contains(JAVA, JAVASCRIPT);
        assertThat(studyPostRepository.findFulltextIdsByRelevance("JavaScript", StudyStatus.RECRUITING, 10))
                .containsExactly(JAVASCRIPT);
    }

    @Test
    void Java와_JavaScript를_구분한다() {
        assertThat(ids(search("Java 스터디 찾아줘", "Java"))).containsExactly(JAVA);
        assertThat(ids(search("JavaScript 스터디 찾아줘", "JavaScript"))).containsExactly(JAVASCRIPT);
    }

    @Test
    void React는_React_글만_찾고_React_Native만_다루는_글은_제외한다() {
        assertThat(ids(search("React 프로젝트 하고 싶어", "React"))).containsExactly(REACT);
    }

    @Test
    void 기술_조건이_없는_질문은_기존_의미_검색을_유지한다() {
        HybridSearchOutcome outcome = search("서버 개발 프로젝트 하고 싶어", "서버 개발");

        assertThat(outcome.condition().status()).isEqualTo(Status.NONE);
        assertThat(ids(outcome)).contains(SERVER_PROJECT).hasSizeGreaterThan(1);
    }

    @Test
    void 태그가_없어도_본문의_기술로_검색된다() {
        assertThat(ids(search("Kotlin 공부하고 싶어", "Kotlin"))).containsExactly(KOTLIN_IN_CONTENT_NO_TAG);
    }

    @Test
    void 제목_본문에_없고_태그에만_있는_기술로도_검색된다() {
        assertThat(ids(search("Docker 스터디 찾아줘", "Docker"))).containsExactly(DOCKER_TAG_ONLY);
    }

    @Test
    void 기술_조건을_만족해도_모집_마감글과_삭제글은_제외한다() {
        assertThat(ids(search("Java 스터디 찾아줘", "Java"))).doesNotContain(JAVA_CLOSED, JAVA_DELETED_LATER);
    }

    @Test
    void OR_조건은_어느_하나만_있어도_찾는다() {
        assertThat(ids(search("Java 또는 Kotlin 스터디", "Java")))
                .containsExactlyInAnyOrder(JAVA, KOTLIN_IN_CONTENT_NO_TAG);
    }

    @Test
    void AND_조건을_모두_만족하는_글이_없으면_빈_목록이다() {
        assertThat(search("React와 Kotlin 프로젝트", "React").results()).isEmpty();
    }

    @Test
    void 미등록_기술은_표기가_있는_글만_찾고_없으면_빈_목록이다() {
        HybridSearchOutcome elixir = search("Elixir 스터디 찾아줘", "Elixir");
        HybridSearchOutcome haskell = search("Haskell 스터디 찾아줘", "Haskell");

        assertThat(elixir.condition().status()).isEqualTo(Status.UNKNOWN);
        assertThat(ids(elixir)).containsExactly(ELIXIR);
        assertThat(haskell.condition().status()).isEqualTo(Status.UNKNOWN);
        assertThat(haskell.results()).isEmpty();
    }

    @Test
    void AND_OR가_섞이면_AMBIGUOUS로_빈_목록이다() {
        HybridSearchOutcome outcome = search("Java와 Kotlin 또는 React 스터디", "Java");

        assertThat(outcome.condition().status()).isEqualTo(Status.AMBIGUOUS);
        assertThat(outcome.results()).isEmpty();
    }

    private HybridSearchOutcome search(String query, String keyword) {
        return hybridSearchService.searchWithCondition(query, keyword, StudyStatus.RECRUITING, 5);
    }

    private List<Long> ids(HybridSearchOutcome outcome) {
        return outcome.results().stream().map(HybridSearchResult::studyPostId).toList();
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
