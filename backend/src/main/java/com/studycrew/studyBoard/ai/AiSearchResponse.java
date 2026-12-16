package com.studycrew.studyBoard.ai;

import com.studycrew.studyBoard.ai.hybrid.StudyPostSemanticSearchService;
import com.studycrew.studyBoard.ai.StudySearchTool.StudySummary;
import com.studycrew.studyBoard.enums.Category;

import java.util.Collection;
import java.util.List;

/**
 * AI 검색 응답. 모집글 정보(제목·카테고리)는 Gemini가 아니라 DB에서 검증된 값을 사용한다.
 */
public record AiSearchResponse(Status status, String message, List<Recommendation> recommendations) {

    public enum Status {
        /** Gemini 추천 중 검증된 후보에 있는 글만 추천 이유와 함께 반환 */
        RECOMMENDED,
        /** 조건에 맞는 모집글 없음 */
        NO_RESULT,
        /** 기술 조건이 불명확해 추천하지 않음 */
        NEEDS_CLARIFICATION,
        /** Gemini 오류 또는 유효한 추천이 없어 검증된 검색 결과만 반환 (추천 이유 없음) */
        SEARCH_RESULTS_ONLY,
        /** Gemini·Qdrant 장애로 검색 자체를 하지 못함. 결과 없음(NO_RESULT)과 구분해 다시 시도를 안내한다 */
        SEARCH_UNAVAILABLE
    }

    public record Recommendation(Long studyPostId, String title, Category category, String reason) {

        static Recommendation of(StudySummary study, String reason) {
            return new Recommendation(study.studyPostId(), study.title(), study.category(), reason);
        }
    }

    static AiSearchResponse recommended(List<Recommendation> recommendations) {
        return new AiSearchResponse(Status.RECOMMENDED, "조건에 맞는 스터디를 추천합니다.", recommendations);
    }

    static AiSearchResponse noResult() {
        return new AiSearchResponse(Status.NO_RESULT, "조건에 맞는 모집 중인 스터디를 찾지 못했습니다.", List.of());
    }

    static AiSearchResponse searchUnavailable() {
        return new AiSearchResponse(Status.SEARCH_UNAVAILABLE,
                "검색 서비스에 일시적인 문제가 있어요. 잠시 후 다시 시도해 주세요.", List.of());
    }

    static AiSearchResponse needsClarification() {
        return new AiSearchResponse(Status.NEEDS_CLARIFICATION,
                "원하는 기술 조건을 명확히 알려주세요. 예: \"React와 TypeScript 모두\" 또는 \"Vue 또는 Svelte\"", List.of());
    }

    // Tool이 여러 번 호출되면 후보가 5개를 넘게 쌓이므로, 추천(RECOMMENDED)과 같이 먼저 찾은 순서대로 5개만 보여준다
    static AiSearchResponse searchResultsOnly(Collection<StudySummary> studies) {
        return new AiSearchResponse(Status.SEARCH_RESULTS_ONLY, "AI 추천 이유를 만들지 못해 검색 결과를 그대로 보여드립니다.",
                studies.stream().limit(StudyPostSemanticSearchService.DEFAULT_TOP_K)
                        .map(study -> Recommendation.of(study, null)).toList());
    }
}
