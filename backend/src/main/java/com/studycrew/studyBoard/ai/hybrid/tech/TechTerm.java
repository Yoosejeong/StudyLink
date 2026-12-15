package com.studycrew.studyBoard.ai.hybrid.tech;

import java.util.List;
import java.util.Set;

/**
 * @param aliases 같은 기술의 다른 표기 (필수 조건 검증에 사용)
 * @param related 관련 기술 ID (필수 조건을 충족하지 않음, 현재 검증에 사용하지 않음)
 * @param broader 이 기술을 쓰면 반드시 함께 쓰는 상위 기술 ID (예: Spring → Java, MySQL → SQL).
 *                한 방향으로만 필수 조건을 충족한다: Spring 글은 Java 조건을 통과하지만 Java 글은 Spring 조건을 통과하지 않는다.
 */
public record TechTerm(String id, List<String> aliases, Set<String> related, Set<String> broader) {

    public static TechTerm of(String id, List<String> aliases) {
        return new TechTerm(id, aliases, Set.of(), Set.of());
    }

    public static TechTerm of(String id, List<String> aliases, Set<String> related) {
        return new TechTerm(id, aliases, related, Set.of());
    }

    public TechTerm withBroader(String... broaderIds) {
        return new TechTerm(id, aliases, related, Set.of(broaderIds));
    }
}
