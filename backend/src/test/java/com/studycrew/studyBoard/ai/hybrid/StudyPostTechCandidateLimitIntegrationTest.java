package com.studycrew.studyBoard.ai.hybrid;

import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService.Candidates;
import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService.HybridSearchOutcome;
import com.studycrew.studyBoard.ai.hybrid.tech.TechConditionMatcher;
import com.studycrew.studyBoard.ai.hybrid.tech.TechQueryParser;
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
 * 후보 수(FULLTEXT 10 + Vector 10)를 유지한 채 기술 조건으로 거를 때 생기는 한계를 기록한다.
 * 검색 단계 필터링·후보 확대를 검토할 때 기준으로 사용하는 테스트로, 현재 동작을 그대로 검증한다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_tech_limit_test?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=" + StudyPostTechCandidateLimitIntegrationTest.COLLECTION,
        "app.vector.dimensions=" + StudyPostTechCandidateLimitIntegrationTest.DIMENSIONS,
        "app.vector.embedding-model=test-model",
        "app.vector.gemini-api-key=test-key"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StudyPostTechCandidateLimitIntegrationTest {

    static final String COLLECTION = "study_posts_tech_limit_test";
    private static final List<String> KEYWORDS = List.of("swift", "스터디");
    static final int DIMENSIONS = 3;

    private static final long SWIFT_POST = 1;
    private static final long JAVA_POST = 2;
    private static final int SWIFTUI_POSTS = 12;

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
                VALUES (1, 'limit@test.com', 'pw', 'tester', '후보한계', 'ROLE_USER', NOW(), NOW())
                """);
        // Swift 글: "swift"가 한 번, "스터디" 없음 → FULLTEXT 관련도·Vector 유사도 모두 SwiftUI 글보다 낮음
        insertPost(SWIFT_POST, "스위프트 기초 모임", "Swift 문법을 익힙니다.");
        insertPost(JAVA_POST, "자바 백엔드 모임", "Java 서버를 만듭니다.");
        long id = 3;
        for (int i = 0; i < SWIFTUI_POSTS; i++, id++) {
            insertPost(id, "SwiftUI 스터디 " + id, "SwiftUI SwiftUI 실습 스터디");
        }
        // 모든 글에 같은 단어가 있으면 InnoDB FULLTEXT의 IDF가 0이 되어 매칭되지 않으므로 무관한 글을 섞는다
        for (int i = 0; i < 10; i++, id++) {
            insertPost(id, "알고리즘 모임 " + id, "문제 풀이를 합니다.");
        }
        vectorService.indexAll();
    }

    @AfterAll
    void tearDown() throws Exception {
        if (qdrantAvailable()) {
            deleteCollectionIfExists();
        }
    }

    @Test
    void 조건을_만족하는_글이_후보_밖에_있으면_찾지_못한다_현재_한계() {
        String query = "Swift 스터디 찾아줘";
        Candidates candidates = hybridSearchService.collectCandidates(query, "Swift", StudyStatus.RECRUITING);
        HybridSearchOutcome outcome = hybridSearchService.searchWithCondition(query, "Swift", StudyStatus.RECRUITING, 5);

        // 조건을 만족하는 Swift 글은 DB에 있다 (SwiftUI 글은 관련 기술이라 조건 불충족)
        assertThat(TechConditionMatcher.matches(TechQueryParser.parse(query), textOf(SWIFT_POST))).isTrue();

        // FULLTEXT("Swift"가 SwiftUI에도 매칭)·Vector 후보 10개를 모두 SwiftUI 글이 차지해 Swift 글이 후보에 없고, 결과가 비어 있다
        assertThat(candidates.fulltextIds()).hasSize(10).doesNotContain(SWIFT_POST);
        assertThat(candidates.vectorIds()).hasSize(10).doesNotContain(SWIFT_POST);
        assertThat(outcome.results()).isEmpty();
    }

    @Test
    void 불용어_없이_만든_인덱스에서는_Java도_FULLTEXT로_검색된다() {
        // 기본 불용어("a")가 켜진 인덱스에서는 ngram 토큰 ja·av·va가 모두 제외되어 0건이었다
        assertThat(TechConditionMatcher.matches(TechQueryParser.parse("Java 스터디"), textOf(JAVA_POST))).isTrue();
        assertThat(studyPostRepository.findFulltextIdsByRelevance("Java", StudyStatus.RECRUITING, 10)).contains(JAVA_POST);
    }

    private String textOf(long id) {
        return StudyPostHybridSearchService.searchableText(studyPostRepository.findWithTagsByIdIn(List.of(id)).get(0));
    }

    private void insertPost(long id, String title, String content) {
        LocalDateTime createdAt = LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(id);
        jdbcTemplate.update("""
                INSERT INTO study_posts (id, user_id, title, content, max_people, accepted_people,
                                         study_status, deleted, category, created_at, updated_at)
                VALUES (?, 1, ?, ?, 5, 0, 'RECRUITING', false, 'MOBILE', ?, ?)
                """, id, title, content, createdAt, createdAt);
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
