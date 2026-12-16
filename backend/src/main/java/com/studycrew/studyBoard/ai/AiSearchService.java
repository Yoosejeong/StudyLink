package com.studycrew.studyBoard.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.studycrew.studyBoard.ai.AiSearchResponse.Recommendation;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation.Pick;
import com.studycrew.studyBoard.ai.StudySearchTool.StudySummary;
import com.studycrew.studyBoard.ai.hybrid.StudyPostSemanticSearchService;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition;
import com.studycrew.studyBoard.ai.hybrid.tech.TechQueryParser;
import com.studycrew.studyBoard.ai.ratelimit.AiSearchRateLimiter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * AI 검색 요청 처리. 로그에는 질문 원문 대신 요청 ID와 질문 길이만 남긴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiSearchService {

    private final StudyRecommender studyRecommender;
    private final StudySearchTool studySearchTool;
    private final AiSearchRateLimiter aiSearchRateLimiter;

    public AiSearchResponse search(String email, String message) {
        AiSearchSession session = new AiSearchSession(message);
        // 기술 조건이 불명확하면 Gemini를 호출하지 않고 조건 확인을 요청
        TechCondition condition = TechQueryParser.parse(message);
        log.info("AI search started: requestId={}, messageLength={}, techCondition={}",
                session.requestId(), message.length(), condition.status());
        if (condition.status() == TechCondition.Status.AMBIGUOUS) {
            return finish(session, AiSearchResponse.needsClarification(), "AMBIGUOUS_QUERY", false);
        }

        // 대체 검색도 Gemini Embedding을 호출하므로, 거절이 아래 Gemini 예외 처리로 들어가지 않도록 try 밖에서 확인
        aiSearchRateLimiter.acquire(email);

        AiRecommendation recommendation;
        long start = System.currentTimeMillis();
        try {
            recommendation = studyRecommender.recommend(session);
            log.info("AI search Gemini chat completed: requestId={}, elapsedMs={}, toolCalls={}, toolFailures={}",
                    session.requestId(), System.currentTimeMillis() - start, session.toolCalls(), session.toolFailures());
        } catch (RuntimeException e) {
            // Tool이 검색을 끝냈다면 Tool 호출 이후(추천 생성 단계)의 실패이므로 검증된 결과를 재사용한다
            boolean afterTool = session.hasCompletedSearch();
            String cause = failureKind(e) + (afterTool ? "_AFTER_TOOL" : "_BEFORE_TOOL");
            log.warn("AI search Gemini chat failed: requestId={}, cause={}, elapsedMs={}, toolCalls={}, toolResults={}, exception={}",
                    session.requestId(), cause, System.currentTimeMillis() - start, session.toolCalls(),
                    session.toolResults(), exceptionChain(e));
            return afterTool
                    ? fromCompletedSearch(session, cause)
                    : searchWithoutRecommender(message, condition, session, cause);
        }
        return verify(recommendation, session);
    }

    private String failureKind(RuntimeException e) {
        if (GeminiHttp.isTimeout(e)) {
            return "GEMINI_TIMEOUT";
        }
        return isResponseParseFailure(e) ? "GEMINI_RESPONSE_PARSE_FAILED" : "GEMINI_CALL_FAILED";
    }

    // 이미 Tool이 MySQL로 검증한 결과를 그대로 사용하고 다시 검색하지 않는다 (추천 이유 없음)
    private AiSearchResponse fromCompletedSearch(AiSearchSession session, String cause) {
        Map<Long, StudySummary> candidates = session.candidates();
        if (!candidates.isEmpty()) {
            return finish(session, AiSearchResponse.searchResultsOnly(candidates.values()), cause, true);
        }
        return session.isAmbiguous()
                ? finish(session, AiSearchResponse.needsClarification(), cause, true)
                : finish(session, emptyResult(session), cause, true);
    }

    // Gemini가 추천한 ID 중 이번 요청에서 Tool이 반환한 검증된 후보만 남긴다
    private AiSearchResponse verify(AiRecommendation recommendation, AiSearchSession session) {
        Map<Long, StudySummary> candidates = session.candidates();
        List<Pick> picks = recommendation == null || recommendation.recommendations() == null
                ? List.of() : recommendation.recommendations();
        log.info("AI search verify: requestId={}, candidateIds={}, geminiPickedIds={}", session.requestId(),
                candidates.keySet(), picks.stream().filter(Objects::nonNull).map(Pick::studyPostId).toList());

        if (candidates.isEmpty()) {
            if (session.isAmbiguous()) {
                return finish(session, AiSearchResponse.needsClarification(), "AMBIGUOUS_TOOL_RESULT", true);
            }
            String cause = session.toolCalls() == 0 ? "TOOL_NOT_CALLED"
                    : session.toolFailures() > 0 ? "TOOL_FAILED"
                    : session.isSearchUnavailable() ? "SEARCH_UNAVAILABLE" : "NO_MATCHING_POSTS";
            return finish(session, emptyResult(session), cause, true);
        }

        Map<Long, Recommendation> verified = new LinkedHashMap<>();
        List<Long> rejected = new ArrayList<>();
        for (Pick pick : picks.stream().filter(Objects::nonNull).toList()) {
            StudySummary study = candidates.get(pick.studyPostId());
            if (study == null) {
                rejected.add(pick.studyPostId());
                continue;
            }
            verified.putIfAbsent(study.studyPostId(), Recommendation.of(study, pick.reason()));
        }
        if (!rejected.isEmpty()) {
            log.warn("AI search rejected ids not in verified candidates: requestId={}, rejectedIds={}",
                    session.requestId(), rejected);
        }

        if (verified.isEmpty()) {
            return finish(session, AiSearchResponse.searchResultsOnly(candidates.values()), "NO_VALID_RECOMMENDATION", true);
        }
        return finish(session, AiSearchResponse.recommended(verified.values().stream()
                .limit(StudyPostSemanticSearchService.DEFAULT_TOP_K).toList()), "OK", true);
    }

    // Gemini 추천 없이 검색만 수행. 키워드를 추출할 수 없으므로 기술 조건이 있을 때만 질문 전체를 FULLTEXT에 사용
    private AiSearchResponse searchWithoutRecommender(String message, TechCondition condition, AiSearchSession session,
                                                      String cause) {
        String keyword = condition.filtersResults() ? message : null;
        studySearchTool.search(message, keyword, session);
        Map<Long, StudySummary> candidates = session.candidates();
        return candidates.isEmpty()
                ? finish(session, emptyResult(session), cause, true)
                : finish(session, AiSearchResponse.searchResultsOnly(candidates.values()), cause, true);
    }

    // 후보가 없을 때: 검색이 장애로 이뤄지지 못했으면 "결과 없음"으로 안내하지 않는다
    private AiSearchResponse emptyResult(AiSearchSession session) {
        return session.isSearchUnavailable() ? AiSearchResponse.searchUnavailable() : AiSearchResponse.noResult();
    }

    private AiSearchResponse finish(AiSearchSession session, AiSearchResponse response, String cause, boolean geminiCalled) {
        log.info("AI search finished: requestId={}, status={}, cause={}, geminiChatCalled={}, toolCalls={}, finalIds={}",
                session.requestId(), response.status(), cause, geminiCalled, session.toolCalls(),
                response.recommendations().stream().map(Recommendation::studyPostId).toList());
        return response;
    }

    private boolean isResponseParseFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof JsonProcessingException) {
                return true;
            }
        }
        return false;
    }

    // 예외 클래스와 메시지 앞부분만 기록 (API 키는 예외 메시지에 포함되지 않음)
    private String exceptionChain(Throwable e) {
        List<String> chain = new ArrayList<>();
        for (Throwable t = e; t != null && chain.size() < 4; t = t.getCause()) {
            String message = t.getMessage() == null ? "" : t.getMessage();
            chain.add(t.getClass().getSimpleName() + ": " + (message.length() > 200 ? message.substring(0, 200) + "..." : message));
        }
        return String.join(" <- ", chain);
    }
}
