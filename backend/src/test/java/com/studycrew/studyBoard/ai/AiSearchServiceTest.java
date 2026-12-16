package com.studycrew.studyBoard.ai;

import com.fasterxml.jackson.core.JsonParseException;
import com.studycrew.studyBoard.ai.AiSearchResponse.Recommendation;
import com.studycrew.studyBoard.ai.AiSearchResponse.Status;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation.Pick;
import com.studycrew.studyBoard.ai.StudySearchTool.StudySummary;
import com.studycrew.studyBoard.ai.ratelimit.AiRateLimitExceededException;
import com.studycrew.studyBoard.ai.ratelimit.AiRateLimitScope;
import com.studycrew.studyBoard.ai.ratelimit.AiSearchRateLimiter;
import com.studycrew.studyBoard.apiPayload.code.status.ErrorStatus;
import com.studycrew.studyBoard.apiPayload.exception.GeneralException;
import com.studycrew.studyBoard.enums.Category;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(OutputCaptureExtension.class)
class AiSearchServiceTest {

    private static final StudySummary JAVA = new StudySummary(1L, "Java 백엔드 스터디", Category.BACKEND, "자바로 서버를 만듭니다.");
    private static final StudySummary SPRING = new StudySummary(2L, "Spring 실습", Category.BACKEND, "Java Spring 프로젝트");

    private static final String USER = "user@test.com";

    private StudySearchTool searchTool;
    private AiSearchRateLimiter rateLimiter;
    private final AtomicInteger recommenderCalls = new AtomicInteger();

    @BeforeEach
    void setUp() {
        searchTool = mock(StudySearchTool.class);
        rateLimiter = mock(AiSearchRateLimiter.class);
        recommenderCalls.set(0);
    }

    @Test
    void 기술_조건이_불명확하면_Gemini를_호출하지_않고_조건_확인을_요청한다() {
        AiSearchResponse response = service(session -> null).search(USER, "Java와 Kotlin 또는 React 스터디");

        assertThat(response.status()).isEqualTo(Status.NEEDS_CLARIFICATION);
        assertThat(response.recommendations()).isEmpty();
        assertThat(recommenderCalls.get()).isZero();
    }

    @Test
    void 검증된_후보에_있는_글만_DB_정보와_Gemini_추천_이유로_반환한다() {
        AiSearchResponse response = service(session -> {
            session.addCandidates(List.of(JAVA, SPRING));
            return new AiRecommendation("추천합니다", List.of(new Pick(2L, "Spring 실습이 있어요"), new Pick(1L, "자바 서버")));
        }).search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.RECOMMENDED);
        assertThat(response.recommendations()).containsExactly(
                new Recommendation(2L, "Spring 실습", Category.BACKEND, "Spring 실습이 있어요"),
                new Recommendation(1L, "Java 백엔드 스터디", Category.BACKEND, "자바 서버"));
    }

    @Test
    void Gemini가_후보에_없는_ID를_추천하면_제외한다() {
        AiSearchResponse response = service(session -> {
            session.addCandidates(List.of(JAVA));
            return new AiRecommendation("추천", List.of(new Pick(999L, "지어낸 글"), new Pick(1L, "자바"), new Pick(1L, "중복")));
        }).search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.RECOMMENDED);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L);
        assertThat(response.recommendations().get(0).reason()).isEqualTo("자바");
    }

    @Test
    void 유효한_추천이_하나도_없으면_검증된_검색_결과만_반환한다() {
        AiSearchResponse response = service(session -> {
            session.addCandidates(List.of(JAVA, SPRING));
            return new AiRecommendation("추천", List.of(new Pick(999L, "지어낸 글")));
        }).search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L, 2L);
        assertThat(response.recommendations()).allSatisfy(r -> assertThat(r.reason()).isNull());
    }

    @Test
    void Gemini_응답이_비어도_검증된_검색_결과를_반환한다() {
        assertThat(service(session -> {
            session.addCandidates(List.of(JAVA));
            return null;
        }).search(USER, "Java 스터디").status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);

        assertThat(service(session -> {
            session.addCandidates(List.of(JAVA));
            return new AiRecommendation("추천", null);
        }).search(USER, "Java 스터디").status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
    }

    @Test
    void 검색_결과가_없으면_Gemini가_추천해도_결과_없음이다() {
        AiSearchResponse response = service(session ->
                new AiRecommendation("Rust 스터디를 추천합니다", List.of(new Pick(7L, "Rust 입문")))
        ).search(USER, "Rust 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.NO_RESULT);
        assertThat(response.recommendations()).isEmpty();
    }

    @Test
    void Tool이_AMBIGUOUS를_반환하고_후보가_없으면_조건_확인을_요청한다() {
        AiSearchResponse response = service(session -> {
            session.markAmbiguous();
            return new AiRecommendation("어떤 조합인가요?", List.of());
        }).search(USER, "React Vue 스터디");

        assertThat(response.status()).isEqualTo(Status.NEEDS_CLARIFICATION);
    }

    @Test
    void 추천은_최대_5개까지만_반환한다() {
        List<StudySummary> studies = List.of(1L, 2L, 3L, 4L, 5L, 6L).stream()
                .map(id -> new StudySummary(id, "Java " + id, Category.BACKEND, "")).toList();
        AiSearchResponse response = service(session -> {
            session.addCandidates(studies);
            return new AiRecommendation("추천", studies.stream().map(s -> new Pick(s.studyPostId(), "이유")).toList());
        }).search(USER, "Java 스터디");

        assertThat(response.recommendations()).hasSize(5);
    }

    @Test
    void Gemini_오류면_기술_조건이_있는_질문은_질문_전체를_키워드로_검증된_검색_결과를_반환한다() {
        doAnswer(invocation -> {
            invocation.<AiSearchSession>getArgument(2).addCandidates(List.of(JAVA));
            return null;
        }).when(searchTool).search(anyString(), any(), any());

        AiSearchResponse response = failingService().search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L);
        verify(searchTool).search(eq("Java 스터디 찾아줘"), eq("Java 스터디 찾아줘"), any());
    }

    @Test
    void Gemini_오류면_기술_조건이_없는_질문은_FULLTEXT_키워드_없이_검색한다() {
        AiSearchResponse response = failingService().search(USER, "서버 개발 프로젝트 하고 싶어");

        assertThat(response.status()).isEqualTo(Status.NO_RESULT);
        verify(searchTool).search(eq("서버 개발 프로젝트 하고 싶어"), isNull(), any());
    }

    @Test
    void 불명확한_질문은_Gemini_오류_대체_검색도_하지_않는다() {
        failingService().search(USER, "Java와 Kotlin 또는 React 스터디");

        verify(searchTool, never()).search(anyString(), any(), any());
    }

    @Test
    void Tool_호출_전_timeout이면_대체_검색을_실행하고_원인을_BEFORE_TOOL로_남긴다(CapturedOutput output) {
        doAnswer(invocation -> {
            invocation.<AiSearchSession>getArgument(2).addCandidates(List.of(JAVA));
            return null;
        }).when(searchTool).search(anyString(), any(), any());

        AiSearchResponse response = service(session -> { throw timeout(); }).search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        verify(searchTool, times(1)).search(anyString(), any(), any());
        assertThat(output).contains("cause=GEMINI_TIMEOUT_BEFORE_TOOL");
    }

    @Test
    void Tool이_검색을_완료한_뒤_timeout이면_다시_검색하지_않고_검증된_후보를_순서대로_반환한다(CapturedOutput output) {
        AiSearchResponse response = service(session -> {
            completeToolSearch(session, "OK", JAVA, SPRING);
            throw timeout();
        }).search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L, 2L);
        assertThat(response.recommendations()).allSatisfy(r -> assertThat(r.reason()).isNull());
        verify(searchTool, never()).search(anyString(), any(), any());
        assertThat(output).contains("cause=GEMINI_TIMEOUT_AFTER_TOOL");
    }

    @Test
    void Tool이_여러_번_호출돼_후보가_쌓여도_검색_결과만_보여줄_때_먼저_찾은_5개만_반환한다() {
        // Gemini가 키워드를 바꿔 Tool을 두 번 부르면 후보가 10개 쌓인다. 예전에는 10개를 모두 보여줬다 (#70)
        StudySummary[] first = studies(1, 5);
        StudySummary[] second = studies(6, 10);
        AiSearchResponse response = service(session -> {
            completeToolSearch(session, "OK", first);
            completeToolSearch(session, "OK", second);
            throw timeout();
        }).search(USER, "React나 프론트엔드 스터디");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    void 유효한_추천이_없어_검색_결과만_보여줄_때도_5개까지만_반환한다() {
        AiSearchResponse response = service(session -> {
            completeToolSearch(session, "OK", studies(1, 10));
            return new AiRecommendation("추천", List.of(new Pick(999L, "후보에 없는 글")));
        }).search(USER, "Java 스터디");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(response.recommendations()).hasSize(5);
    }

    private StudySummary[] studies(long from, long to) {
        return java.util.stream.LongStream.rangeClosed(from, to)
                .mapToObj(id -> new StudySummary(id, "스터디 " + id, Category.FRONTEND, ""))
                .toArray(StudySummary[]::new);
    }

    @Test
    void Tool이_결과_없음으로_완료한_뒤_timeout이면_다시_검색하지_않고_결과_없음이다() {
        AiSearchResponse response = service(session -> {
            completeToolSearch(session, "NO_RESULT");
            throw timeout();
        }).search(USER, "Rust 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.NO_RESULT);
        verify(searchTool, never()).search(anyString(), any(), any());
    }

    @Test
    void Tool이_조건_불명확으로_완료한_뒤_timeout이면_조건_확인을_요청한다() {
        AiSearchResponse response = service(session -> {
            session.recordToolCall();
            session.markAmbiguous();
            session.recordToolResult("AMBIGUOUS");
            throw timeout();
        }).search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.NEEDS_CLARIFICATION);
        verify(searchTool, never()).search(anyString(), any(), any());
    }

    @Test
    void Tool이_호출됐지만_키워드_오류나_실행_실패로_검색을_완료하지_못했으면_Tool_호출_전과_같이_대체_검색한다(CapturedOutput output) {
        AiSearchResponse response = service(session -> {
            session.recordToolCall();
            session.recordToolResult("INVALID_KEYWORD");
            session.recordToolCall();
            session.recordToolFailure();
            throw timeout();
        }).search(USER, "Java 스터디 찾아줘");

        verify(searchTool, times(1)).search(anyString(), any(), any());
        assertThat(response.status()).isEqualTo(Status.NO_RESULT);
        assertThat(output).contains("cause=GEMINI_TIMEOUT_BEFORE_TOOL");
    }

    @Test
    void Tool_호출_후_응답_파싱_실패도_검증된_후보를_재사용하고_timeout과_구분한다(CapturedOutput output) {
        AiSearchResponse response = service(session -> {
            completeToolSearch(session, "OK", JAVA);
            throw new IllegalStateException("parse", new JsonParseException(null, "bad json"));
        }).search(USER, "Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        verify(searchTool, never()).search(anyString(), any(), any());
        assertThat(output).contains("cause=GEMINI_RESPONSE_PARSE_FAILED_AFTER_TOOL").doesNotContain("GEMINI_TIMEOUT");
    }

    @Test
    void timeout이_아닌_호출_오류는_GEMINI_CALL_FAILED로_구분한다(CapturedOutput output) {
        service(session -> { throw new IllegalStateException("503 UNAVAILABLE"); }).search(USER, "Java 스터디 찾아줘");

        assertThat(output).contains("cause=GEMINI_CALL_FAILED_BEFORE_TOOL").doesNotContain("GEMINI_TIMEOUT");
    }

    // google-genai SDK는 OkHttp timeout(InterruptedIOException)을 감싼 예외를 던진다
    private RuntimeException timeout() {
        return new IllegalStateException("Gemini call failed", new InterruptedIOException("timeout"));
    }

    private void completeToolSearch(AiSearchSession session, String status, StudySummary... studies) {
        session.recordToolCall();
        session.addCandidates(List.of(studies));
        session.recordToolResult(status);
    }

    @Test
    void 기술_조건이_불명확한_요청은_호출_한도를_차감하지_않는다() {
        service(session -> null).search(USER, "Java와 Kotlin 또는 React 스터디");

        verifyNoInteractions(rateLimiter);
    }

    @Test
    void 호출_한도를_Gemini_호출_전에_확인한다() {
        service(session -> {
            verify(rateLimiter).acquire(USER);
            return null;
        }).search(USER, "Java 스터디 찾아줘");

        assertThat(recommenderCalls).hasValue(1);
    }

    @Test
    void 한도를_초과하면_Gemini와_대체_검색을_호출하지_않는다() {
        doThrow(new AiRateLimitExceededException(AiRateLimitScope.USER_MINUTE, 10)).when(rateLimiter).acquire(USER);

        assertThatThrownBy(() -> failingService().search(USER, "Java 스터디 찾아줘"))
                .isInstanceOf(AiRateLimitExceededException.class);

        assertThat(recommenderCalls).hasValue(0);
        verifyNoInteractions(searchTool);
    }

    @Test
    void Redis_장애로_한도를_확인할_수_없으면_Gemini와_대체_검색을_호출하지_않는다() {
        doThrow(new GeneralException(ErrorStatus._AI_SEARCH_UNAVAILABLE)).when(rateLimiter).acquire(USER);

        assertThatThrownBy(() -> failingService().search(USER, "Java 스터디 찾아줘"))
                .isInstanceOf(GeneralException.class);

        assertThat(recommenderCalls).hasValue(0);
        verifyNoInteractions(searchTool);
    }

    private AiSearchService service(Function<AiSearchSession, AiRecommendation> behavior) {
        StudyRecommender recommender = session -> {
            recommenderCalls.incrementAndGet();
            return behavior.apply(session);
        };
        return new AiSearchService(recommender, searchTool, rateLimiter);
    }

    private AiSearchService failingService() {
        return service(session -> {
            throw new IllegalStateException("Gemini 503");
        });
    }
}
