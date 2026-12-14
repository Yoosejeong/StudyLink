package com.studycrew.studyBoard.ai.hybrid.tech;

import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Operator;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 게시글 텍스트(제목·본문·태그)가 기술 조건을 만족하는지 검사한다.
 * 별칭과 상위 기술(Spring 글 → Java 조건 충족)은 인정하고, 관련 기술(Kotlin 글 → Java 조건)은 인정하지 않는다.
 */
public final class TechConditionMatcher {

    private TechConditionMatcher() {}

    public static boolean matches(TechCondition condition, String postText) {
        if (!condition.filtersResults()) {
            return true;
        }
        Set<String> mentioned = TechDictionary.DEFAULT.withBroader(TechDictionary.DEFAULT.findMentions(postText).stream()
                .map(TechDictionary.TechMention::techId)
                .toList());
        String normalized = postText == null ? "" : TechDictionary.normalize(postText);

        List<Boolean> checks = Stream.concat(
                condition.techIds().stream().map(mentioned::contains),
                condition.unknownTerms().stream().map(term -> TechDictionary.boundaryPattern(term).matcher(normalized).find())
        ).toList();
        return condition.operator() == Operator.OR ? checks.contains(true) : !checks.contains(false);
    }
}
