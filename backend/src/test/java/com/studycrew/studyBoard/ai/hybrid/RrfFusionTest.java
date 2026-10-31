package com.studycrew.studyBoard.ai.hybrid;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class RrfFusionTest {

    private static final int K = 60;

    @Test
    void 점수는_각_검색의_1_나누기_k_더하기_순위의_합이다() {
        List<HybridSearchResult> results = RrfFusion.fuse(List.of(1L, 2L), List.of(2L, 3L), K);

        assertThat(score(results, 1L)).isCloseTo(1.0 / 61, within(1e-12));
        assertThat(score(results, 2L)).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-12));
        assertThat(score(results, 3L)).isCloseTo(1.0 / 62, within(1e-12));
    }

    @Test
    void 두_검색에_모두_나온_글은_한_번만_반환하고_각_순위를_기록한다() {
        List<HybridSearchResult> results = RrfFusion.fuse(List.of(1L, 2L), List.of(2L, 3L), K);

        assertThat(results).extracting(HybridSearchResult::studyPostId).containsExactly(2L, 1L, 3L);
        HybridSearchResult both = results.get(0);
        assertThat(both.fulltextRank()).isEqualTo(2);
        assertThat(both.vectorRank()).isEqualTo(1);
    }

    @Test
    void 한쪽_검색에만_있는_글은_다른_쪽_순위가_null이다() {
        HybridSearchResult onlyFulltext = RrfFusion.fuse(List.of(1L), List.of(), K).get(0);

        assertThat(onlyFulltext.fulltextRank()).isEqualTo(1);
        assertThat(onlyFulltext.vectorRank()).isNull();
    }

    @Test
    void 한쪽_결과가_비어있으면_다른_쪽_순서를_그대로_따른다() {
        assertThat(RrfFusion.fuse(List.of(), List.of(5L, 3L, 9L), K))
                .extracting(HybridSearchResult::studyPostId).containsExactly(5L, 3L, 9L);
        assertThat(RrfFusion.fuse(List.of(5L, 3L, 9L), List.of(), K))
                .extracting(HybridSearchResult::studyPostId).containsExactly(5L, 3L, 9L);
    }

    @Test
    void 둘_다_비어있으면_빈_목록이다() {
        assertThat(RrfFusion.fuse(List.of(), List.of(), K)).isEmpty();
    }

    @Test
    void 순위_조합이_엇갈려_동점이면_Vector_순위가_높은_글이_먼저다() {
        // 7: (FULLTEXT 1위, Vector 2위), 3: (FULLTEXT 2위, Vector 1위) → 둘 다 1/61 + 1/62
        List<HybridSearchResult> results = RrfFusion.fuse(List.of(7L, 3L), List.of(3L, 7L), K);

        assertThat(results.get(0).rrfScore()).isEqualTo(results.get(1).rrfScore());
        assertThat(results).extracting(HybridSearchResult::studyPostId).containsExactly(3L, 7L);
    }

    @Test
    void 한쪽에만_나와_동점이면_Vector에_나온_글이_먼저다() {
        // 9: FULLTEXT 1위만, 2: Vector 1위만 → 둘 다 1/61, ID가 작아도 Vector 쪽이 앞
        assertThat(RrfFusion.fuse(List.of(9L), List.of(2L), K))
                .extracting(HybridSearchResult::studyPostId).containsExactly(2L, 9L);
    }

    @Test
    void Vector_순위가_같으면_FULLTEXT_순위_다음으로_ID_내림차순이다() {
        HybridSearchResult ft1 = new HybridSearchResult(1L, 0.03, 1, null);
        HybridSearchResult ft2 = new HybridSearchResult(2L, 0.03, 2, null);
        HybridSearchResult none5 = new HybridSearchResult(5L, 0.03, null, null);
        HybridSearchResult none8 = new HybridSearchResult(8L, 0.03, null, null);
        HybridSearchResult v3 = new HybridSearchResult(9L, 0.03, null, 3);

        assertThat(sorted(none5, ft2, none8, v3, ft1))
                .extracting(HybridSearchResult::studyPostId).containsExactly(9L, 1L, 2L, 8L, 5L);
    }

    @Test
    void 점수가_조금이라도_다르면_순위와_관계없이_점수가_높은_글이_먼저다() {
        HybridSearchResult higher = new HybridSearchResult(1L, 0.0328 + 1e-15, null, null);
        HybridSearchResult lowerButVectorFirst = new HybridSearchResult(2L, 0.0328, 1, 1);

        assertThat(sorted(lowerButVectorFirst, higher))
                .extracting(HybridSearchResult::studyPostId).containsExactly(1L, 2L);
    }

    @Test
    void 가중치는_각_검색_점수에_곱해진다() {
        List<HybridSearchResult> results = RrfFusion.fuse(List.of(1L), List.of(2L, 1L), K, 0.5, 1.0);

        assertThat(score(results, 1L)).isCloseTo(0.5 / 61 + 1.0 / 62, within(1e-12));
        assertThat(score(results, 2L)).isCloseTo(1.0 / 61, within(1e-12));
    }

    @Test
    void FULLTEXT_가중치를_낮추면_FULLTEXT에만_나온_상위_글이_내려간다() {
        // 1: FULLTEXT 1위만, 2: Vector 2위만
        assertThat(RrfFusion.fuse(List.of(1L), List.of(3L, 2L), K))
                .extracting(HybridSearchResult::studyPostId).containsExactly(3L, 1L, 2L);
        assertThat(RrfFusion.fuse(List.of(1L), List.of(3L, 2L), K, 0.5, 1.0))
                .extracting(HybridSearchResult::studyPostId).containsExactly(3L, 2L, 1L);
    }

    @Test
    void 기본_fuse는_가중치_1과_같다() {
        assertThat(RrfFusion.fuse(List.of(1L, 2L, 3L), List.of(3L, 4L), K))
                .isEqualTo(RrfFusion.fuse(List.of(1L, 2L, 3L), List.of(3L, 4L), K, 1.0, 1.0));
    }

    @Test
    void 한_목록_안의_중복_ID는_가장_높은_순위만_사용한다() {
        HybridSearchResult result = RrfFusion.fuse(List.of(1L, 1L), List.of(), K).get(0);

        assertThat(result.fulltextRank()).isEqualTo(1);
        assertThat(result.rrfScore()).isCloseTo(1.0 / 61, within(1e-12));
    }

    @Test
    void 양쪽_하위권에_있는_글이_한쪽_1위보다_높을_수_있다() {
        // 9: 양쪽 10위 → 2/70 = 0.0286, 1: FULLTEXT 1위만 → 1/61 = 0.0164
        List<Long> fulltext = List.of(1L, 11L, 12L, 13L, 14L, 15L, 16L, 17L, 18L, 9L);
        List<Long> vector = List.of(21L, 22L, 23L, 24L, 25L, 26L, 27L, 28L, 29L, 9L);

        assertThat(RrfFusion.fuse(fulltext, vector, K).get(0).studyPostId()).isEqualTo(9L);
    }

    private List<HybridSearchResult> sorted(HybridSearchResult... results) {
        return Stream.of(results).sorted(RrfFusion.ORDER).toList();
    }

    private double score(List<HybridSearchResult> results, Long id) {
        return results.stream().filter(r -> r.studyPostId().equals(id)).findFirst().orElseThrow().rrfScore();
    }
}
