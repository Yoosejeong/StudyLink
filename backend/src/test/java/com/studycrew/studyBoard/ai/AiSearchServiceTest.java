package com.studycrew.studyBoard.ai;

import com.studycrew.studyBoard.ai.AiSearchResponse.Recommendation;
import com.studycrew.studyBoard.ai.AiSearchResponse.Status;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation;
import com.studycrew.studyBoard.ai.StudyRecommender.AiRecommendation.Pick;
import com.studycrew.studyBoard.ai.StudySearchTool.StudySummary;
import com.studycrew.studyBoard.enums.Category;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AiSearchServiceTest {

    private static final StudySummary JAVA = new StudySummary(1L, "Java 백엔드 스터디", Category.BACKEND, "자바로 서버를 만듭니다.");
    private static final StudySummary SPRING = new StudySummary(2L, "Spring 실습", Category.BACKEND, "Java Spring 프로젝트");

    private StudySearchTool searchTool;
    private final AtomicInteger recommenderCalls = new AtomicInteger();

    @BeforeEach
    void setUp() {
        searchTool = mock(StudySearchTool.class);
        recommenderCalls.set(0);
    }

    @Test
    void 기술_조건이_불명확하면_Gemini를_호출하지_않고_조건_확인을_요청한다() {
        AiSearchResponse response = service(session -> null).search("Java와 Kotlin 또는 React 스터디");

        assertThat(response.status()).isEqualTo(Status.NEEDS_CLARIFICATION);
        assertThat(response.recommendations()).isEmpty();
        assertThat(recommenderCalls.get()).isZero();
    }

    @Test
    void 검증된_후보에_있는_글만_DB_정보와_Gemini_추천_이유로_반환한다() {
        AiSearchResponse response = service(session -> {
            session.addCandidates(List.of(JAVA, SPRING));
            return new AiRecommendation("추천합니다", List.of(new Pick(2L, "Spring 실습이 있어요"), new Pick(1L, "자바 서버")));
        }).search("Java 스터디 찾아줘");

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
        }).search("Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.RECOMMENDED);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L);
        assertThat(response.recommendations().get(0).reason()).isEqualTo("자바");
    }

    @Test
    void 유효한_추천이_하나도_없으면_검증된_검색_결과만_반환한다() {
        AiSearchResponse response = service(session -> {
            session.addCandidates(List.of(JAVA, SPRING));
            return new AiRecommendation("추천", List.of(new Pick(999L, "지어낸 글")));
        }).search("Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L, 2L);
        assertThat(response.recommendations()).allSatisfy(r -> assertThat(r.reason()).isNull());
    }

    @Test
    void Gemini_응답이_비어도_검증된_검색_결과를_반환한다() {
        assertThat(service(session -> {
            session.addCandidates(List.of(JAVA));
            return null;
        }).search("Java 스터디").status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);

        assertThat(service(session -> {
            session.addCandidates(List.of(JAVA));
            return new AiRecommendation("추천", null);
        }).search("Java 스터디").status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
    }

    @Test
    void 검색_결과가_없으면_Gemini가_추천해도_결과_없음이다() {
        AiSearchResponse response = service(session ->
                new AiRecommendation("Rust 스터디를 추천합니다", List.of(new Pick(7L, "Rust 입문")))
        ).search("Rust 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.NO_RESULT);
        assertThat(response.recommendations()).isEmpty();
    }

    @Test
    void Tool이_AMBIGUOUS를_반환하고_후보가_없으면_조건_확인을_요청한다() {
        AiSearchResponse response = service(session -> {
            session.markAmbiguous();
            return new AiRecommendation("어떤 조합인가요?", List.of());
        }).search("React Vue 스터디");

        assertThat(response.status()).isEqualTo(Status.NEEDS_CLARIFICATION);
    }

    @Test
    void 추천은_최대_5개까지만_반환한다() {
        List<StudySummary> studies = List.of(1L, 2L, 3L, 4L, 5L, 6L).stream()
                .map(id -> new StudySummary(id, "Java " + id, Category.BACKEND, "")).toList();
        AiSearchResponse response = service(session -> {
            session.addCandidates(studies);
            return new AiRecommendation("추천", studies.stream().map(s -> new Pick(s.studyPostId(), "이유")).toList());
        }).search("Java 스터디");

        assertThat(response.recommendations()).hasSize(5);
    }

    @Test
    void Gemini_오류면_기술_조건이_있는_질문은_질문_전체를_키워드로_검증된_검색_결과를_반환한다() {
        doAnswer(invocation -> {
            invocation.<AiSearchSession>getArgument(2).addCandidates(List.of(JAVA));
            return null;
        }).when(searchTool).search(anyString(), any(), any());

        AiSearchResponse response = failingService().search("Java 스터디 찾아줘");

        assertThat(response.status()).isEqualTo(Status.SEARCH_RESULTS_ONLY);
        assertThat(response.recommendations()).extracting(Recommendation::studyPostId).containsExactly(1L);
        verify(searchTool).search(eq("Java 스터디 찾아줘"), eq("Java 스터디 찾아줘"), any());
    }

    @Test
    void Gemini_오류면_기술_조건이_없는_질문은_FULLTEXT_키워드_없이_검색한다() {
        AiSearchResponse response = failingService().search("서버 개발 프로젝트 하고 싶어");

        assertThat(response.status()).isEqualTo(Status.NO_RESULT);
        verify(searchTool).search(eq("서버 개발 프로젝트 하고 싶어"), isNull(), any());
    }

    @Test
    void 불명확한_질문은_Gemini_오류_대체_검색도_하지_않는다() {
        failingService().search("Java와 Kotlin 또는 React 스터디");

        verify(searchTool, never()).search(anyString(), any(), any());
    }

    private AiSearchService service(Function<AiSearchSession, AiRecommendation> behavior) {
        StudyRecommender recommender = session -> {
            recommenderCalls.incrementAndGet();
            return behavior.apply(session);
        };
        return new AiSearchService(recommender, searchTool);
    }

    private AiSearchService failingService() {
        return service(session -> {
            throw new IllegalStateException("Gemini 503");
        });
    }
}
