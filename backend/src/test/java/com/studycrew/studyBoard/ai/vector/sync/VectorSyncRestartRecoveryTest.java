package com.studycrew.studyBoard.ai.vector.sync;

import com.studycrew.studyBoard.StudyBoardApplication;
import com.studycrew.studyBoard.ai.hybrid.KeywordEmbeddingModel;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorStore;
import com.studycrew.studyBoard.dto.StudyPostDTO.StudyPostRequestDTO.StudyPostCreate;
import com.studycrew.studyBoard.entity.User;
import com.studycrew.studyBoard.enums.Category;
import com.studycrew.studyBoard.repository.UserRepository;
import com.studycrew.studyBoard.service.studyPost.StudyPostCommandService;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Outbox의 핵심인 작업 영속성을 확인한다: 요청이 PENDING으로 남은 채 애플리케이션이 종료되어도,
 * 다시 시작한 애플리케이션의 스케줄러가 DB에 남은 요청을 처리해 Qdrant에 반영한다.
 * 같은 JVM에서 Spring 컨텍스트를 종료 후 새로 시작하므로 메모리 상태는 이어지지 않는다. 로컬 Qdrant가 없으면 건너뛴다.
 */
class VectorSyncRestartRecoveryTest {

    private static final String SCHEMA = "studycrewdb_sync_restart_test";
    private static final String COLLECTION = "study_posts_sync_restart_test";

    @Configuration
    static class FakeEmbeddingConfig {
        @Bean
        @Primary
        EmbeddingModel keywordEmbeddingModel() {
            return new KeywordEmbeddingModel(List.of("java", "kotlin", "스터디"));
        }
    }

    @Test
    void 처리되지_않은_요청은_재시작한_애플리케이션이_이어서_처리한다() throws Exception {
        assumeTrue(qdrantAvailable(), "로컬 Qdrant(localhost:6334)가 실행 중이 아니어서 건너뜁니다.");
        deleteCollectionIfExists();

        // 1) 첫 번째 실행: 스케줄러를 끈 채 글을 등록하고 종료 → 요청은 PENDING으로 DB에만 남는다
        Long postId;
        try (ConfigurableApplicationContext first = start("create", false)) {
            JdbcTemplate jdbc = first.getBean(JdbcTemplate.class);
            jdbc.update("DELETE FROM vector_sync_outbox");
            User owner = first.getBean(UserRepository.class).save(User.builder().email("restart@test.com")
                    .password("pw").username("tester").nickname("재시작").role("ROLE_USER").build());
            postId = first.getBean(StudyPostCommandService.class).createStudyPost(StudyPostCreate.builder()
                    .title("Kotlin 스터디").content("재시작 복구 확인").category(Category.BACKEND).maxPeople(5).build(), owner).getId();

            assertThat(status(jdbc, postId)).isEqualTo("PENDING");
        }

        // 2) 두 번째 실행: 스키마를 유지한 채 스케줄러를 켜고 시작 → 남아 있던 요청을 처리한다
        try (ConfigurableApplicationContext second = start("none", true)) {
            JdbcTemplate jdbc = second.getBean(JdbcTemplate.class);
            StudyPostVectorStore vectorStore = second.getBean(StudyPostVectorStore.class);

            String status = awaitStatus(jdbc, postId, "DONE", Duration.ofSeconds(15));

            assertThat(status).isEqualTo("DONE");
            // 글이 유지된 상태에서 처리되어 삭제가 아니라 임베딩·저장으로 반영되어야 한다
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM study_posts WHERE id = ?", Long.class, postId)).isEqualTo(1);
            assertThat(vectorStore.findPayload(postId)).isPresent();
        } finally {
            deleteCollectionIfExists();
        }
    }

    // builder.properties()는 application.yml보다 우선순위가 낮아 덮어써지므로, 최우선인 실행 인자로 넘긴다
    private ConfigurableApplicationContext start(String ddlAuto, boolean schedulerEnabled) {
        return new SpringApplicationBuilder(StudyBoardApplication.class, FakeEmbeddingConfig.class)
                .web(WebApplicationType.NONE)
                .run(
                        "--spring.datasource.url=jdbc:mysql://localhost:3306/" + SCHEMA + "?createDatabaseIfNotExist=true"
                                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
                        "--spring.jpa.hibernate.ddl-auto=" + ddlAuto,
                        "--spring.jpa.show-sql=false",
                        "--app.vector.enabled=true",
                        "--app.vector.sync.scheduler-enabled=" + schedulerEnabled,
                        "--app.vector.sync.poll-interval-ms=200",
                        "--app.vector.qdrant-host=localhost",
                        "--app.vector.qdrant-grpc-port=6334",
                        "--app.vector.collection=" + COLLECTION,
                        "--app.vector.dimensions=4",
                        "--app.vector.embedding-model=test-model",
                        "--app.vector.gemini-api-key=test-key");
    }

    private String awaitStatus(JdbcTemplate jdbc, Long postId, String expected, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        String status = status(jdbc, postId);
        while (!expected.equals(status) && System.nanoTime() < deadline) {
            Thread.sleep(100);
            status = status(jdbc, postId);
        }
        return status;
    }

    private String status(JdbcTemplate jdbc, Long postId) {
        return jdbc.queryForObject("SELECT status FROM vector_sync_outbox WHERE study_post_id = ? ORDER BY id DESC LIMIT 1",
                String.class, postId);
    }

    private boolean qdrantAvailable() {
        try (QdrantClient client = qdrant()) {
            client.collectionExistsAsync(COLLECTION, Duration.ofSeconds(2)).get();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void deleteCollectionIfExists() throws Exception {
        try (QdrantClient client = qdrant()) {
            if (client.collectionExistsAsync(COLLECTION).get()) {
                client.deleteCollectionAsync(COLLECTION).get();
            }
        }
    }

    private QdrantClient qdrant() {
        return new QdrantClient(QdrantGrpcClient.newBuilder("localhost", 6334, false).build());
    }
}
