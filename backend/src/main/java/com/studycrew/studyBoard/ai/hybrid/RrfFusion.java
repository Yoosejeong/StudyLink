package com.studycrew.studyBoard.ai.hybrid;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reciprocal Rank Fusion: score(d) = Σ weight / (k + rank(d)), rank는 1부터.
 * 점수가 정확히 같을 때만 Vector 순위 → FULLTEXT 순위 → ID 내림차순으로 정렬한다.
 */
public final class RrfFusion {

    public static final int DEFAULT_K = 60;

    // 해당 검색 후보에 없는 글(순위 null)은 그 순위 비교에서 가장 뒤로 보낸다
    static final Comparator<HybridSearchResult> ORDER =
            Comparator.comparingDouble(HybridSearchResult::rrfScore).reversed()
                    .thenComparing(HybridSearchResult::vectorRank, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(HybridSearchResult::fulltextRank, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(HybridSearchResult::studyPostId, Comparator.reverseOrder());

    private RrfFusion() {}

    public static List<HybridSearchResult> fuse(List<Long> fulltextIds, List<Long> vectorIds, int k) {
        return fuse(fulltextIds, vectorIds, k, 1.0, 1.0);
    }

    public static List<HybridSearchResult> fuse(List<Long> fulltextIds, List<Long> vectorIds, int k,
                                                double fulltextWeight, double vectorWeight) {
        Map<Long, Integer> fulltextRanks = ranks(fulltextIds);
        Map<Long, Integer> vectorRanks = ranks(vectorIds);

        Set<Long> candidates = new LinkedHashSet<>(fulltextRanks.keySet());
        candidates.addAll(vectorRanks.keySet());

        return candidates.stream()
                .map(id -> {
                    Integer fulltextRank = fulltextRanks.get(id);
                    Integer vectorRank = vectorRanks.get(id);
                    double score = score(fulltextRank, k, fulltextWeight) + score(vectorRank, k, vectorWeight);
                    return new HybridSearchResult(id, score, fulltextRank, vectorRank);
                })
                .sorted(ORDER)
                .toList();
    }

    // 같은 목록에 같은 ID가 여러 번 있으면 가장 높은 순위만 사용
    private static Map<Long, Integer> ranks(List<Long> ids) {
        Map<Long, Integer> ranks = new LinkedHashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            ranks.putIfAbsent(ids.get(i), i + 1);
        }
        return ranks;
    }

    private static double score(Integer rank, int k, double weight) {
        return rank == null ? 0 : weight / (k + rank);
    }
}
