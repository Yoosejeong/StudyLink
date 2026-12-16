package com.studycrew.studyBoard.ai.hybrid.tech;

import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Operator;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Status;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TechQueryParserTest {

    @ParameterizedTest
    @ValueSource(strings = {"서버 개발 프로젝트 하고 싶어", "클라우드 인프라 공부하고 싶어", "코딩테스트 준비하고 싶어",
            "AI 스터디 찾아줘", "IT 동아리 모집", "MBTI 성향 맞는 사람", "TOEIC 스터디", "project 같이 할 사람", ""})
    void 기술_조건이_없으면_NONE이다(String query) {
        assertThat(TechQueryParser.parse(query).status()).isEqualTo(Status.NONE);
    }

    @Test
    void 단일_기술은_KNOWN이다() {
        TechCondition condition = TechQueryParser.parse("Rust 스터디 찾아줘");

        assertThat(condition.status()).isEqualTo(Status.KNOWN);
        assertThat(condition.techIds()).containsExactly("RUST");
    }

    @ParameterizedTest
    @ValueSource(strings = {"React와 TypeScript 프로젝트", "자바랑 스프링 스터디", "React and TypeScript",
            "React & TypeScript", "React + TypeScript", "React 및 TypeScript", "React, 그리고 TypeScript"})
    void 명확한_AND는_AND다(String query) {
        TechCondition condition = TechQueryParser.parse(query);

        assertThat(condition.status()).isEqualTo(Status.KNOWN);
        assertThat(condition.operator()).isEqualTo(Operator.AND);
        assertThat(condition.techIds()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Java 또는 Kotlin 스터디", "Java나 Kotlin", "자바 혹은 코틀린", "Java or Kotlin",
            "Java/Kotlin", "Java 아니면 Kotlin"})
    void 명확한_OR는_OR다(String query) {
        TechCondition condition = TechQueryParser.parse(query);

        assertThat(condition.status()).isEqualTo(Status.KNOWN);
        assertThat(condition.operator()).isEqualTo(Operator.OR);
        assertThat(condition.techIds()).containsExactly("JAVA", "KOTLIN");
    }

    @Test
    void 세_개도_연결이_모두_같으면_확정한다() {
        assertThat(TechQueryParser.parse("Docker와 Kubernetes와 AWS").operator()).isEqualTo(Operator.AND);
        assertThat(TechQueryParser.parse("Vue 또는 React 또는 Svelte").operator()).isEqualTo(Operator.OR);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "React와 Vue 또는 Svelte",        // AND/OR 혼합
            "React, TypeScript 스터디",        // 쉼표만
            "React TypeScript 프로젝트",       // 띄어쓰기만
            "Java 공부하고 Spring 프로젝트",     // 사이에 다른 단어
            "Java 말고 Kotlin"                 // 부정 표현은 이번 범위 밖
    })
    void 섞이거나_불명확한_연결은_AMBIGUOUS다(String query) {
        TechCondition condition = TechQueryParser.parse(query);

        assertThat(condition.status()).isEqualTo(Status.AMBIGUOUS);
        assertThat(condition.filtersResults()).isFalse();
    }

    @Test
    void 같은_기술이_연달아_나오면_하나로_본다() {
        TechCondition condition = TechQueryParser.parse("자바 Java 스터디");

        assertThat(condition.status()).isEqualTo(Status.KNOWN);
        assertThat(condition.techIds()).containsExactly("JAVA");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Elixir 스터디 찾아줘", "Elixir로 개발하는 모임", "Haskell 공부하고 싶어", "Zig 언어 입문"})
    void 기술_맥락어_앞의_미등록_영문은_UNKNOWN이다(String query) {
        TechCondition condition = TechQueryParser.parse(query);

        assertThat(condition.status()).isEqualTo(Status.UNKNOWN);
        assertThat(condition.unknownTerms()).hasSize(1);
    }

    @Test
    void 맥락어가_없는_영문은_미등록_기술로_추출하지_않는다() {
        assertThat(TechQueryParser.parse("Elixir 어때").status()).isEqualTo(Status.NONE);
        assertThat(TechQueryParser.parse("Notion으로 정리해요").status()).isEqualTo(Status.NONE);
        // 보수적 규칙의 한계: 조사 뒤에 맥락어가 바로 오지 않으면 기술명이어도 추출하지 않는다
        assertThat(TechQueryParser.parse("Elixir로 백엔드 개발").status()).isEqualTo(Status.NONE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Clean Architecture 공부하고 싶어", "클린 아키텍처 공부하고 싶어", "객체지향 설계 공부하고 싶어",
            "MSA 아키텍처 공부하고 싶어", "Design Pattern 공부하고 싶어", "Clean Code 스터디 찾아줘",
            "Software Architecture 공부하고 싶어", "Design Patterns 공부하고 싶어", "UI Design 공부하고 싶어"})
    void 개발_개념어는_미등록_기술로_추출하지_않고_의미_검색을_유지한다(String query) {
        TechCondition condition = TechQueryParser.parse(query);

        assertThat(condition.status()).isEqualTo(Status.NONE);
        assertThat(condition.unknownTerms()).isEmpty();
    }

    @Test
    void 개념어와_함께_써도_명확한_미등록_기술은_UNKNOWN으로_유지한다() {
        assertThat(TechQueryParser.parse("Elixir 스터디 찾아줘").unknownTerms()).containsExactly("elixir");
        assertThat(TechQueryParser.parse("Clean Architecture와 Elixir 스터디").unknownTerms()).containsExactly("elixir");
    }

    @Test
    void 개념어와_함께_써도_등록_기술_조건은_그대로다() {
        TechCondition condition = TechQueryParser.parse("Spring Boot Clean Architecture 공부하고 싶어");

        assertThat(condition.status()).isEqualTo(Status.KNOWN);
        assertThat(condition.techIds()).containsExactly("SPRING_BOOT");
    }

    @Test
    void 등록_기술과_미등록_기술을_함께_조건으로_쓴다() {
        TechCondition condition = TechQueryParser.parse("Spring과 Elixir 스터디");

        assertThat(condition.status()).isEqualTo(Status.UNKNOWN);
        assertThat(condition.operator()).isEqualTo(Operator.AND);
        assertThat(condition.techIds()).containsExactly("SPRING");
        assertThat(condition.unknownTerms()).containsExactly("elixir");
    }

    @Test
    void 질문에_조건이_없으면_키워드로_해석한다() {
        assertThat(TechQueryParser.parse("이거 공부하고 싶어", "Rust").techIds()).containsExactly("RUST");
        assertThat(TechQueryParser.parse("서버 개발 프로젝트 하고 싶어", "서버 개발").status()).isEqualTo(Status.NONE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"React.js 스터디 찾아요", "ReactJS로 프로젝트 하고 싶어", "react.js 공부"})
    void React_js는_React_하나로_해석한다(String query) {
        // 이전에는 React + JavaScript(.js)로 읽고 "."를 불명확한 연결로 봐서 AMBIGUOUS였다
        TechCondition condition = TechQueryParser.parse(query);

        assertThat(condition.status()).isEqualTo(Status.KNOWN);
        assertThat(condition.techIds()).containsExactly("REACT");
    }

    @Test
    void 확장자형_js는_다른_이름_뒤에서는_JavaScript로_보지_않는다() {
        TechCondition express = TechQueryParser.parse("Express.js 스터디");

        assertThat(express.status()).isNotEqualTo(Status.AMBIGUOUS);
        assertThat(express.techIds()).doesNotContain("JAVASCRIPT");
    }

    @Test
    void 등록된_js_표기와_단독_JS_TS는_그대로_해석한다() {
        assertThat(TechQueryParser.parse("Node.js 스터디").techIds()).containsExactly("NODE_JS");
        assertThat(TechQueryParser.parse("Next.js 블로그 만들기").techIds()).containsExactly("NEXT_JS");
        assertThat(TechQueryParser.parse("Vue.js 스터디").techIds()).containsExactly("VUE");
        assertThat(TechQueryParser.parse("JS 기초 스터디").techIds()).containsExactly("JAVASCRIPT");
        assertThat(TechQueryParser.parse("TS 스터디").techIds()).containsExactly("TYPESCRIPT");
    }

    @Test
    void React_js도_다른_기술과_AND로_묶인다() {
        TechCondition condition = TechQueryParser.parse("React.js와 TypeScript 프로젝트");

        assertThat(condition.status()).isEqualTo(Status.KNOWN);
        assertThat(condition.operator()).isEqualTo(Operator.AND);
        assertThat(condition.techIds()).containsExactly("REACT", "TYPESCRIPT");
    }

    @Test
    void 질문에_조건이_있으면_키워드보다_질문을_우선한다() {
        assertThat(TechQueryParser.parse("Java 또는 Kotlin 스터디", "Java").operator()).isEqualTo(Operator.OR);
    }
}
