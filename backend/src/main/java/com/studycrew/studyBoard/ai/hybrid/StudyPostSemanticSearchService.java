package com.studycrew.studyBoard.ai.hybrid;

import com.studycrew.studyBoard.ai.GeminiHttp;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Status;
import com.studycrew.studyBoard.ai.hybrid.tech.TechConditionMatcher;
import com.studycrew.studyBoard.ai.hybrid.tech.TechQueryParser;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.ai.vector.VectorSearchResult;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 순위는 Vector(자연어 질문) 검색으로 정하고, FULLTEXT(키워드)는 두 경우에만 쓴다.
 * - 대체: Vector 후보가 없을 때(Gemini·Qdrant 장애, app.vector.enabled 미설정) FULLTEXT 결과로 답한다
 * - 보충: 기술 조건이 있는데 조건을 만족하는 글이 모자라면, 같은 조건을 통과한 FULLTEXT 글을 Vector 결과 뒤에 채운다
 * 어느 경로든 기술 조건과 모집 상태는 MySQL 원본으로 다시 검증한다.
 *
 * 처음에는 두 후보를 RRF로 섞었지만, 평가(evaluation-results/expanded-2026-12-14)에서 섞어도 순위 이득이 없고
 * 키워드만 겹치는 글이 올라오는 노이즈가 확인되어 결합을 그만뒀다. 같은 후보로 방식을 비교하는 평가용
 * collectCandidates와 RrfFusion은 남겨 둔다.
 */
@Slf4j
@Service
public class StudyPostSemanticSearchService {

    static final int CANDIDATE_SIZE = 10;
    // 기술 조건이 있으면 조건을 만족하는 글이 의미상 상위 10개 밖에 있을 수 있어 넉넉히 가져와 거른다
    static final int TECH_CANDIDATE_SIZE = 30;
    public static final int DEFAULT_TOP_K = 5;

    private final StudyPostRepository studyPostRepository;
    private final StudyPostVectorService studyPostVectorService;

    @Autowired
    public StudyPostSemanticSearchService(StudyPostRepository studyPostRepository,
                                        ObjectProvider<StudyPostVectorService> studyPostVectorService) {
        this(studyPostRepository, studyPostVectorService.getIfAvailable());
    }

    public StudyPostSemanticSearchService(StudyPostRepository studyPostRepository,
                                        @Nullable StudyPostVectorService studyPostVectorService) {
        this.studyPostRepository = studyPostRepository;
        this.studyPostVectorService = studyPostVectorService;
    }

    public List<HybridSearchResult> search(String query, String keyword, StudyStatus status, int topK) {
        return searchWithCondition(query, keyword, status, topK).results();
    }

    /**
     * 질문의 기술 조건을 함께 반환한다. 조건이 있으면 조건을 만족하는 글만 남기고, 조건을 만족하지 않는 글로
     * 부족한 수를 채우지 않는다. AMBIGUOUS면 의도를 확정할 수 없어 검색하지 않고 빈 결과를 반환한다.
     */
    public SearchOutcome searchWithCondition(String query, String keyword, StudyStatus status, int topK) {
        TechCondition condition = TechQueryParser.parse(query, keyword);
        if (condition.status() == Status.AMBIGUOUS) {
            log.info("검색: 기술 조건이 불명확해 결과를 반환하지 않습니다. condition={}", condition);
            return new SearchOutcome(List.of(), condition);
        }
        int candidateSize = condition.filtersResults() ? TECH_CANDIDATE_SIZE : CANDIDATE_SIZE;
        Fetched vector = vectorCandidates(query, status, candidateSize);
        List<Long> vectorIds = vector.ids();
        List<Long> fulltextIds = List.of();
        String source;
        List<HybridSearchResult> results;
        boolean searchUnavailable = false;
        if (vectorIds.isEmpty()) {
            source = "FULLTEXT_FALLBACK";
            Fetched fulltext = fulltextCandidates(keyword, status, candidateSize);
            fulltextIds = fulltext.ids();
            results = filterValid(fulltextRanked(fulltextIds), status, topK, condition);
            // Vector가 실패했는데 FULLTEXT도 돌지 못했으면(키워드 없음·FULLTEXT 실패) "결과 없음"이 아니라 검색 불가다
            searchUnavailable = vector.failed() && (isBlank(keyword) || fulltext.failed());
            if (searchUnavailable) {
                source = "UNAVAILABLE";
            }
        } else {
            source = "VECTOR";
            results = filterValid(RrfFusion.fuse(List.of(), vectorIds, RrfFusion.DEFAULT_K), status, topK, condition);
            if (condition.filtersResults() && results.size() < topK) {
                fulltextIds = fulltextCandidates(keyword, status, candidateSize).ids();
                List<HybridSearchResult> supplement =
                        filterValid(fulltextRanked(fulltextIds), status, candidateSize, condition);
                int before = results.size();
                results = appendMissing(results, supplement, topK);
                if (results.size() > before) {
                    source = "VECTOR+FULLTEXT_SUPPLEMENT";
                }
            }
        }
        log.info("검색: source={}, condition={}, vectorEnabled={}, vectorIds={}, fulltextIds={}, resultIds={}",
                source, condition.status(), studyPostVectorService != null,
                vectorIds, fulltextIds, results.stream().map(HybridSearchResult::studyPostId).toList());
        return new SearchOutcome(results, condition, searchUnavailable);
    }

    // 평가용: 같은 후보로 Vector·FULLTEXT·RRF 결합 방식을 비교할 수 있게 두 후보를 모두 조회한다.
    // 저장된 평가 후보와 같은 조건(각 10개, 모집 상태 필터 없음)을 유지한다.
    public Candidates collectCandidates(String query, String keyword, StudyStatus status) {
        return new Candidates(fulltextCandidates(keyword, status, CANDIDATE_SIZE).ids(),
                vectorCandidates(query, null, CANDIDATE_SIZE).ids());
    }

    private static List<HybridSearchResult> fulltextRanked(List<Long> fulltextIds) {
        return RrfFusion.fuse(fulltextIds, List.of(), RrfFusion.DEFAULT_K);
    }

    // Vector 결과 순서를 유지한 채, 아직 없는 글만 뒤에 topK개까지 붙인다
    private static List<HybridSearchResult> appendMissing(List<HybridSearchResult> base,
                                                          List<HybridSearchResult> supplement, int topK) {
        Set<Long> seen = new HashSet<>();
        List<HybridSearchResult> merged = new ArrayList<>();
        for (HybridSearchResult result : base) {
            if (seen.add(result.studyPostId())) {
                merged.add(result);
            }
        }
        for (HybridSearchResult result : supplement) {
            if (merged.size() >= topK) {
                break;
            }
            if (seen.add(result.studyPostId())) {
                merged.add(result);
            }
        }
        return List.copyOf(merged);
    }

    public List<HybridSearchResult> filterValid(List<HybridSearchResult> fused, StudyStatus status, int topK) {
        return filterValid(fused, status, topK, TechCondition.none());
    }

    public List<HybridSearchResult> filterValid(List<HybridSearchResult> fused, StudyStatus status, int topK,
                                                TechCondition condition) {
        if (fused.isEmpty()) {
            return List.of();
        }
        List<Long> ids = fused.stream().map(HybridSearchResult::studyPostId).toList();
        Set<Long> validIds = condition.filtersResults() ? validIdsMatching(ids, status, condition) : validIds(ids, status);
        return fused.stream()
                .filter(result -> validIds.contains(result.studyPostId()))
                .limit(topK)
                .toList();
    }

    private Fetched fulltextCandidates(String keyword, StudyStatus status, int size) {
        if (isBlank(keyword)) {
            return Fetched.of(List.of());
        }
        try {
            return Fetched.of(studyPostRepository.findFulltextIdsByRelevance(keyword, status, size));
        } catch (RuntimeException e) {
            log.warn("검색: FULLTEXT 검색 실패, FULLTEXT 결과 없이 진행합니다. cause={}", e.toString());
            return Fetched.FAILED;
        }
    }

    // Vector 검색이 꺼진 환경(서비스 없음)은 실패가 아니라 FULLTEXT만 쓰는 정상 설정으로 본다
    private Fetched vectorCandidates(String query, @Nullable StudyStatus status, int size) {
        if (studyPostVectorService == null || isBlank(query)) {
            return Fetched.of(List.of());
        }
        try {
            return Fetched.of(studyPostVectorService.search(query, size, status).stream()
                    .map(VectorSearchResult::studyPostId)
                    .toList());
        } catch (RuntimeException e) {
            log.warn("검색: Vector 검색 실패, FULLTEXT로 대체합니다. vectorFallback={}, cause={}",
                    GeminiHttp.isTimeout(e) ? "TIMEOUT" : "ERROR", e.toString());
            return Fetched.FAILED;
        }
    }

    // Qdrant에는 삭제·마감 이후 갱신되지 않은 벡터가 남을 수 있어 MySQL 원본으로 다시 확인
    private Set<Long> validIds(List<Long> ids, StudyStatus status) {
        return studyPostRepository.findAllById(ids).stream()
                .filter(post -> !post.isDeleted())
                .filter(post -> status == null || post.getStudyStatus() == status)
                .map(StudyPost::getId)
                .collect(Collectors.toSet());
    }

    // 태그는 선택 입력이라 없어도 제목·본문만으로 조건을 만족할 수 있다
    private Set<Long> validIdsMatching(List<Long> ids, StudyStatus status, TechCondition condition) {
        return studyPostRepository.findWithTagsByIdIn(ids).stream()
                .filter(post -> !post.isDeleted())
                .filter(post -> status == null || post.getStudyStatus() == status)
                .filter(post -> TechConditionMatcher.matches(condition, searchableText(post)))
                .map(StudyPost::getId)
                .collect(Collectors.toSet());
    }

    static String searchableText(StudyPost post) {
        String tags = post.getPostTags().stream()
                .map(postTag -> postTag.getTag().getName())
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" "));
        return String.join("\n", Objects.toString(post.getTitle(), ""), Objects.toString(post.getContent(), ""), tags);
    }

    /**
     * @param searchUnavailable Vector 검색이 실패했고 FULLTEXT로도 대체하지 못해 검색 자체를 하지 못함.
     *                          결과가 비어 있어도 "조건에 맞는 글 없음"과 구분해야 한다.
     */
    public record SearchOutcome(List<HybridSearchResult> results, TechCondition condition, boolean searchUnavailable) {
        public SearchOutcome(List<HybridSearchResult> results, TechCondition condition) {
            this(results, condition, false);
        }
    }

    /** 후보 조회 결과. failed는 조회 중 예외가 난 경우 (조회하지 않은 경우와 구분) */
    private record Fetched(List<Long> ids, boolean failed) {
        static final Fetched FAILED = new Fetched(List.of(), true);

        static Fetched of(List<Long> ids) {
            return new Fetched(ids, false);
        }
    }

    private static boolean isBlank(@Nullable String text) {
        return text == null || text.isBlank();
    }

    /** 각 검색의 후보 ID (순서 = 순위) */
    public record Candidates(List<Long> fulltextIds, List<Long> vectorIds) {}
}
