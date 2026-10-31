package com.studycrew.studyBoard.ai.hybrid.tech;

import java.util.List;

/**
 * 검색 질문에서 해석한 기술 조건.
 *
 * @param techIds      사전에 등록된 기술 ID
 * @param unknownTerms 사전에 없지만 기술명으로 판단한 표기 (소문자)
 */
public record TechCondition(Status status, Operator operator, List<String> techIds, List<String> unknownTerms) {

    public enum Status {
        /** 기술 조건 없음: 기존 의미 검색 그대로 */
        NONE,
        /** 등록된 기술만으로 이뤄진 조건 */
        KNOWN,
        /** 미등록 기술명이 포함된 조건: 의미 검색으로 넘기지 않고 표기 자체로 검증 */
        UNKNOWN,
        /** AND/OR가 섞이거나 연결이 불명확해 의도를 확정할 수 없음: 결과를 반환하지 않음 */
        AMBIGUOUS
    }

    public enum Operator { AND, OR }

    public static TechCondition none() {
        return new TechCondition(Status.NONE, Operator.AND, List.of(), List.of());
    }

    public boolean filtersResults() {
        return status == Status.KNOWN || status == Status.UNKNOWN;
    }
}
