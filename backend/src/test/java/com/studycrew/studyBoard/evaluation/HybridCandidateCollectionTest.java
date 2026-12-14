package com.studycrew.studyBoard.evaluation;

import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService;
import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService.Candidates;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.evaluation.core.CsvReportWriter;
import com.studycrew.studyBoard.evaluation.core.EvalQuery;
import com.studycrew.studyBoard.evaluation.core.EvaluationDataset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 평가 질문별 FULLTEXT·Vector 후보(RRF 결합 전, 순위 순서)를 한 번 수집해 저장한다.
 * RRF 설정 비교(HybridRrfReplayEvaluationTest)는 이 파일을 재사용해 Gemini를 다시 호출하지 않는다.
 * 질문마다 Gemini Embedding을 호출하므로 SEARCH_EVAL=true, GEMINI_API_KEY가 있을 때만 실행한다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/${SEARCH_EVAL_DB:studycrewdb}"
                + "?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.format_sql=false",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=${SEARCH_EVAL_COLLECTION:study_posts}",
        "app.vector.dimensions=768",
        "app.vector.embedding-model=gemini-embedding-001",
        "app.vector.gemini-api-key=${GEMINI_API_KEY}"
})
@EnabledIfEnvironmentVariable(named = "SEARCH_EVAL", matches = "true")
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
class HybridCandidateCollectionTest {

    static final String CANDIDATES_FILE = "hybrid-candidates.csv";
    static final List<String> HEADER = List.of(
            "query_id", "fulltext_ids", "vector_ids", "candidate_retrieval_ms", "collected_at");

    @Autowired
    StudyPostHybridSearchService hybridSearchService;

    @Test
    void collectCandidates() {
        List<EvalQuery> queries = EvaluationDataset.load(EvaluationDataset.DEFAULT_PATH);
        LocalDateTime collectedAt = LocalDateTime.now();
        List<List<String>> rows = new ArrayList<>();

        for (EvalQuery query : queries) {
            long start = System.nanoTime();
            Candidates candidates = hybridSearchService.collectCandidates(query.query(), query.keyword(), StudyStatus.RECRUITING);
            double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;

            // 서비스는 Vector 실패 시 빈 후보로 대체하므로, FULLTEXT만 저장되지 않도록 중단
            assertThat(candidates.vectorIds())
                    .as("Vector 후보가 없습니다(Gemini/Qdrant 실패 가능성). query=" + query.id())
                    .isNotEmpty();
            rows.add(List.of(query.id(), join(candidates.fulltextIds()), join(candidates.vectorIds()),
                    String.format(Locale.ROOT, "%.4f", elapsedMs), collectedAt.toString()));
        }

        Path path = CsvReportWriter.writeCsv(CsvReportWriter.defaultOutputDir().resolve(CANDIDATES_FILE), HEADER, rows);
        System.out.println("후보 저장 위치: " + path.toAbsolutePath());
    }

    private String join(List<Long> ids) {
        return String.join(";", ids.stream().map(String::valueOf).toList());
    }
}
