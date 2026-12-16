package com.studycrew.studyBoard.ai;

import com.studycrew.studyBoard.ai.StudySearchTool.StudySummary;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * AI 검색 요청 1건 동안 Tool이 반환한 검증된 후보를 모은다.
 * Gemini가 추천한 ID는 이 후보 안에 있을 때만 응답에 포함한다.
 */
public class AiSearchSession {

    static final String CONTEXT_KEY = "aiSearchSession";
    private static final Set<String> COMPLETED_RESULTS = Set.of("OK", "NO_RESULT", "AMBIGUOUS");

    // 로그로 한 요청의 Gemini·Tool·검증 단계를 묶어 보기 위한 식별자 (질문 원문은 로그에 남기지 않음)
    private final String requestId = UUID.randomUUID().toString().substring(0, 8);
    private final String userMessage;
    private final Map<Long, StudySummary> candidates = new LinkedHashMap<>();
    private boolean ambiguous;
    private int toolCalls;
    private int toolFailures;
    // Tool 호출마다 반환한 상태 (실패 원인 로그용)
    private final List<String> toolResults = new ArrayList<>();

    public AiSearchSession(String userMessage) {
        this.userMessage = userMessage;
    }

    public String requestId() {
        return requestId;
    }

    public String userMessage() {
        return userMessage;
    }

    synchronized void addCandidates(Collection<StudySummary> studies) {
        studies.forEach(study -> candidates.putIfAbsent(study.studyPostId(), study));
    }

    synchronized void markAmbiguous() {
        ambiguous = true;
    }

    synchronized void recordToolCall() {
        toolCalls++;
    }

    synchronized void recordToolFailure() {
        toolFailures++;
    }

    synchronized void recordToolResult(String status) {
        toolResults.add(status);
    }

    /**
     * 검색이 장애로 한 번도 이뤄지지 못했는지. 한 번이라도 정상 완료된 검색이 있으면 장애로 보지 않는다
     * (첫 Tool 호출은 장애였지만 다음 호출이 성공한 경우).
     */
    public synchronized boolean isSearchUnavailable() {
        return toolResults.contains(StudySearchTool.SEARCH_UNAVAILABLE) && !hasCompletedSearch();
    }

    /** Tool이 검색을 끝내 검증된 결과를 남겼는지. 키워드 오류, Tool 실행 실패, 검색 장애는 검색하지 않은 것으로 본다. */
    public synchronized boolean hasCompletedSearch() {
        return toolResults.stream().anyMatch(COMPLETED_RESULTS::contains);
    }

    public synchronized List<String> toolResults() {
        return List.copyOf(toolResults);
    }

    // 검색 순위를 유지해야 하므로 순서를 보장하지 않는 Map.copyOf 대신 LinkedHashMap 복사본을 반환
    public synchronized Map<Long, StudySummary> candidates() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(candidates));
    }

    public synchronized boolean isAmbiguous() {
        return ambiguous;
    }

    public synchronized int toolCalls() {
        return toolCalls;
    }

    public synchronized int toolFailures() {
        return toolFailures;
    }

    public Map<String, Object> toolContext() {
        return Map.of(CONTEXT_KEY, this);
    }
}
