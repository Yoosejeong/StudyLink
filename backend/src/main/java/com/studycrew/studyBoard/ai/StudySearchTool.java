package com.studycrew.studyBoard.ai;

import com.studycrew.studyBoard.ai.hybrid.HybridSearchResult;
import com.studycrew.studyBoard.ai.hybrid.StudyPostSemanticSearchService;
import com.studycrew.studyBoard.ai.hybrid.StudyPostSemanticSearchService.SearchOutcome;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.enums.Category;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class StudySearchTool {
    /** Gemini·Qdrant 장애로 검색하지 못함. 정상 완료(OK·NO_RESULT)가 아니라 다시 검색할 수 있는 상태로 본다 */
    static final String SEARCH_UNAVAILABLE = "SEARCH_UNAVAILABLE";

    private final StudyPostSemanticSearchService searchService;
    private final StudyPostRepository studyPostRepository;

    @Tool(description = "StudyLink DB에서 모집 중인 스터디를 최대 5개 검색합니다. 사용자의 질문 전체는 시스템이 함께 전달하므로 "
            + "keyword에는 질문에서 추출한 핵심 기술 또는 주제만 넣으세요.")
    public SearchResult searchStudies(
            @ToolParam(description = "사용자 질문에서 추출한 2~50자의 핵심 기술 또는 주제 키워드. 예: Java, Spring Boot, 알고리즘") String keyword,
            ToolContext toolContext) {
        AiSearchSession session = session(toolContext);
        if (session != null) {
            session.recordToolCall();
        }
        String normalized = keyword == null ? "" : keyword.trim();
        log.info("AI searchStudies tool called: requestId={}, keyword=\"{}\"", requestId(session), normalized);
        if (normalized.length() < 2 || normalized.length() > 50
                || normalized.replaceAll("[+\\-><()~*\"@]+", " ").isBlank()) {
            log.info("AI searchStudies rejected: requestId={}, invalid keyword", requestId(session));
            return record(session, new SearchResult("INVALID_KEYWORD", "검색어는 공백이나 검색 연산자만으로 구성할 수 없으며 2~50자여야 합니다.", List.of()));
        }
        // Vector 검색에는 Gemini가 바꿔 쓴 문장이 아니라 사용자의 원래 질문을 사용
        String query = session == null ? normalized : session.userMessage();
        return search(query, normalized, session);
    }

    /** 검색(Vector + 기술 조건, Vector 실패 시 FULLTEXT) 후 MySQL로 검증된 모집글만 반환하고, 세션에 후보로 기록한다. */
    public SearchResult search(String query, @Nullable String keyword, @Nullable AiSearchSession session) {
        try {
            SearchOutcome outcome = searchService.searchWithCondition(
                    query, keyword, StudyStatus.RECRUITING, StudyPostSemanticSearchService.DEFAULT_TOP_K);
            if (outcome.condition().status() == TechCondition.Status.AMBIGUOUS) {
                if (session != null) {
                    session.markAmbiguous();
                }
                log.info("AI searchStudies completed: requestId={}, status=AMBIGUOUS", requestId(session));
                return record(session, new SearchResult("AMBIGUOUS", "기술 조건이 불명확합니다. 원하는 기술 조합을 사용자에게 확인하세요.", List.of()));
            }

            if (outcome.searchUnavailable()) {
                log.warn("AI searchStudies completed: requestId={}, status={}", requestId(session), SEARCH_UNAVAILABLE);
                return record(session, new SearchResult(SEARCH_UNAVAILABLE,
                        "검색 서비스에 일시적인 장애가 있어 검색하지 못했습니다. 결과가 없다고 하지 말고 잠시 후 다시 시도하도록 안내하세요.",
                        List.of()));
            }

            List<StudySummary> studies = summaries(outcome.results());
            if (session != null) {
                session.addCandidates(studies);
            }
            log.info("AI searchStudies completed: requestId={}, status={}, condition={}, techIds={}, unknownTerms={}, ids={}",
                    requestId(session), studies.isEmpty() ? "NO_RESULT" : "OK", outcome.condition().status(),
                    outcome.condition().techIds(), outcome.condition().unknownTerms(),
                    studies.stream().map(StudySummary::studyPostId).toList());
            return record(session, studies.isEmpty()
                    ? new SearchResult("NO_RESULT", "조건에 맞는 모집글이 없습니다.", List.of())
                    : new SearchResult("OK", "DB에서 검증된 모집글입니다.", studies));
        } catch (RuntimeException exception) {
            // Tool 예외는 Spring AI가 Gemini에 오류 문구로 전달하므로 세션에 따로 기록해 원인을 구분한다
            if (session != null) {
                session.recordToolFailure();
            }
            log.error("AI searchStudies failed: requestId={}", requestId(session), exception);
            throw exception;
        }
    }

    // Gemini가 Tool 결과를 받은 뒤 실패해도 이 결과를 재사용할 수 있도록 완료 상태를 남긴다
    private SearchResult record(@Nullable AiSearchSession session, SearchResult result) {
        if (session != null) {
            session.recordToolResult(result.status());
        }
        return result;
    }

    private String requestId(@Nullable AiSearchSession session) {
        return session == null ? "-" : session.requestId();
    }

    // 추천에 필요한 최소 정보만 검색 결과 순서대로 전달
    private List<StudySummary> summaries(List<HybridSearchResult> results) {
        if (results.isEmpty()) {
            return List.of();
        }
        Map<Long, StudyPost> posts = studyPostRepository
                .findAllById(results.stream().map(HybridSearchResult::studyPostId).toList()).stream()
                .collect(Collectors.toMap(StudyPost::getId, Function.identity()));
        return results.stream()
                .map(result -> posts.get(result.studyPostId()))
                .filter(Objects::nonNull)
                .map(post -> new StudySummary(post.getId(), post.getTitle(), post.getCategory(), post.getContent()))
                .toList();
    }

    @Nullable
    private AiSearchSession session(@Nullable ToolContext toolContext) {
        if (toolContext == null) {
            return null;
        }
        return toolContext.getContext().get(AiSearchSession.CONTEXT_KEY) instanceof AiSearchSession session ? session : null;
    }

    public record SearchResult(String status, String message, List<StudySummary> studies) {}
    public record StudySummary(Long studyPostId, String title, Category category, String content) {}
}
