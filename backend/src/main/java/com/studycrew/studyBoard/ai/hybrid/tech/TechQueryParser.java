package com.studycrew.studyBoard.ai.hybrid.tech;

import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Operator;
import com.studycrew.studyBoard.ai.hybrid.tech.TechCondition.Status;
import com.studycrew.studyBoard.ai.hybrid.tech.TechDictionary.TechMention;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 검색 질문에서 기술 조건을 해석한다. 단일 기술, 명확한 AND, 명확한 OR만 조건으로 확정하고
 * 연결이 섞이거나 불명확하면 AMBIGUOUS로 분류해 의도를 임의로 정하지 않는다.
 */
public final class TechQueryParser {

    private static final Set<String> AND_CONNECTORS = Set.of("와", "과", "랑", "이랑", "하고", "및", "그리고", "and", "&", "+");
    private static final Set<String> OR_CONNECTORS = Set.of("또는", "혹은", "나", "이나", "아니면", "or", "/");

    // 기술 맥락어 앞의 영문이라도 기술명이 아닌 일반 단어·약어
    private static final Set<String> GENERAL_WORDS = Set.of(
            "study", "project", "team", "side", "backend", "frontend", "fullstack", "server", "client", "app", "web",
            "api", "it", "ai", "ml", "dl", "cs", "ui", "ux", "qa", "pm", "mvp", "dev", "devops", "data", "cloud",
            "mbti", "toeic", "toefl", "opic", "ielts", "sat", "gre", "ncs", "psat", "ok", "online", "offline");

    // 맥락어 바로 앞에 오는 개발 개념 영단어 (Clean Architecture, Design Pattern, Clean Code 등의 마지막 단어).
    // 기술명이 아니라 학습 주제라 미등록 기술 조건으로 추출하지 않고 의미 검색을 유지한다
    private static final Set<String> CONCEPT_WORDS = Set.of("architecture", "design", "pattern", "code", "clean");

    // 영문으로 시작하는 2자 이상 표기 (C++, C#, Node.js 같은 기호 포함)
    private static final Pattern LATIN_TOKEN = Pattern.compile("(?<![a-z0-9])[a-z][a-z0-9+#.]*[a-z0-9+#]");

    // 표기 바로 뒤(조사 허용)에 기술 맥락어가 와야 미등록 기술명으로 판단
    private static final Pattern TECH_CONTEXT = Pattern.compile(
            "^(?:으로|로|을|를|이랑|랑|와|과)?\\s*(?:스터디|공부|프로젝트|개발|강의|언어|프레임워크|라이브러리|기반|실습|입문)");

    private TechQueryParser() {}

    /** 자연어 질문에서 조건이 없으면 키워드로 한 번 더 해석한다. */
    public static TechCondition parse(String query, String keyword) {
        TechCondition fromQuery = parse(query);
        if (fromQuery.status() != Status.NONE || keyword == null || keyword.isBlank()) {
            return fromQuery;
        }
        return parse(keyword);
    }

    public static TechCondition parse(String text) {
        if (text == null || text.isBlank()) {
            return TechCondition.none();
        }
        String normalized = TechDictionary.normalize(text);
        List<Term> terms = new ArrayList<>();
        List<TechMention> known = TechDictionary.DEFAULT.findMentions(normalized);
        known.forEach(m -> terms.add(new Term(m.techId(), null, m.start(), m.end())));
        unknownTerms(normalized, known).forEach(terms::add);
        if (terms.isEmpty()) {
            return TechCondition.none();
        }
        terms.sort(Comparator.comparingInt(Term::start));
        List<Term> distinct = dedupeConsecutive(terms);

        Operator operator = Operator.AND;
        if (distinct.size() > 1) {
            Connector connector = null;
            for (int i = 1; i < distinct.size(); i++) {
                Connector gap = connector(normalized.substring(distinct.get(i - 1).end(), distinct.get(i).start()));
                if (gap == Connector.UNCLEAR || (connector != null && connector != gap)) {
                    return condition(Status.AMBIGUOUS, Operator.AND, distinct);
                }
                connector = gap;
            }
            operator = connector == Connector.OR ? Operator.OR : Operator.AND;
        }
        boolean hasUnknown = distinct.stream().anyMatch(t -> t.unknownTerm() != null);
        return condition(hasUnknown ? Status.UNKNOWN : Status.KNOWN, operator, distinct);
    }

    private static List<Term> unknownTerms(String normalized, List<TechMention> known) {
        List<Term> unknown = new ArrayList<>();
        Matcher matcher = LATIN_TOKEN.matcher(normalized);
        while (matcher.find()) {
            String token = matcher.group();
            int start = matcher.start();
            int end = matcher.end();
            boolean partOfKnown = known.stream().anyMatch(m -> start < m.end() && m.start() < end);
            if (partOfKnown || isGeneralWord(token)) {
                continue;
            }
            if (TECH_CONTEXT.matcher(normalized.substring(end)).find()) {
                unknown.add(new Term(null, token, start, end));
            }
        }
        return unknown;
    }

    // 복수형(Design Patterns)도 같은 단어로 본다
    private static boolean isGeneralWord(String token) {
        if (GENERAL_WORDS.contains(token) || CONCEPT_WORDS.contains(token)) {
            return true;
        }
        if (token.length() > 2 && token.endsWith("s")) {
            String singular = token.substring(0, token.length() - 1);
            return GENERAL_WORDS.contains(singular) || CONCEPT_WORDS.contains(singular);
        }
        return false;
    }

    // "자바 Java 스터디"처럼 같은 기술이 연달아 나오면 하나로 본다
    private static List<Term> dedupeConsecutive(List<Term> terms) {
        List<Term> result = new ArrayList<>();
        for (Term term : terms) {
            if (!result.isEmpty() && result.get(result.size() - 1).key().equals(term.key())) {
                Term last = result.remove(result.size() - 1);
                result.add(new Term(last.techId(), last.unknownTerm(), last.start(), term.end()));
            } else {
                result.add(term);
            }
        }
        return result;
    }

    // 두 기술 사이가 연결어(와 구두점)로만 이뤄졌을 때만 AND/OR로 인정
    private static Connector connector(String gap) {
        String[] tokens = gap.replace(",", " ").trim().split("\\s+");
        if (tokens.length == 0 || tokens[0].isEmpty()) {
            return Connector.UNCLEAR;
        }
        if (Arrays.stream(tokens).allMatch(AND_CONNECTORS::contains)) {
            return Connector.AND;
        }
        if (Arrays.stream(tokens).allMatch(OR_CONNECTORS::contains)) {
            return Connector.OR;
        }
        return Connector.UNCLEAR;
    }

    private static TechCondition condition(Status status, Operator operator, List<Term> terms) {
        List<String> techIds = terms.stream().filter(t -> t.techId() != null).map(Term::techId).distinct().toList();
        List<String> unknown = terms.stream().filter(t -> t.unknownTerm() != null).map(Term::unknownTerm).distinct().toList();
        return new TechCondition(status, operator, techIds, unknown);
    }

    private enum Connector { AND, OR, UNCLEAR }

    private record Term(String techId, String unknownTerm, int start, int end) {
        String key() {
            return techId != null ? techId : "?" + unknownTerm;
        }
    }
}
