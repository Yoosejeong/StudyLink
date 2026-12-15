package com.studycrew.studyBoard.ai.vector.sync;

import com.studycrew.studyBoard.ai.hybrid.KeywordEmbeddingModel;
import com.studycrew.studyBoard.ai.vector.StudyPostEmbeddingText;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorStore;
import com.studycrew.studyBoard.ai.vector.VectorSearchResult;
import com.studycrew.studyBoard.dto.StudyPostDTO.StudyPostRequestDTO.StudyPostCreate;
import com.studycrew.studyBoard.dto.StudyPostDTO.StudyPostRequestDTO.StudyPostRequestUpdate;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.entity.User;
import com.studycrew.studyBoard.enums.Category;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import com.studycrew.studyBoard.repository.UserRepository;
import com.studycrew.studyBoard.service.studyPost.StudyPostCommandService;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.JsonWithInt.Value;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 모집글 등록·수정·마감·삭제가 outbox를 거쳐 Qdrant에 반영되는지 실제 MySQL(별도 스키마)과 로컬 Qdrant(별도 컬렉션)로 검증한다.
 * Gemini 대신 호출 횟수를 세고 실패를 주입할 수 있는 가짜 임베딩을 사용하며, 스케줄러를 끄고 processDue()를 직접 호출한다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_sync_test?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.vector.enabled=true",
        "app.vector.sync.scheduler-enabled=false",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=" + VectorSyncIntegrationTest.COLLECTION,
        "app.vector.dimensions=" + VectorSyncIntegrationTest.DIMENSIONS,
        "app.vector.embedding-model=test-model",
        "app.vector.gemini-api-key=test-key"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VectorSyncIntegrationTest {

    static final String COLLECTION = "study_posts_sync_test";
    private static final List<String> KEYWORDS = List.of("java", "kotlin", "react", "스터디");
    static final int DIMENSIONS = 5;

    @Autowired StudyPostCommandService studyPostCommandService;
    @Autowired StudyPostRepository studyPostRepository;
    @Autowired UserRepository userRepository;
    @Autowired VectorSyncProcessor processor;
    @Autowired StudyPostVectorStore vectorStore;
    @Autowired StudyPostVectorService vectorService;
    @Autowired QdrantClient qdrantClient;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired CountingEmbeddingModel embeddingModel;
    @Autowired ApplicationContext context;

    private User owner;

    @TestConfiguration
    static class FakeEmbeddingConfig {
        @Bean
        @Primary
        CountingEmbeddingModel countingEmbeddingModel() {
            return new CountingEmbeddingModel(new KeywordEmbeddingModel(KEYWORDS));
        }
    }

    /** 호출 횟수를 세고, 지정한 횟수만큼 실패시키는 가짜 임베딩 */
    static class CountingEmbeddingModel implements EmbeddingModel {
        private final EmbeddingModel delegate;
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger failuresRemaining = new AtomicInteger();
        // 다음 임베딩 호출 도중(MySQL을 읽은 뒤, Qdrant에 저장하기 전) 한 번 실행할 작업
        final AtomicReference<Runnable> duringNextCall = new AtomicReference<>();

        CountingEmbeddingModel(EmbeddingModel delegate) {
            this.delegate = delegate;
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            calls.incrementAndGet();
            Runnable hook = duringNextCall.getAndSet(null);
            if (hook != null) {
                hook.run();
            }
            if (failuresRemaining.getAndUpdate(n -> Math.max(n - 1, 0)) > 0) {
                throw new IllegalStateException("429 RESOURCE_EXHAUSTED (fake)");
            }
            return delegate.call(request);
        }

        @Override
        public float[] embed(Document document) {
            return delegate.embed(document);
        }
    }

    @BeforeAll
    void setUpOwner() {
        assumeTrue(qdrantAvailable(), "로컬 Qdrant(localhost:6334)가 실행 중이 아니어서 건너뜁니다.");
        owner = userRepository.save(User.builder().email("sync@test.com").password("pw").username("tester")
                .nickname("동기화").role("ROLE_USER").build());
    }

    @BeforeEach
    void reset() throws Exception {
        jdbcTemplate.update("DELETE FROM vector_sync_outbox");
        if (qdrantClient.collectionExistsAsync(COLLECTION).get()) {
            qdrantClient.deleteCollectionAsync(COLLECTION).get();
        }
        embeddingModel.calls.set(0);
        embeddingModel.failuresRemaining.set(0);
        embeddingModel.duringNextCall.set(null);
    }

    @AfterAll
    void tearDown() throws Exception {
        if (qdrantAvailable() && qdrantClient.collectionExistsAsync(COLLECTION).get()) {
            qdrantClient.deleteCollectionAsync(COLLECTION).get();
        }
    }

    @Test
    void Vector_검색을_켜면_outbox_기록기가_쓰이고_테스트에서는_스케줄러가_꺼진다() {
        assertThat(context.getBean(VectorSyncRecorder.class)).isInstanceOf(OutboxVectorSyncRecorder.class);
        assertThat(context.getBeanNamesForType(VectorSyncScheduler.class)).isEmpty();
    }

    @Test
    void 등록하면_요청이_남고_처리하면_벡터와_payload가_저장된다() {
        Long id = create("Kotlin 코루틴 스터디", "Kotlin 비동기를 공부합니다.");

        // 커밋 시점에는 요청만 남고 Qdrant는 아직 비어 있다 (컬렉션도 첫 동기화 때 생성)
        assertThat(rows(id)).containsExactly("CONTENT:PENDING");
        assertThat(collectionExists()).isFalse();

        processor.processDue();

        assertThat(rows(id)).containsExactly("CONTENT:DONE");
        Map<String, Value> payload = vectorStore.findPayload(id).orElseThrow();
        assertThat(payload.get(StudyPostVectorStore.STUDY_STATUS).getStringValue()).isEqualTo("RECRUITING");
        assertThat(payload.get(StudyPostVectorStore.TEXT_HASH).getStringValue()).isEqualTo(hashOf(id));
        assertThat(embeddingModel.calls.get()).isEqualTo(1);
    }

    @Test
    void 처리된_새_글은_Vector_검색_후보에_나온다() {
        Long id = create("Kotlin 코루틴 스터디", "Kotlin 비동기를 공부합니다.");
        processor.processDue();

        assertThat(vectorService.search("Kotlin 스터디 찾아줘", 5)).extracting(VectorSearchResult::studyPostId).contains(id);
    }

    @Test
    void 등록_직후_수정은_최신_내용으로_한_번만_임베딩한다() {
        Long id = create("Java 스터디", "처음 내용");
        studyPostCommandService.updateStudyPost(id, owner, new StudyPostRequestUpdate("Java 백엔드 스터디", "수정된 내용"));

        processor.processDue();

        assertThat(embeddingModel.calls.get()).isEqualTo(1);
        assertThat(rows(id)).containsExactly("CONTENT:DONE", "CONTENT:DONE");
        assertThat(vectorStore.findPayload(id).orElseThrow().get(StudyPostVectorStore.TEXT_HASH).getStringValue())
                .isEqualTo(hashOf(id));
    }

    @Test
    void 임베딩_도중_들어온_수정은_완료로_표시하지_않고_다음_처리에서_최신_내용으로_덮어쓴다() {
        Long id = create("Java 스터디", "수정 A");
        String hashA = hashOf(id);
        // 처리기가 A를 읽고 임베딩하는 도중 사용자가 B로 다시 수정 (별도 트랜잭션으로 커밋되어 새 outbox 행이 생김)
        embeddingModel.duringNextCall.set(() -> studyPostCommandService.updateStudyPost(
                id, owner, new StudyPostRequestUpdate(null, "수정 B: Kotlin도 다룹니다.")));

        processor.processDue();

        // A의 요청만 완료, 도중에 들어온 B의 요청은 대기로 남는다. Qdrant에는 잠시 A 내용이 저장되어 있다
        assertThat(rows(id)).containsExactly("CONTENT:DONE", "CONTENT:PENDING");
        assertThat(vectorStore.findPayload(id).orElseThrow().get(StudyPostVectorStore.TEXT_HASH).getStringValue())
                .isEqualTo(hashA);

        processor.processDue();

        // 다음 처리에서 MySQL 최신 상태(B)로 다시 임베딩해 덮어쓴다
        String hashB = hashOf(id);
        assertThat(hashB).isNotEqualTo(hashA);
        assertThat(rows(id)).containsExactly("CONTENT:DONE", "CONTENT:DONE");
        assertThat(vectorStore.findPayload(id).orElseThrow().get(StudyPostVectorStore.TEXT_HASH).getStringValue())
                .isEqualTo(hashB);
        assertThat(embeddingModel.calls.get()).isEqualTo(2);
    }

    @Test
    void 내용을_바꾸면_다시_임베딩하고_같으면_임베딩하지_않는다() {
        Long id = create("Java 스터디", "본문");
        processor.processDue();

        studyPostCommandService.updateStudyPost(id, owner, new StudyPostRequestUpdate("Java 스터디", "본문"));
        processor.processDue();
        assertThat(embeddingModel.calls.get()).isEqualTo(1);

        studyPostCommandService.updateStudyPost(id, owner, new StudyPostRequestUpdate(null, "React도 함께 다룹니다."));
        processor.processDue();
        assertThat(embeddingModel.calls.get()).isEqualTo(2);
    }

    @Test
    void 마감은_임베딩_없이_상태_payload만_갱신한다() {
        Long id = create("React 협업 스터디", "프로젝트");
        processor.processDue();

        studyPostCommandService.closeStudyPost(id, owner);
        processor.processDue();

        assertThat(rows(id)).containsExactly("CONTENT:DONE", "STATUS:DONE");
        assertThat(vectorStore.findPayload(id).orElseThrow().get(StudyPostVectorStore.STUDY_STATUS).getStringValue())
                .isEqualTo("CLOSED");
        assertThat(embeddingModel.calls.get()).isEqualTo(1);
    }

    @Test
    void 삭제하면_벡터를_지운다() {
        Long id = create("Java 스터디", "곧 삭제");
        processor.processDue();

        studyPostCommandService.deleteStudyPost(id, owner);
        processor.processDue();

        assertThat(vectorStore.findPayload(id)).isEmpty();
        assertThat(embeddingModel.calls.get()).isEqualTo(1);
    }

    @Test
    void 모집글_저장이_롤백되면_동기화_요청도_남지_않는다() {
        long postsBefore = studyPostRepository.count();

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            create("롤백될 Java 스터디", "본문");
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(studyPostRepository.count()).isEqualTo(postsBefore);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM vector_sync_outbox", Long.class)).isZero();
    }

    @Test
    void 임베딩이_실패하면_대기_시간을_두고_재시도해서_복구한다() {
        embeddingModel.failuresRemaining.set(1);
        Long id = create("Kotlin 스터디", "재시도 확인");

        processor.processDue();
        Map<String, Object> failed = row(id);
        assertThat(failed.get("status")).isEqualTo("PENDING");
        assertThat(failed.get("attempts")).isEqualTo(1);
        assertThat((String) failed.get("last_error")).contains("429 RESOURCE_EXHAUSTED");
        assertThat(vectorStore.findPayload(id)).isEmpty();

        // 대기 시간(10초) 전에는 다시 처리하지 않는다
        processor.processDue();
        assertThat(embeddingModel.calls.get()).isEqualTo(1);

        makeDueNow(id);
        processor.processDue();
        assertThat(row(id).get("status")).isEqualTo("DONE");
        assertThat(vectorStore.findPayload(id)).isPresent();
    }

    @Test
    void 다섯_번_실패하면_FAILED로_남기고_다시_대기로_돌리면_복구된다() {
        embeddingModel.failuresRemaining.set(100);
        Long id = create("Java 스터디", "최종 실패 확인");

        for (int i = 0; i < VectorSyncProcessor.MAX_ATTEMPTS; i++) {
            makeDueNow(id);
            processor.processDue();
        }
        assertThat(row(id).get("status")).isEqualTo("FAILED");
        assertThat(row(id).get("attempts")).isEqualTo(VectorSyncProcessor.MAX_ATTEMPTS);

        // db/manual/04 스크립트의 재시도 SQL과 같은 복구 절차
        embeddingModel.failuresRemaining.set(0);
        jdbcTemplate.update("UPDATE vector_sync_outbox SET status = 'PENDING', attempts = 0, next_attempt_at = NOW(6) WHERE status = 'FAILED'");
        processor.processDue();

        assertThat(row(id).get("status")).isEqualTo("DONE");
        assertThat(vectorStore.findPayload(id)).isPresent();
    }

    @Test
    void 재시도_대기는_10초부터_두_배씩_최대_10분이다() {
        assertThat(VectorSyncProcessor.backoff(1)).isEqualTo(Duration.ofSeconds(10));
        assertThat(VectorSyncProcessor.backoff(2)).isEqualTo(Duration.ofSeconds(20));
        assertThat(VectorSyncProcessor.backoff(4)).isEqualTo(Duration.ofSeconds(80));
        assertThat(VectorSyncProcessor.backoff(20)).isEqualTo(Duration.ofMinutes(10));
    }

    private Long create(String title, String content) {
        return studyPostCommandService.createStudyPost(StudyPostCreate.builder()
                .title(title).content(content).category(Category.BACKEND).maxPeople(5).build(), owner).getId();
    }

    private String hashOf(Long id) {
        StudyPost post = studyPostRepository.findById(id).orElseThrow();
        return StudyPostEmbeddingText.hash(post);
    }

    private List<String> rows(Long id) {
        return jdbcTemplate.query("SELECT sync_type, status FROM vector_sync_outbox WHERE study_post_id = ? ORDER BY id",
                (rs, rowNum) -> rs.getString("sync_type") + ":" + rs.getString("status"), id);
    }

    private boolean collectionExists() {
        try {
            return qdrantClient.collectionExistsAsync(COLLECTION).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> row(Long id) {
        return jdbcTemplate.queryForMap(
                "SELECT status, attempts, last_error FROM vector_sync_outbox WHERE study_post_id = ? ORDER BY id DESC LIMIT 1", id);
    }

    private void makeDueNow(Long id) {
        jdbcTemplate.update("UPDATE vector_sync_outbox SET next_attempt_at = NOW(6) - INTERVAL 1 SECOND WHERE study_post_id = ?", id);
    }

    private boolean qdrantAvailable() {
        try {
            qdrantClient.collectionExistsAsync(COLLECTION, Duration.ofSeconds(2)).get();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
