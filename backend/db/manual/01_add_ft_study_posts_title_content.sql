-- 제목+본문 FULLTEXT 인덱스 추가 (로컬/테스트 DB 전용, 운영 DB에 직접 실행 금지)
-- 프로젝트에 Flyway/Liquibase가 없어 수동 실행용으로 작성
-- 검색 API/AI Tool이 사용하는 MATCH(title, content)에 필요한 인덱스. 이미 존재하면 아무 작업도 하지 않음
-- 실행: mysql -u<user> -p studycrewdb < db/manual/01_add_ft_study_posts_title_content.sql
-- 이미 불용어가 켜진 상태로 만든 인덱스가 있다면 03_rebuild_ft_study_posts_without_stopword.sql로 재생성

-- MySQL 기본 불용어(a, i, in, is ...)가 켜져 있으면 ngram(2) 토큰 중 불용어를 포함한 토큰이 모두 제외되어
-- "Java"(ja·av·va)가 검색되지 않고 "JavaScript"가 TypeScript에 매칭된다.
-- 불용어 설정은 인덱스 생성 시점에 인덱스에 고정되므로, 인덱스를 만드는 이 연결에서만 끈다 (전역 설정 변경 없음)
SET SESSION innodb_ft_enable_stopword = OFF;

SET @index_exists := (
    SELECT COUNT(*)
    FROM information_schema.STATISTICS
    WHERE table_schema = DATABASE()
      AND table_name = 'study_posts'
      AND index_name = 'ft_study_posts_title_content'
);

SET @ddl := IF(
    @index_exists = 0,
    'ALTER TABLE study_posts ADD FULLTEXT INDEX ft_study_posts_title_content (title, content) WITH PARSER ngram',
    'SELECT ''ft_study_posts_title_content already exists'' AS message'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SHOW INDEX FROM study_posts WHERE Index_type = 'FULLTEXT';
