package com.studycrew.studyBoard.ai.hybrid.tech;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 기술명 사전과 텍스트 내 기술 언급 탐지.
 * - 대소문자 무시, 영문 표기는 앞뒤가 영문·숫자가 아니어야 인정 (Java ≠ JavaScript, 한글 조사는 허용)
 * - 여러 단어 표기는 띄어쓰기 유무를 허용 (Spring Boot = SpringBoot)
 * - 겹치는 표기는 가장 긴 표기를 우선 (React Native 안의 React, 자바스크립트 안의 자바는 별도로 인정하지 않음)
 */
public final class TechDictionary {

    /**
     * "React.js", "Express.js"처럼 다른 이름 뒤에 붙는 확장자형 별칭.
     * 바로 앞이 "."이면 독립된 기술로 보지 않는다 (React.js를 React + JavaScript로 읽어 AMBIGUOUS가 되던 문제).
     * DEFAULT 생성 중 AliasPattern.of에서 쓰므로 DEFAULT보다 먼저 선언해야 한다.
     */
    private static final Set<String> DOT_SUFFIX_ALIASES = Set.of("js", "ts");

    public static final TechDictionary DEFAULT = new TechDictionary(List.of(
            TechTerm.of("JAVA", List.of("java", "자바"), Set.of("KOTLIN", "SPRING")),
            TechTerm.of("JAVASCRIPT", List.of("javascript", "js", "자바스크립트"), Set.of("TYPESCRIPT", "NODE_JS")),
            TechTerm.of("TYPESCRIPT", List.of("typescript", "ts", "타입스크립트"), Set.of("JAVASCRIPT")),
            TechTerm.of("PYTHON", List.of("python", "파이썬")),
            TechTerm.of("KOTLIN", List.of("kotlin", "코틀린"), Set.of("JAVA", "ANDROID")),
            TechTerm.of("SWIFT", List.of("swift", "스위프트"), Set.of("SWIFTUI", "IOS")),
            TechTerm.of("SWIFTUI", List.of("swiftui"), Set.of("SWIFT", "IOS")),
            TechTerm.of("RUST", List.of("rust", "러스트")),
            TechTerm.of("GO", List.of("golang", "go언어")),
            TechTerm.of("CPP", List.of("c++", "cpp")),
            TechTerm.of("CSHARP", List.of("c#")),
            TechTerm.of("SPRING", List.of("spring", "스프링"), Set.of("SPRING_BOOT", "JAVA")).withBroader("JAVA"),
            TechTerm.of("SPRING_BOOT", List.of("spring boot", "스프링 부트"), Set.of("SPRING", "JAVA")).withBroader("SPRING"),
            TechTerm.of("JPA", List.of("jpa")).withBroader("JAVA"),
            TechTerm.of("DJANGO", List.of("django", "장고"), Set.of("PYTHON")).withBroader("PYTHON"),
            TechTerm.of("NODE_JS", List.of("node.js", "nodejs"), Set.of("JAVASCRIPT")).withBroader("JAVASCRIPT"),
            TechTerm.of("REACT", List.of("react", "react.js", "reactjs", "리액트"), Set.of("REACT_NATIVE", "NEXT_JS")),
            TechTerm.of("REACT_NATIVE", List.of("react native", "리액트 네이티브"), Set.of("REACT")),
            TechTerm.of("NEXT_JS", List.of("next.js", "nextjs"), Set.of("REACT")).withBroader("REACT"),
            TechTerm.of("VUE", List.of("vue", "vue.js")),
            TechTerm.of("SVELTE", List.of("svelte", "sveltekit")),
            TechTerm.of("FLUTTER", List.of("flutter", "플러터")),
            TechTerm.of("ANDROID", List.of("android", "안드로이드"), Set.of("KOTLIN")),
            TechTerm.of("IOS", List.of("ios"), Set.of("SWIFT")),
            TechTerm.of("DOCKER", List.of("docker", "도커"), Set.of("KUBERNETES")),
            TechTerm.of("KUBERNETES", List.of("kubernetes", "k8s", "쿠버네티스"), Set.of("DOCKER")),
            TechTerm.of("AWS", List.of("aws"), Set.of("EC2", "RDS")),
            TechTerm.of("EC2", List.of("ec2"), Set.of("AWS")).withBroader("AWS"),
            TechTerm.of("RDS", List.of("rds"), Set.of("AWS")).withBroader("AWS"),
            TechTerm.of("SQL", List.of("sql"), Set.of("MYSQL", "POSTGRESQL")),
            TechTerm.of("MYSQL", List.of("mysql"), Set.of("SQL")).withBroader("SQL"),
            TechTerm.of("POSTGRESQL", List.of("postgresql", "postgres"), Set.of("SQL")).withBroader("SQL"),
            TechTerm.of("REDIS", List.of("redis")),
            TechTerm.of("LINUX", List.of("linux", "리눅스")),
            TechTerm.of("GITHUB_ACTIONS", List.of("github actions")),
            TechTerm.of("PROMETHEUS", List.of("prometheus", "프로메테우스")),
            TechTerm.of("GRAFANA", List.of("grafana", "그라파나")),
            TechTerm.of("PANDAS", List.of("pandas")).withBroader("PYTHON"),
            TechTerm.of("NUMPY", List.of("numpy")).withBroader("PYTHON"),
            TechTerm.of("PYTORCH", List.of("pytorch", "파이토치")).withBroader("PYTHON"),
            TechTerm.of("TENSORFLOW", List.of("tensorflow", "텐서플로")),
            TechTerm.of("UNITY", List.of("unity", "유니티"))
    ));

    private final Map<String, TechTerm> terms;
    private final List<AliasPattern> patterns;

    public TechDictionary(List<TechTerm> terms) {
        this.terms = terms.stream().collect(Collectors.toMap(TechTerm::id, t -> t, (a, b) -> a, LinkedHashMap::new));
        this.patterns = terms.stream()
                .flatMap(term -> term.aliases().stream().map(alias -> AliasPattern.of(term.id(), alias)))
                .toList();
    }

    public Optional<TechTerm> term(String id) {
        return Optional.ofNullable(terms.get(id));
    }

    /** 기술 ID와 그 상위 기술 전체 (Spring Boot → Spring → Java처럼 이어서 따라간다) */
    public Set<String> withBroader(Collection<String> techIds) {
        Set<String> result = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>(techIds);
        while (!pending.isEmpty()) {
            String id = pending.pop();
            if (result.add(id)) {
                term(id).ifPresent(term -> pending.addAll(term.broader()));
            }
        }
        return result;
    }

    /** 텍스트에 등장한 기술 언급 (등장 순서, 겹치면 긴 표기 우선) */
    public List<TechMention> findMentions(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = normalize(text);
        List<TechMention> all = new ArrayList<>();
        for (AliasPattern alias : patterns) {
            Matcher matcher = alias.pattern().matcher(normalized);
            while (matcher.find()) {
                all.add(new TechMention(alias.techId(), matcher.start(), matcher.end()));
            }
        }
        all.sort(Comparator.comparingInt((TechMention m) -> m.end() - m.start()).reversed()
                .thenComparingInt(TechMention::start));

        List<TechMention> selected = new ArrayList<>();
        for (TechMention mention : all) {
            if (selected.stream().noneMatch(mention::overlaps)) {
                selected.add(mention);
            }
        }
        selected.sort(Comparator.comparingInt(TechMention::start));
        return selected;
    }

    public boolean mentions(String text, String techId) {
        return findMentions(text).stream().anyMatch(m -> m.techId().equals(techId));
    }

    static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT);
    }

    /** 영문·숫자가 바로 앞뒤에 붙지 않은 표기만 인정하는 패턴 (여러 단어는 띄어쓰기 유무 허용) */
    static Pattern boundaryPattern(String literal) {
        String body = Arrays.stream(normalize(literal).trim().split("\\s+"))
                .map(Pattern::quote)
                .collect(Collectors.joining("\\s*"));
        return Pattern.compile("(?<![a-z0-9])" + body + "(?![a-z0-9])");
    }

    public record TechMention(String techId, int start, int end) {
        boolean overlaps(TechMention other) {
            return start < other.end && other.start < end;
        }
    }

    private record AliasPattern(String techId, Pattern pattern) {
        static AliasPattern of(String techId, String alias) {
            Pattern pattern = DOT_SUFFIX_ALIASES.contains(alias)
                    ? Pattern.compile("(?<![a-z0-9.])" + Pattern.quote(alias) + "(?![a-z0-9])")
                    : boundaryPattern(alias);
            return new AliasPattern(techId, pattern);
        }
    }
}
