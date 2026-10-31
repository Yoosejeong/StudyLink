package com.studycrew.studyBoard.ai.hybrid.tech;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TechConditionMatcherTest {

    @Test
    void 조건이_없으면_모두_통과한다() {
        assertThat(TechConditionMatcher.matches(TechCondition.none(), "아무 글")).isTrue();
    }

    @Test
    void 불명확한_조건은_필터링하지_않는다() {
        // AMBIGUOUS는 서비스에서 검색 자체를 하지 않으므로 matcher는 판단하지 않는다
        assertThat(TechConditionMatcher.matches(TechQueryParser.parse("React와 Vue 또는 Svelte"), "아무 글")).isTrue();
    }

    @Test
    void 단일_조건은_별칭이_있어야_통과한다() {
        TechCondition java = TechQueryParser.parse("Java 스터디");

        assertThat(TechConditionMatcher.matches(java, "자바 백엔드 모임")).isTrue();
        assertThat(TechConditionMatcher.matches(java, "JavaScript 입문")).isFalse();
        assertThat(TechConditionMatcher.matches(java, "자바스크립트 입문")).isFalse();
        assertThat(TechConditionMatcher.matches(java, "Kotlin 스터디")).isFalse();   // 관련 기술은 불충족
    }

    @Test
    void 관련_기술은_필수_조건을_충족하지_않는다() {
        TechCondition react = TechQueryParser.parse("React 프로젝트");

        assertThat(TechConditionMatcher.matches(react, "React 기반 협업 프로젝트")).isTrue();
        assertThat(TechConditionMatcher.matches(react, "React Native로 앱을 만듭니다")).isFalse();
        assertThat(TechConditionMatcher.matches(react, "React와 React Native 비교")).isTrue();
    }

    @Test
    void AND는_모든_기술이_있어야_통과한다() {
        TechCondition and = TechQueryParser.parse("React와 TypeScript 프로젝트");

        assertThat(TechConditionMatcher.matches(and, "React + TypeScript 협업")).isTrue();
        assertThat(TechConditionMatcher.matches(and, "React 협업")).isFalse();
    }

    @Test
    void OR는_하나만_있어도_통과한다() {
        TechCondition or = TechQueryParser.parse("Java 또는 Kotlin 스터디");

        assertThat(TechConditionMatcher.matches(or, "Kotlin 코루틴")).isTrue();
        assertThat(TechConditionMatcher.matches(or, "Swift 입문")).isFalse();
    }

    @Test
    void 미등록_기술은_같은_경계_규칙으로_표기를_찾는다() {
        TechCondition elixir = TechQueryParser.parse("Elixir 스터디");

        assertThat(TechConditionMatcher.matches(elixir, "Elixir로 웹 서버 만들기")).isTrue();
        assertThat(TechConditionMatcher.matches(elixir, "ElixirScript 실험")).isFalse();
        assertThat(TechConditionMatcher.matches(elixir, "Erlang 입문")).isFalse();
    }

    @Test
    void 태그를_포함한_텍스트에서도_찾는다() {
        TechCondition docker = TechQueryParser.parse("Docker 스터디");

        assertThat(TechConditionMatcher.matches(docker, "인프라 입문\n컨테이너 기초\nDocker")).isTrue();
    }
}
