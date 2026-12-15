package com.studycrew.studyBoard.ai.vector.sync;

import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorStore;
import com.studycrew.studyBoard.ai.vector.VectorSearchResult;
import com.studycrew.studyBoard.dto.StudyPostDTO.StudyPostRequestDTO.StudyPostCreate;
import com.studycrew.studyBoard.entity.User;
import com.studycrew.studyBoard.enums.Category;
import com.studycrew.studyBoard.repository.UserRepository;
import com.studycrew.studyBoard.service.studyPost.StudyPostCommandService;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 Gemini Embedding으로 등록 → 동기화 → 의미 검색 → 마감 → 삭제 흐름을 확인한다.
 * 별도 MySQL 스키마와 Qdrant 컬렉션을 사용하며, Gemini Embedding을 3회 호출하므로 SEARCH_EVAL=true, GEMINI_API_KEY가 있을 때만 실행한다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_sync_e2e?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.vector.enabled=true",
        "app.vector.sync.scheduler-enabled=false",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=" + VectorSyncGeminiE2ETest.COLLECTION,
        "app.vector.dimensions=768",
        "app.vector.embedding-model=gemini-embedding-001",
        "app.vector.gemini-api-key=${GEMINI_API_KEY}"
})
@EnabledIfEnvironmentVariable(named = "SEARCH_EVAL", matches = "true")
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VectorSyncGeminiE2ETest {

    static final String COLLECTION = "study_posts_sync_e2e";

    @Autowired StudyPostCommandService studyPostCommandService;
    @Autowired UserRepository userRepository;
    @Autowired VectorSyncProcessor processor;
    @Autowired StudyPostVectorStore vectorStore;
    @Autowired StudyPostVectorService vectorService;
    @Autowired QdrantClient qdrantClient;
    @Autowired JdbcTemplate jdbcTemplate;

    @BeforeAll
    void clean() throws Exception {
        jdbcTemplate.update("DELETE FROM vector_sync_outbox");
        if (qdrantClient.collectionExistsAsync(COLLECTION).get()) {
            qdrantClient.deleteCollectionAsync(COLLECTION).get();
        }
    }

    @AfterAll
    void tearDown() throws Exception {
        if (qdrantClient.collectionExistsAsync(COLLECTION).get()) {
            qdrantClient.deleteCollectionAsync(COLLECTION).get();
        }
    }

    @Test
    void 등록한_글이_실제_Gemini_임베딩으로_의미_검색되고_마감_삭제가_반영된다() {
        User owner = userRepository.save(User.builder().email("e2e@test.com").password("pw").username("tester")
                .nickname("동기화E2E").role("ROLE_USER").build());
        Long kotlin = create(owner, "코루틴 비동기 서버 스터디", "Kotlin 코루틴으로 비동기 서버를 만들어 봅니다.", Category.BACKEND);
        Long design = create(owner, "피그마 디자인 모임", "UI 디자인 시안을 함께 리뷰합니다.", Category.FRONTEND);

        processor.processDue();   // Gemini 문서 임베딩 2회

        List<Long> found = vectorService.search("코틀린으로 비동기 백엔드 공부하고 싶어", 2).stream()   // 질문 임베딩 1회
                .map(VectorSearchResult::studyPostId).toList();
        assertThat(found.get(0)).isEqualTo(kotlin);
        System.out.println("의미 검색 결과(순위): " + found);

        studyPostCommandService.closeStudyPost(kotlin, owner);
        studyPostCommandService.deleteStudyPost(design, owner);
        processor.processDue();   // 마감은 payload만, 삭제는 point 제거 (Gemini 호출 없음)

        assertThat(vectorStore.findPayload(kotlin).orElseThrow().get(StudyPostVectorStore.STUDY_STATUS).getStringValue())
                .isEqualTo("CLOSED");
        assertThat(vectorStore.findPayload(design)).isEmpty();
    }

    private Long create(User owner, String title, String content, Category category) {
        return studyPostCommandService.createStudyPost(StudyPostCreate.builder()
                .title(title).content(content).category(category).maxPeople(5).build(), owner).getId();
    }
}
