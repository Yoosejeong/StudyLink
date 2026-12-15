package com.studycrew.studyBoard.support;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Statement;

/**
 * 테스트 스키마에 db/manual/01 스크립트와 같은 설정으로 제목+본문 FULLTEXT 인덱스를 만든다.
 * 불용어 설정은 인덱스 생성 시점에 고정되므로, 설정과 인덱스 생성을 같은 연결에서 실행한다.
 */
public final class FulltextIndexTestSupport {

    private FulltextIndexTestSupport() {}

    public static void createTitleContentIndex(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET SESSION innodb_ft_enable_stopword = OFF");
                statement.execute("ALTER TABLE study_posts ADD FULLTEXT INDEX ft_study_posts_title_content "
                        + "(title, content) WITH PARSER ngram");
                // 커넥션 풀로 돌아가는 연결의 세션 설정을 원래대로 되돌린다
                statement.execute("SET SESSION innodb_ft_enable_stopword = DEFAULT");
            }
            return null;
        });
    }
}
