package com.studycrew.studyBoard.evaluation;

import com.studycrew.studyBoard.ai.hybrid.HybridSearchResult;
import com.studycrew.studyBoard.ai.hybrid.RrfFusion;
import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition;
import com.studycrew.studyBoard.ai.hybrid.tech.TechQueryParser;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.evaluation.core.CsvReportWriter;
import com.studycrew.studyBoard.evaluation.core.EvalQuery;
import com.studycrew.studyBoard.evaluation.core.EvaluationDataset;
import com.studycrew.studyBoard.evaluation.core.SearchEvaluator;
import com.studycrew.studyBoard.evaluation.core.SearchEvaluator.EvaluationRun;
import com.studycrew.studyBoard.evaluation.core.SearchEvaluator.Summary;
import com.studycrew.studyBoard.evaluation.core.SearchStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * "Vector + 기술 조건"을 Hybrid(+기술 조건)와 같은 후보·같은 질문·같은 지표로 비교한다.
 * 최종 구조(Hybrid + 기술 조건)의 이점이 기술 조건 필터 덕분인지, FULLTEXT 결합 덕분인지 분리하기 위한 평가다.
 * 저장된 후보(final-2026-10-31/hybrid-candidates.csv)를 재사용하므로 Gemini·Qdrant를 호출하지 않는다.
 * 측정 시간은 재계산 시간이라 CSV에 기록하지 않는다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/${SEARCH_EVAL_DB:studycrewdb}"
                + "?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.show-sql=false",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=${SEARCH_EVAL_COLLECTION:study_posts}",
        "app.vector.dimensions=768",
        "app.vector.embedding-model=gemini-embedding-001",
        "app.vector.gemini-api-key=unused-in-replay"
})
@EnabledIfEnvironmentVariable(named = "SEARCH_EVAL", matches = "true")
class VectorTechConditionReplayEvaluationTest {

    private static final int K = 5;
    // 후보 폴더와 결과 폴더는 환경 변수로 바꿀 수 있다 (기본값: 15문항 최종 후보 → 15문항 결과 폴더)
    private static final Path CANDIDATES = Path.of(env("REPLAY_CANDIDATES_DIR", "evaluation-results/final-2026-10-31"))
            .resolve(HybridCandidateCollectionTest.CANDIDATES_FILE);
    private static final Path OUTPUT_DIR = Path.of(env("REPLAY_OUTPUT_DIR", "evaluation-results/vector-techcond-2026-12-14"));

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    @Autowired
    StudyPostHybridSearchService hybridSearchService;

    @Test
    void compareVectorAndHybridWithTechCondition() throws IOException {
        assumeTrue(Files.exists(CANDIDATES), "저장된 후보가 없습니다: " + CANDIDATES.toAbsolutePath());
        Map<String, StoredCandidates> candidates = loadCandidates(CANDIDATES);
        List<EvalQuery> queries = EvaluationDataset.load(EvaluationDataset.DEFAULT_PATH);
        assertThat(candidates.keySet()).containsExactlyInAnyOrderElementsOf(queries.stream().map(EvalQuery::id).toList());

        // Vector 후보만 RRF에 넣으면 Vector 순위 그대로 정렬된다
        BiFunction<List<Long>, List<Long>, List<HybridSearchResult>> vectorOnly =
                (ft, v) -> RrfFusion.fuse(List.of(), v, RrfFusion.DEFAULT_K);
        BiFunction<List<Long>, List<Long>, List<HybridSearchResult>> hybrid =
                (ft, v) -> RrfFusion.fuse(ft, v, RrfFusion.DEFAULT_K);

        List<List<String>> conditionRows = new ArrayList<>();
        List<EvaluationRun> runs = new ArrayList<>();
        runs.add(run("vector_replay", queries, candidates, vectorOnly, false, null));
        runs.add(run("vector_techcond", queries, candidates, vectorOnly, true, conditionRows));
        runs.add(run("hybrid_replay", queries, candidates, hybrid, false, null));
        runs.add(run("hybrid_techcond", queries, candidates, hybrid, true, null));

        for (EvaluationRun run : runs) {
            CsvReportWriter.writeQueryResults(run, OUTPUT_DIR, false);
        }
        CsvReportWriter.writeSummary(runs, OUTPUT_DIR, "summary.csv", false);
        CsvReportWriter.writeCsv(OUTPUT_DIR.resolve("conditions.csv"),
                List.of("query_id", "status", "operator", "tech_ids", "unknown_terms"), conditionRows);
        runs.forEach(run -> run.summaries().stream().map(Summary::toQualityLine).forEach(System.out::println));
    }

    private EvaluationRun run(String name, List<EvalQuery> queries, Map<String, StoredCandidates> candidates,
                              BiFunction<List<Long>, List<Long>, List<HybridSearchResult>> fusion,
                              boolean applyTechCondition, List<List<String>> conditionRows) {
        SearchStrategy strategy = SearchStrategy.of(name, (query, k) -> {
            TechCondition condition = TechCondition.none();
            if (applyTechCondition) {
                condition = TechQueryParser.parse(query.query(), query.keyword());
                if (conditionRows != null) {
                    conditionRows.add(List.of(query.id(), condition.status().name(), condition.operator().name(),
                            String.join(";", condition.techIds()), String.join(";", condition.unknownTerms())));
                }
                if (condition.status() == TechCondition.Status.AMBIGUOUS) {
                    return List.of();
                }
            }
            StoredCandidates stored = candidates.get(query.id());
            List<HybridSearchResult> fused = fusion.apply(stored.fulltextIds(), stored.vectorIds());
            return hybridSearchService.filterValid(fused, StudyStatus.RECRUITING, k, condition).stream()
                    .map(HybridSearchResult::studyPostId)
                    .toList();
        });
        return new SearchEvaluator(K, 0, 1).evaluate(strategy, queries);
    }

    private Map<String, StoredCandidates> loadCandidates(Path path) throws IOException {
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        Map<String, StoredCandidates> candidates = new LinkedHashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] fields = line.split(",", -1);
            candidates.put(fields[0], new StoredCandidates(ids(fields[1]), ids(fields[2])));
        }
        return candidates;
    }

    private List<Long> ids(String joined) {
        return joined.isBlank() ? List.of() : Arrays.stream(joined.split(";")).map(Long::valueOf).toList();
    }

    private record StoredCandidates(List<Long> fulltextIds, List<Long> vectorIds) {}
}
