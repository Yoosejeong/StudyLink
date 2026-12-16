package com.studycrew.studyBoard.ai.hybrid;

import com.studycrew.studyBoard.ai.hybrid.StudyPostSemanticSearchService.SearchOutcome;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Status;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.ai.vector.VectorSearchException;
import com.studycrew.studyBoard.ai.vector.VectorSearchResult;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.entity.Tag;
import com.studycrew.studyBoard.entity.mapping.StudyPostTag;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.Arrays;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StudyPostSemanticSearchServiceTest {

    // 기본 동작 테스트는 기술 조건이 없는 질문을 사용 (기술 조건 테스트는 아래에 별도)
    private static final String QUERY = "서버 개발 프로젝트 하고 싶어";
    private static final String KEYWORD = "서버 개발";

    private StudyPostRepository repository;
    private StudyPostVectorService vectorService;
    private StudyPostSemanticSearchService service;

    @BeforeEach
    void setUp() {
        repository = mock(StudyPostRepository.class);
        vectorService = mock(StudyPostVectorService.class);
        service = new StudyPostSemanticSearchService(repository, vectorService);
    }

    @Test
    void Vector는_질문으로_후보_10개를_조회하고_후보가_있으면_FULLTEXT를_조회하지_않는다() {
        vectorReturns(1L);
        dbHas(recruiting(1L));

        service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5);

        // 기술 조건이 없으면 후보 10개, Qdrant에서 모집 중인 글만 조회
        verify(vectorService).search(QUERY, 10, StudyStatus.RECRUITING);
        verify(repository, never()).findFulltextIdsByRelevance(anyString(), any(), anyInt());
    }

    @Test
    void Vector_후보가_없으면_FULLTEXT는_키워드로_후보_10개를_조회한다() {
        fulltextReturns();
        vectorReturns();

        service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5);

        verify(repository).findFulltextIdsByRelevance(KEYWORD, StudyStatus.RECRUITING, 10);
    }

    @Test
    void Vector_순위를_그대로_쓰고_FULLTEXT_결과를_섞지_않는다() {
        // RRF로 섞던 때는 두 검색에 모두 나온 6번이 1위였고 FULLTEXT 전용 글(1~5)도 섞였다
        fulltextReturns(1L, 2L, 3L, 4L, 5L, 6L);
        vectorReturns(7L, 8L, 6L, 9L, 10L, 11L);
        dbHas(recruiting(LongStream.rangeClosed(1, 11).boxed().toArray(Long[]::new)));

        List<HybridSearchResult> results = service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5);

        assertThat(results).extracting(HybridSearchResult::studyPostId).containsExactly(7L, 8L, 6L, 9L, 10L);
        assertThat(results).allSatisfy(r -> assertThat(r.fulltextRank()).isNull());
    }

    @Test
    void Vector가_실패해도_FULLTEXT_대체_결과에_기술_조건을_적용한다() {
        fulltextReturns(2L, 1L);
        when(vectorService.search(anyString(), anyInt(), any())).thenThrow(new VectorSearchException("Gemini timeout"));
        dbWithTagsHas(List.of(
                post(1L, "Java 백엔드 스터디", "", List.of()),
                post(2L, "JavaScript 입문", "", List.of())));

        assertThat(service.search("Java 스터디", "Java", StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(1L);
    }

    @Test
    void 기술_조건이_있으면_Vector_후보를_넉넉히_조회한다() {
        vectorReturns(1L);
        dbWithTagsHas(List.of(post(1L, "Java 스터디", "", List.of())));

        service.search("Java 스터디 찾아줘", "Java", StudyStatus.RECRUITING, 5);

        // 조건을 만족하는 글이 의미상 상위 10개 밖에 있을 수 있어 30개를 가져와 거른다
        verify(vectorService).search("Java 스터디 찾아줘", 30, StudyStatus.RECRUITING);
    }

    @Test
    void 기술_조건_결과가_모자라면_조건을_통과한_FULLTEXT_글을_Vector_결과_뒤에_채운다() {
        vectorReturns(1L, 2L);
        fulltextReturns(3L, 2L, 1L);
        dbWithTagsHas(List.of(
                post(1L, "Java 백엔드 스터디", "", List.of()),
                post(2L, "JavaScript 입문", "", List.of()),
                post(3L, "자바 문법 정리", "", List.of())));

        List<HybridSearchResult> results = service.search("Java 스터디 찾아줘", "Java", StudyStatus.RECRUITING, 5);

        // Vector가 찾은 1번이 먼저, FULLTEXT에서 조건을 통과한 3번이 뒤에 붙고, JavaScript(2번)는 어느 쪽에서도 빠진다
        assertThat(results).extracting(HybridSearchResult::studyPostId).containsExactly(1L, 3L);
        assertThat(results.get(0).vectorRank()).isNotNull();
        assertThat(results.get(1).fulltextRank()).isNotNull();
    }

    @Test
    void 기술_조건이_없으면_결과가_모자라도_FULLTEXT로_보충하지_않는다() {
        // 기술 조건 없는 질문에서 FULLTEXT를 섞으면 키워드만 겹치는 글이 올라오는 노이즈가 생긴다
        vectorReturns(1L);
        dbHas(recruiting(1L));

        assertThat(service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(1L);
        verify(repository, never()).findFulltextIdsByRelevance(anyString(), any(), anyInt());
    }

    @Test
    void 기술_조건_결과가_이미_다_차면_FULLTEXT를_조회하지_않는다() {
        vectorReturns(1L, 2L, 3L, 4L, 5L, 6L);
        dbWithTagsHas(LongStream.rangeClosed(1, 6).mapToObj(id -> post(id, "Java 스터디 " + id, "", List.of())).toList());

        assertThat(service.search("Java 스터디 찾아줘", "Java", StudyStatus.RECRUITING, 5)).hasSize(5);
        verify(repository, never()).findFulltextIdsByRelevance(anyString(), any(), anyInt());
    }

    @Test
    void Vector_결과가_있으면_FULLTEXT_장애와_무관하게_반환한다() {
        when(repository.findFulltextIdsByRelevance(anyString(), any(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("MySQL down"));
        vectorReturns(3L, 1L);
        dbHas(recruiting(1L, 3L));

        assertThat(service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(3L, 1L);
    }

    @Test
    void Vector가_실패하면_FULLTEXT_결과만_사용한다() {
        fulltextReturns(2L, 4L);
        when(vectorService.search(anyString(), anyInt(), any())).thenThrow(new VectorSearchException("Qdrant down"));
        dbHas(recruiting(2L, 4L));

        assertThat(service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(2L, 4L);
    }

    @Test
    void 두_검색_모두_결과가_없으면_DB_조회_없이_빈_목록이다() {
        fulltextReturns();
        vectorReturns();

        assertThat(service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5)).isEmpty();
        verify(repository, never()).findAllById(anyIterable());
    }

    @Test
    void 두_검색_모두_실패하면_빈_목록이다() {
        when(repository.findFulltextIdsByRelevance(anyString(), any(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("MySQL down"));
        when(vectorService.search(anyString(), anyInt(), any())).thenThrow(new VectorSearchException("Qdrant down"));

        assertThat(service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5)).isEmpty();
    }

    @Test
    void Vector가_실패하고_FULLTEXT_키워드도_없으면_검색_불가로_표시한다() {
        // Gemini 장애로 Chat 없이 검색하면 기술 조건이 없는 질문은 키워드가 없어 FULLTEXT도 돌지 못한다
        when(vectorService.search(anyString(), anyInt(), any())).thenThrow(new VectorSearchException("Gemini down"));

        SearchOutcome outcome = service.searchWithCondition(QUERY, null, StudyStatus.RECRUITING, 5);

        assertThat(outcome.results()).isEmpty();
        assertThat(outcome.searchUnavailable()).isTrue();
        verify(repository, never()).findFulltextIdsByRelevance(anyString(), any(), anyInt());
    }

    @Test
    void Vector와_FULLTEXT가_모두_실패하면_검색_불가로_표시한다() {
        when(repository.findFulltextIdsByRelevance(anyString(), any(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("MySQL down"));
        when(vectorService.search(anyString(), anyInt(), any())).thenThrow(new VectorSearchException("Qdrant down"));

        assertThat(service.searchWithCondition(QUERY, KEYWORD, StudyStatus.RECRUITING, 5).searchUnavailable()).isTrue();
    }

    @Test
    void Vector가_실패해도_FULLTEXT가_검색했으면_결과가_없어도_검색_불가가_아니다() {
        // FULLTEXT로 실제 검색을 했으므로 결과가 없으면 "조건에 맞는 글 없음"이 맞다
        fulltextReturns();
        when(vectorService.search(anyString(), anyInt(), any())).thenThrow(new VectorSearchException("Gemini down"));

        SearchOutcome outcome = service.searchWithCondition(QUERY, KEYWORD, StudyStatus.RECRUITING, 5);

        assertThat(outcome.results()).isEmpty();
        assertThat(outcome.searchUnavailable()).isFalse();
    }

    @Test
    void Vector_검색이_꺼진_환경은_장애가_아니다() {
        // app.vector.enabled 미설정: FULLTEXT만 쓰는 정상 설정이라 키워드가 없어도 검색 불가로 보지 않는다
        StudyPostSemanticSearchService fulltextOnly = new StudyPostSemanticSearchService(repository, (StudyPostVectorService) null);

        assertThat(fulltextOnly.searchWithCondition(QUERY, null, StudyStatus.RECRUITING, 5).searchUnavailable()).isFalse();
    }

    @Test
    void 키워드가_없으면_FULLTEXT를_호출하지_않고_Vector만_사용한다() {
        vectorReturns(1L);
        dbHas(recruiting(1L));

        assertThat(service.search(QUERY, " ", StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(1L);
        verify(repository, never()).findFulltextIdsByRelevance(anyString(), any(), anyInt());
    }

    @Test
    void 모집_마감_삭제_DB에_없는_글은_제외하고_그_다음_글로_5개를_채운다() {
        fulltextReturns();
        vectorReturns(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L);
        StudyPost closed = post(1L, StudyStatus.CLOSED, false);
        StudyPost deleted = post(2L, StudyStatus.RECRUITING, true);
        // 3번은 DB에 없음 (Qdrant에만 남은 벡터)
        dbHas(concat(List.of(closed, deleted), recruiting(4L, 5L, 6L, 7L, 8L)));

        assertThat(service.search(QUERY, KEYWORD, StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(4L, 5L, 6L, 7L, 8L);
    }

    @Test
    void 상태_조건이_없으면_마감글도_포함하고_삭제글만_제외한다() {
        // Vector 후보가 없어 FULLTEXT 대체 경로로 상태 조건(null)이 전달되는지도 확인
        fulltextReturns(1L, 2L);
        vectorReturns();
        dbHas(List.of(post(1L, StudyStatus.CLOSED, false), post(2L, StudyStatus.RECRUITING, true)));

        assertThat(service.search(QUERY, KEYWORD, null, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(1L);
        verify(repository).findFulltextIdsByRelevance(eq(KEYWORD), eq(null), eq(10));
    }

    @Test
    void 기술_조건이_없으면_태그_조회_없이_기존_검증만_한다() {
        fulltextReturns();
        vectorReturns(1L);
        dbHas(recruiting(1L));

        SearchOutcome outcome = service.searchWithCondition(QUERY, KEYWORD, StudyStatus.RECRUITING, 5);

        assertThat(outcome.condition().status()).isEqualTo(Status.NONE);
        assertThat(outcome.results()).extracting(HybridSearchResult::studyPostId).containsExactly(1L);
        verify(repository, never()).findWithTagsByIdIn(anyCollection());
    }

    @Test
    void 기술_조건을_만족하는_글만_남기고_부족한_수를_채우지_않는다() {
        fulltextReturns(2L, 1L);
        vectorReturns(4L, 3L, 1L, 2L, 5L, 6L);
        dbWithTagsHas(List.of(
                post(1L, "Java 백엔드 스터디", "Spring 실습", List.of()),
                post(2L, "JavaScript 입문", "브라우저 기초", List.of()),
                post(3L, "자바 문법 정리", "기초부터", List.of()),
                post(4L, "Kotlin 코루틴", "비동기", List.of()),
                post(5L, "자바스크립트 심화", "클로저", List.of()),
                post(6L, "알고리즘", "백준", List.of())));

        SearchOutcome outcome = service.searchWithCondition("Java 스터디 찾아줘", "Java", StudyStatus.RECRUITING, 5);

        assertThat(outcome.condition().techIds()).containsExactly("JAVA");
        assertThat(outcome.results()).extracting(HybridSearchResult::studyPostId).containsExactlyInAnyOrder(1L, 3L);
    }

    @Test
    void 기술_조건을_만족하는_글이_없으면_빈_목록이다() {
        fulltextReturns();
        vectorReturns(1L, 2L);
        dbWithTagsHas(List.of(post(1L, "백엔드 스터디", "Spring Boot", List.of()), post(2L, "알고리즘", "백준", List.of())));

        SearchOutcome outcome = service.searchWithCondition("Rust 스터디 찾아줘", "Rust", StudyStatus.RECRUITING, 5);

        assertThat(outcome.condition().status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.results()).isEmpty();
    }

    @Test
    void 태그에만_기술이_있어도_통과하고_태그가_없어도_본문으로_통과한다() {
        fulltextReturns();
        vectorReturns(1L, 2L, 3L);
        dbWithTagsHas(List.of(
                post(1L, "인프라 입문", "컨테이너 기초", List.of("Docker")),
                post(2L, "도커 실습", "이미지 빌드", List.of()),
                post(3L, "리눅스 운영", "서버 관리", List.of("Linux"))));

        assertThat(service.search("Docker 공부하고 싶어", "Docker", StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactlyInAnyOrder(1L, 2L);
    }

    @Test
    void 기술_조건이_있어도_마감글과_삭제글은_제외한다() {
        fulltextReturns();
        vectorReturns(1L, 2L, 3L);
        StudyPost closed = StudyPost.builder().id(1L).title("Java 심화").studyStatus(StudyStatus.CLOSED).build();
        StudyPost deleted = StudyPost.builder().id(2L).title("Java 입문").studyStatus(StudyStatus.RECRUITING).deleted(true).build();
        dbWithTagsHas(List.of(closed, deleted, post(3L, "Java 스터디", "", List.of())));

        assertThat(service.search("Java 스터디", "Java", StudyStatus.RECRUITING, 5))
                .extracting(HybridSearchResult::studyPostId).containsExactly(3L);
    }

    @Test
    void 기술_조건이_불명확하면_검색하지_않고_AMBIGUOUS와_빈_목록을_반환한다() {
        SearchOutcome outcome = service.searchWithCondition("React와 Vue 또는 Svelte", "React", StudyStatus.RECRUITING, 5);

        assertThat(outcome.condition().status()).isEqualTo(Status.AMBIGUOUS);
        assertThat(outcome.results()).isEmpty();
        verify(repository, never()).findFulltextIdsByRelevance(anyString(), any(), anyInt());
        verify(vectorService, never()).search(anyString(), anyInt());
    }

    @Test
    void 미등록_기술은_표기가_있는_글만_반환한다() {
        fulltextReturns();
        vectorReturns(1L, 2L);
        dbWithTagsHas(List.of(post(1L, "Elixir로 웹 서버", "Phoenix", List.of()), post(2L, "Erlang 입문", "", List.of())));

        SearchOutcome outcome = service.searchWithCondition("Elixir 스터디 찾아줘", "Elixir", StudyStatus.RECRUITING, 5);

        assertThat(outcome.condition().status()).isEqualTo(Status.UNKNOWN);
        assertThat(outcome.results()).extracting(HybridSearchResult::studyPostId).containsExactly(1L);
    }

    private void dbWithTagsHas(List<StudyPost> posts) {
        when(repository.findWithTagsByIdIn(anyCollection())).thenReturn(posts);
    }

    private StudyPost post(Long id, String title, String content, List<String> tags) {
        StudyPost post = StudyPost.builder().id(id).title(title).content(content)
                .studyStatus(StudyStatus.RECRUITING).build();
        tags.forEach(name -> post.getPostTags().add(
                StudyPostTag.builder().post(post).tag(Tag.builder().name(name).build()).build()));
        return post;
    }

    private void fulltextReturns(Long... ids) {
        when(repository.findFulltextIdsByRelevance(anyString(), any(), anyInt())).thenReturn(List.of(ids));
    }

    private void vectorReturns(Long... ids) {
        when(vectorService.search(anyString(), anyInt(), any()))
                .thenReturn(Arrays.stream(ids).map(id -> new VectorSearchResult(id, 0.7f)).toList());
    }

    private void dbHas(List<StudyPost> posts) {
        when(repository.findAllById(anyIterable())).thenReturn(posts);
    }

    private List<StudyPost> recruiting(Long... ids) {
        return Arrays.stream(ids).map(id -> post(id, StudyStatus.RECRUITING, false)).toList();
    }

    private StudyPost post(Long id, StudyStatus status, boolean deleted) {
        return StudyPost.builder().id(id).studyStatus(status).deleted(deleted).build();
    }

    private List<StudyPost> concat(List<StudyPost> a, List<StudyPost> b) {
        return Stream.concat(a.stream(), b.stream()).toList();
    }
}
