package com.studycrew.studyBoard.ai.hybrid.tech;

import java.util.List;
import java.util.Set;

/**
 * @param aliases 같은 기술의 다른 표기 (필수 조건 검증에 사용)
 * @param related 관련 기술 ID (필수 조건을 충족하지 않음, 현재 검증에 사용하지 않음)
 */
public record TechTerm(String id, List<String> aliases, Set<String> related) {

    public static TechTerm of(String id, List<String> aliases) {
        return new TechTerm(id, aliases, Set.of());
    }

    public static TechTerm of(String id, List<String> aliases, Set<String> related) {
        return new TechTerm(id, aliases, related);
    }
}
