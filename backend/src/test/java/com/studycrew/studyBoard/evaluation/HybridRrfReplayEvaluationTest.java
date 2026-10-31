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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 저장된 FULLTEXT·Vector 후보(hybrid-candidates.csv)로 RRF 설정만 바꿔 같은 조건에서 비교한다.
 * Gemini·Qdrant를 호출하지 않고, 후보는 실제 Hybrid 검색과 같게 MySQL에서 재검증한다.
 * 측정 시간은 RRF 재계산 시간이라 실제 검색 지연시간이 아니므로 CSV에 기록하지 않는다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb"
                + "?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.show-sql=false",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=study_posts",
        "app.vector.dimensions=768",
        "app.vector.embedding-model=gemini-embedding-001",
        "app.vector.gemini-api-key=unused-in-replay"
})
@EnabledIfEnvironmentVariable(named = "SEARCH_EVAL", matches = "true")
class HybridRrfReplayEvaluationTest {

    private static final int K = 5;

    // 동점 처리 개선 전 정렬 (점수 내림차순 → ID 내림차순)
    private static final Comparator<HybridSearchResult> V1_ORDER =
            Comparator.comparingDouble(HybridSearchResult::rrfScore).reversed()
                    .thenComparing(HybridSearchResult::studyPostId, Comparator.reverseOrder());

    @Autowired
    StudyPostHybridSearchService hybridSearchService;

    @Test
    void compareRrfVariants() throws IOException {
        Path outputDir = CsvReportWriter.defaultOutputDir();
        Path candidatesPath = outputDir.resolve(HybridCandidateCollectionTest.CANDIDATES_FILE);
        assumeTrue(Files.exists(candidatesPath), "먼저 HybridCandidateCollectionTest로 후보를 수집하세요: " + candidatesPath);

        Map<String, StoredCandidates> candidates = loadCandidates(candidatesPath);
        List<EvalQuery> queries = EvaluationDataset.load(EvaluationDataset.DEFAULT_PATH);
        assertThat(candidates.keySet()).containsExactlyInAnyOrderElementsOf(queries.stream().map(EvalQuery::id).toList());

        Map<String, BiFunction<List<Long>, List<Long>, List<HybridSearchResult>>> variants = new LinkedHashMap<>();
        variants.put("hybrid_replay_rrf_v1", (ft, v) ->
                RrfFusion.fuse(ft, v, RrfFusion.DEFAULT_K).stream().sorted(V1_ORDER).toList());
        variants.put("hybrid_replay_rrf_tiebreak", (ft, v) -> RrfFusion.fuse(ft, v, RrfFusion.DEFAULT_K));
        variants.put("hybrid_replay_rrf_weighted_ft05", (ft, v) -> RrfFusion.fuse(ft, v, RrfFusion.DEFAULT_K, 0.5, 1.0));

        List<EvaluationRun> runs = new ArrayList<>();
        List<List<String>> rankRows = new ArrayList<>();
        for (var variant : variants.entrySet()) {
            SearchStrategy strategy = SearchStrategy.of(variant.getKey(), (query, k) -> {
                StoredCandidates stored = candidates.get(query.id());
                List<HybridSearchResult> fused = variant.getValue().apply(stored.fulltextIds(), stored.vectorIds());
                List<HybridSearchResult> results = hybridSearchService.filterValid(fused, StudyStatus.RECRUITING, k);
                for (int i = 0; i < results.size(); i++) {
                    HybridSearchResult r = results.get(i);
                    rankRows.add(List.of(variant.getKey(), query.id(), String.valueOf(i + 1), String.valueOf(r.studyPostId()),
                            String.format(Locale.ROOT, "%.8f", r.rrfScore()), rank(r.fulltextRank()), rank(r.vectorRank())));
                }
                return results.stream().map(HybridSearchResult::studyPostId).toList();
            });
            EvaluationRun run = new SearchEvaluator(K, 0, 1).evaluate(strategy, queries);
            runs.add(run);
            CsvReportWriter.writeQueryResults(run, outputDir, false);
        }

        CsvReportWriter.writeSummary(runs, outputDir, "hybrid-replay-summary.csv", false);
        CsvReportWriter.writeCsv(outputDir.resolve("hybrid-replay-ranks.csv"),
                List.of("strategy", "query_id", "position", "study_post_id", "rrf_score", "fulltext_rank", "vector_rank"),
                rankRows);
        runs.forEach(run -> run.summaries().stream().map(Summary::toQualityLine).forEach(System.out::println));
        System.out.println("CSV 저장 위치: " + outputDir.toAbsolutePath());
    }

    // 동점 개선 RRF + 기술 조건 검증을 같은 후보로 적용 (기존 재평가 결과 파일은 덮어쓰지 않음)
    @Test
    void techConditionOnStoredCandidates() throws IOException {
        Path outputDir = CsvReportWriter.defaultOutputDir();
        Path candidatesPath = outputDir.resolve(HybridCandidateCollectionTest.CANDIDATES_FILE);
        assumeTrue(Files.exists(candidatesPath), "먼저 HybridCandidateCollectionTest로 후보를 수집하세요: " + candidatesPath);

        Map<String, StoredCandidates> candidates = loadCandidates(candidatesPath);
        List<EvalQuery> queries = EvaluationDataset.load(EvaluationDataset.DEFAULT_PATH);
        List<List<String>> conditionRows = new ArrayList<>();

        SearchStrategy strategy = SearchStrategy.of("hybrid_replay_rrf_tiebreak_techcond", (query, k) -> {
            TechCondition condition = TechQueryParser.parse(query.query(), query.keyword());
            conditionRows.add(List.of(query.id(), condition.status().name(), condition.operator().name(),
                    String.join(";", condition.techIds()), String.join(";", condition.unknownTerms())));
            if (condition.status() == TechCondition.Status.AMBIGUOUS) {
                return List.of();
            }
            StoredCandidates stored = candidates.get(query.id());
            List<HybridSearchResult> fused = RrfFusion.fuse(stored.fulltextIds(), stored.vectorIds(), RrfFusion.DEFAULT_K);
            return hybridSearchService.filterValid(fused, StudyStatus.RECRUITING, k, condition).stream()
                    .map(HybridSearchResult::studyPostId)
                    .toList();
        });
        EvaluationRun run = new SearchEvaluator(K, 0, 1).evaluate(strategy, queries);

        CsvReportWriter.writeQueryResults(run, outputDir, false);
        CsvReportWriter.writeSummary(List.of(run), outputDir, "hybrid-replay-techcond-summary.csv", false);
        CsvReportWriter.writeCsv(outputDir.resolve("hybrid-replay-techcond-conditions.csv"),
                List.of("query_id", "status", "operator", "tech_ids", "unknown_terms"), conditionRows);
        run.summaries().stream().map(Summary::toQualityLine).forEach(System.out::println);
    }

    private String rank(Integer rank) {
        return rank == null ? "" : String.valueOf(rank);
    }

    private Map<String, StoredCandidates> loadCandidates(Path path) throws IOException {
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        assertThat(lines.get(0).replace("﻿", "")).isEqualTo(String.join(",", HybridCandidateCollectionTest.HEADER));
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
