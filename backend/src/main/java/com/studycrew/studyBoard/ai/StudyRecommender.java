package com.studycrew.studyBoard.ai;

import java.util.List;

/** 사용자 질문으로 검색 Tool을 호출하고 추천 결과를 구조화해 반환하는 LLM 호출부 */
public interface StudyRecommender {

    AiRecommendation recommend(AiSearchSession session);

    /**
     * Gemini가 반환하는 추천 결과. studyPostId는 Spring에서 검증된 후보인지 다시 확인한다.
     */
    record AiRecommendation(String message, List<Pick> recommendations) {
        public record Pick(Long studyPostId, String reason) {}
    }
}
