package com.studycrew.studyBoard.evaluation;

import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorService.IndexResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 검색 평가 v2 전용 환경을 만든다. 개발 DB·컬렉션(studycrewdb, study_posts)은 건드리지 않는다.
 * 1) studycrewdb_eval 스키마를 엔티티 기준으로 새로 생성 (ddl-auto=create)
 * 2) db/eval/01_seed_eval_posts.sql 실행 (88건, 삭제 3건 포함)
 * 3) 불용어 없이 FULLTEXT(ngram) 인덱스 생성
 * 4) Qdrant study_posts_eval 컬렉션에 삭제되지 않은 글을 색인 (Gemini Embedding 호출)
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_eval?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create",
        "spring.jpa.show-sql=false",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=study_posts_eval",
        "app.vector.dimensions=768",
        "app.vector.embedding-model=gemini-embedding-001",
        "app.vector.gemini-api-key=${GEMINI_API_KEY}"
})
@EnabledIfEnvironmentVariable(named = "SEARCH_EVAL_SETUP", matches = "true")
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
class EvalDatasetSetupTest {

    private static final int TOTAL_POSTS = 88;
    private static final int DELETED_POSTS = 3;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StudyPostVectorService vectorService;

    @Test
    void setUp() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("studycrewdb_eval");

        jdbc.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource("db/eval/01_seed_eval_posts.sql"));
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET SESSION innodb_ft_enable_stopword = OFF");
                statement.execute("ALTER TABLE study_posts ADD FULLTEXT INDEX ft_study_posts_title_content "
                        + "(title, content) WITH PARSER ngram");
            }
            return null;
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM study_posts", Integer.class)).isEqualTo(TOTAL_POSTS);

        IndexResult result = vectorService.indexAll();
        System.out.println("EVAL_SETUP " + result);
        assertThat(result.indexedPosts()).isEqualTo(TOTAL_POSTS - DELETED_POSTS);
        assertThat(result.totalPoints()).isEqualTo(TOTAL_POSTS - DELETED_POSTS);
    }
}
