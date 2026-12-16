package com.studycrew.studyBoard.ai.hybrid.tech;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TechDictionaryTest {

    private final TechDictionary dictionary = TechDictionary.DEFAULT;

    @Test
    void 별칭은_같은_기술로_인식한다() {
        assertThat(ids("자바 스터디")).containsExactly("JAVA");
        assertThat(ids("JS 프로젝트")).containsExactly("JAVASCRIPT");
        assertThat(ids("자바스크립트 입문")).containsExactly("JAVASCRIPT");
        assertThat(ids("러스트 공부")).containsExactly("RUST");
    }

    @Test
    void 대소문자를_구분하지_않는다() {
        assertThat(ids("JAVA")).containsExactly("JAVA");
        assertThat(ids("javaScript")).containsExactly("JAVASCRIPT");
    }

    @Test
    void 부분_문자열이_겹치는_기술을_구분한다() {
        assertThat(ids("JavaScript 스터디")).containsExactly("JAVASCRIPT");
        assertThat(ids("Java 스터디")).containsExactly("JAVA");
        assertThat(ids("자바스크립트")).doesNotContain("JAVA");
        assertThat(ids("TypeScript 심화반")).containsExactly("TYPESCRIPT");
        assertThat(ids("MySQL 튜닝")).containsExactly("MYSQL");
        assertThat(ids("Node.js 서버")).containsExactly("NODE_JS");
        // 모집글 본문의 "React.js"도 React 하나로 인식해야 React 조건을 통과하고 JavaScript로 오인하지 않는다
        assertThat(ids("React.js로 블로그를 만듭니다")).containsExactly("REACT");
        assertThat(ids("Express.js 서버")).doesNotContain("JAVASCRIPT");
    }

    @Test
    void 관련_기술은_다른_기술로_인식한다() {
        assertThat(ids("React Native로 앱 개발")).containsExactly("REACT_NATIVE");
        assertThat(ids("SwiftUI 프로젝트")).containsExactly("SWIFTUI");
        assertThat(ids("Spring Boot 핵심")).containsExactly("SPRING_BOOT");
        assertThat(dictionary.mentions("React Native로 앱 개발", "REACT")).isFalse();
        assertThat(dictionary.mentions("SwiftUI 프로젝트", "SWIFT")).isFalse();
    }

    @Test
    void 사전에서_별칭과_관련_기술은_분리되어_있다() {
        TechTerm react = dictionary.term("REACT").orElseThrow();

        assertThat(react.aliases()).containsExactlyInAnyOrder("react", "react.js", "reactjs", "리액트");
        assertThat(react.related()).contains("REACT_NATIVE");
    }

    @Test
    void 상위_기술은_이어서_따라간다() {
        assertThat(dictionary.withBroader(List.of("SPRING_BOOT"))).containsExactlyInAnyOrder("SPRING_BOOT", "SPRING", "JAVA");
        assertThat(dictionary.withBroader(List.of("MYSQL"))).containsExactlyInAnyOrder("MYSQL", "SQL");
        // 관련 기술(related)은 상위 기술로 따라가지 않는다
        assertThat(dictionary.withBroader(List.of("KUBERNETES"))).containsExactly("KUBERNETES");
        assertThat(dictionary.withBroader(List.of("REACT_NATIVE"))).containsExactly("REACT_NATIVE");
    }

    @Test
    void 한글_조사가_붙어도_인식한다() {
        assertThat(ids("React로 만든다")).containsExactly("REACT");
        assertThat(ids("Java를 배운다")).containsExactly("JAVA");
        assertThat(ids("도커와 쿠버네티스")).containsExactly("DOCKER", "KUBERNETES");
    }

    @Test
    void 여러_단어_표기는_띄어쓰기_유무를_허용한다() {
        assertThat(ids("SpringBoot")).containsExactly("SPRING_BOOT");
        assertThat(ids("spring   boot")).containsExactly("SPRING_BOOT");
        assertThat(ids("스프링부트")).containsExactly("SPRING_BOOT");
    }

    @Test
    void 분야_단어는_기술로_인식하지_않는다() {
        assertThat(ids("서버 개발 프로젝트 하고 싶어")).isEmpty();
        assertThat(ids("클라우드 인프라 공부")).isEmpty();
        assertThat(ids("백엔드 모바일 머신러닝")).isEmpty();
    }

    @Test
    void 등장_순서대로_반환한다() {
        assertThat(ids("Vue와 React 그리고 Svelte")).containsExactly("VUE", "REACT", "SVELTE");
    }

    private List<String> ids(String text) {
        return dictionary.findMentions(text).stream().map(TechDictionary.TechMention::techId).toList();
    }
}
