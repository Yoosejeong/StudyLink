package com.studycrew.studyBoard.ai.hybrid;

/**
 * @param fulltextRank FULLTEXT 후보 내 순위(1부터), 후보에 없으면 null
 * @param vectorRank   Vector 후보 내 순위(1부터), 후보에 없으면 null
 */
public record HybridSearchResult(Long studyPostId, double rrfScore, Integer fulltextRank, Integer vectorRank) {
}
