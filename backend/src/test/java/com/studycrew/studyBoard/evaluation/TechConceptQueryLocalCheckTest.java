package com.studycrew.studyBoard.evaluation;

import com.studycrew.studyBoard.ai.hybrid.HybridSearchResult;
import com.studycrew.studyBoard.ai.hybrid.RrfFusion;
import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService;
import com.studycrew.studyBoard.ai.hybrid.StudyPostHybridSearchService.Candidates;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition;
import com.studycrew.studyBoard.ai.hybrid.tech.TechQueryParser;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.evaluation.core.CsvReportWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 개발 개념어 질문("Clean Architecture")이 기술 조건으로 관련 글을 제외하지 않는지 로컬 데이터로 확인한다.
 * 로컬 개발 DB(studycrewdb)·Qdrant(study_posts)를 읽기만 하고, 질문마다 Gemini Embedding을 1회 호출하므로
 * SEARCH_EVAL=true, GEMINI_API_KEY가 있을 때만 실행한다. 순위는 Vector 결과에 따라 달라지므로 검사하지 않는다.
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
        "app.vector.gemini-api-key=${GEMINI_API_KEY}"
})
@EnabledIfEnvironmentVariable(named = "SEARCH_EVAL", matches = "true")
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
class TechConceptQueryLocalCheckTest {

    // 로컬 평가 데이터의 "모바일 클린아키텍처" 글 (정답 라벨이 아닌 확인 대상)
    private static final long CLEAN_ARCHITECTURE_POST = 21;
    // 수정 전 파서가 "Clean Architecture 공부하고 싶어"에서 만들던 조건
    private static final TechCondition BEFORE_FIX = new TechCondition(
            TechCondition.Status.UNKNOWN, TechCondition.Operator.AND, List.of(), List.of("architecture"));

    @Autowired
    StudyPostHybridSearchService hybridSearchService;

    @Test
    void 개념어_질문은_기술_조건으로_관련_글을_제외하지_않는다() {
        List<List<String>> rows = new ArrayList<>();
        for (String[] query : new String[][]{
                {"Clean Architecture 공부하고 싶어", "Clean Architecture"},
                {"클린 아키텍처 공부하고 싶어", "클린 아키텍처"}}) {
            TechCondition condition = TechQueryParser.parse(query[0], query[1]);
            Candidates candidates = hybridSearchService.collectCandidates(query[0], query[1], StudyStatus.RECRUITING);
            List<HybridSearchResult> fused =
                    RrfFusion.fuse(candidates.fulltextIds(), candidates.vectorIds(), RrfFusion.DEFAULT_K);
            List<Long> passing = ids(hybridSearchService.filterValid(fused, StudyStatus.RECRUITING, fused.size(), condition));
            List<Long> top5 = passing.stream().limit(StudyPostHybridSearchService.DEFAULT_TOP_K).toList();
            List<Long> passingBeforeFix = ids(hybridSearchService.filterValid(fused, StudyStatus.RECRUITING, fused.size(), BEFORE_FIX));
            boolean inCandidates = ids(fused).contains(CLEAN_ARCHITECTURE_POST);

            rows.add(List.of(query[0], query[1], condition.status().name(), join(condition.unknownTerms()),
                    join(candidates.fulltextIds()), join(candidates.vectorIds()), String.valueOf(inCandidates),
                    join(passing), join(top5), String.valueOf(passing.contains(CLEAN_ARCHITECTURE_POST)),
                    join(passingBeforeFix), String.valueOf(passingBeforeFix.contains(CLEAN_ARCHITECTURE_POST))));

            assertThat(condition.status()).as(query[0]).isEqualTo(TechCondition.Status.NONE);
            if (inCandidates) {
                assertThat(passing).as("기술 조건으로 21번이 제외되면 안 된다: " + query[0]).contains(CLEAN_ARCHITECTURE_POST);
            }
        }

        CsvReportWriter.writeCsv(CsvReportWriter.defaultOutputDir().resolve("ai-search")
                        .resolve("clean-architecture-check-" + LocalDate.now() + ".csv"),
                List.of("query", "keyword", "condition", "unknown_terms", "fulltext_candidate_ids", "vector_candidate_ids",
                        "post21_in_candidates", "passing_ids", "top5_ids", "post21_passing",
                        "before_fix_passing_ids", "before_fix_post21_passing"),
                rows);
        rows.forEach(row -> System.out.println(String.join(" | ", row)));
    }

    private List<Long> ids(List<HybridSearchResult> results) {
        return results.stream().map(HybridSearchResult::studyPostId).toList();
    }

    private String join(List<?> values) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(";"));
    }
}
