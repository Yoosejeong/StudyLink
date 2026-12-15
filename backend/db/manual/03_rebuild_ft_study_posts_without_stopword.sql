-- 불용어가 켜진 상태로 만든 제목+본문 FULLTEXT 인덱스를 불용어 없이 재생성 (로컬/테스트 DB 전용, 운영 DB에 직접 실행 금지)
-- 데이터는 변경하지 않고 인덱스만 다시 만든다. DROP과 ADD 사이에는 FULLTEXT 검색이 실패하므로 트래픽이 없을 때 실행
-- 반드시 한 번의 mysql 실행(같은 연결)으로 실행: mysql -u<user> -p studycrewdb < db/manual/03_rebuild_ft_study_posts_without_stopword.sql

-- 불용어 설정은 인덱스 생성 시점에 고정되므로 이 연결에서만 끈다 (전역 설정 변경 없음)
SET SESSION innodb_ft_enable_stopword = OFF;

ALTER TABLE study_posts DROP INDEX ft_study_posts_title_content;
ALTER TABLE study_posts ADD FULLTEXT INDEX ft_study_posts_title_content (title, content) WITH PARSER ngram;

SHOW INDEX FROM study_posts WHERE Index_type = 'FULLTEXT';
