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

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * FULLTEXT(키워드)와 Vector(자연어 질문) 후보를 RRF로 합친다.
 * 한쪽 검색이 실패하면 다른 쪽 결과만으로 결합한다. Vector 검색이 꺼진 환경(app.vector.enabled 미설정)에서는
 * FULLTEXT 결과만 사용하고, 기술 조건과 모집 상태 검증은 그대로 적용한다.
 */
@Slf4j
@Service
public class StudyPostHybridSearchService {

    static final int CANDIDATE_SIZE = 10;
    public static final int DEFAULT_TOP_K = 5;

    private final StudyPostRepository studyPostRepository;
    private final StudyPostVectorService studyPostVectorService;

    @Autowired
    public StudyPostHybridSearchService(StudyPostRepository studyPostRepository,
                                        ObjectProvider<StudyPostVectorService> studyPostVectorService) {
        this(studyPostRepository, studyPostVectorService.getIfAvailable());
    }

    public StudyPostHybridSearchService(StudyPostRepository studyPostRepository,
                                        @Nullable StudyPostVectorService studyPostVectorService) {
        this.studyPostRepository = studyPostRepository;
        this.studyPostVectorService = studyPostVectorService;
    }

    public List<HybridSearchResult> search(String query, String keyword, StudyStatus status, int topK) {
        return searchWithCondition(query, keyword, status, topK).results();
    }

    /**
     * 질문의 기술 조건을 함께 반환한다. 조건이 있으면 조건을 만족하는 글만 남기고 부족한 수를 채우지 않는다.
     * AMBIGUOUS면 의도를 확정할 수 없어 검색하지 않고 빈 결과를 반환한다.
     */
    public HybridSearchOutcome searchWithCondition(String query, String keyword, StudyStatus status, int topK) {
        TechCondition condition = TechQueryParser.parse(query, keyword);
        if (condition.status() == Status.AMBIGUOUS) {
            log.info("Hybrid 검색: 기술 조건이 불명확해 결과를 반환하지 않습니다. condition={}", condition);
            return new HybridSearchOutcome(List.of(), condition);
        }
        Candidates candidates = collectCandidates(query, keyword, status);
        List<HybridSearchResult> fused =
                RrfFusion.fuse(candidates.fulltextIds(), candidates.vectorIds(), RrfFusion.DEFAULT_K);
        List<HybridSearchResult> results = filterValid(fused, status, topK, condition);
        log.info("Hybrid 검색: condition={}, vectorEnabled={}, fulltextIds={}, vectorIds={}, resultIds={}",
                condition.status(), studyPostVectorService != null, candidates.fulltextIds(), candidates.vectorIds(),
                results.stream().map(HybridSearchResult::studyPostId).toList());
        return new HybridSearchOutcome(results, condition);
    }

    // 후보 조회와 결합을 나눠, 같은 후보로 RRF 설정만 바꿔 비교할 수 있게 한다
    public Candidates collectCandidates(String query, String keyword, StudyStatus status) {
        return new Candidates(fulltextCandidates(keyword, status), vectorCandidates(query));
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

    private List<Long> fulltextCandidates(String keyword, StudyStatus status) {
        if (keyword == null || keyword.isBlank()) {
            return List.of();
        }
        try {
            return studyPostRepository.findFulltextIdsByRelevance(keyword, status, CANDIDATE_SIZE);
        } catch (RuntimeException e) {
            log.warn("Hybrid 검색: FULLTEXT 검색 실패, Vector 결과만 사용합니다. cause={}", e.toString());
            return List.of();
        }
    }

    private List<Long> vectorCandidates(String query) {
        if (studyPostVectorService == null || query == null || query.isBlank()) {
            return List.of();
        }
        try {
            return studyPostVectorService.search(query, CANDIDATE_SIZE).stream()
                    .map(VectorSearchResult::studyPostId)
                    .toList();
        } catch (RuntimeException e) {
            log.warn("Hybrid 검색: Vector 검색 실패, FULLTEXT 결과만 사용합니다. vectorFallback={}, cause={}",
                    GeminiHttp.isTimeout(e) ? "TIMEOUT" : "ERROR", e.toString());
            return List.of();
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

    public record HybridSearchOutcome(List<HybridSearchResult> results, TechCondition condition) {}

    /** 각 검색의 후보 ID (순서 = 순위) */
    public record Candidates(List<Long> fulltextIds, List<Long> vectorIds) {}
}
