-- Qdrant 동기화 요청(outbox) 테이블 (Vector 검색을 켠 로컬/개발 환경 전용, 운영 DB에 직접 실행 금지)
-- app.vector.enabled=true인 애플리케이션은 시작 시 같은 DDL을 자동 실행한다 (VectorSyncOutboxRepository)
-- 실행: mysql -u<user> -p studycrewdb < db/manual/04_create_vector_sync_outbox.sql

CREATE TABLE IF NOT EXISTS vector_sync_outbox (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    study_post_id BIGINT NOT NULL,
    sync_type VARCHAR(20) NOT NULL,          -- CONTENT / STATUS / DELETE (기록용)
    status VARCHAR(20) NOT NULL,             -- PENDING / DONE / FAILED
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,    -- 재시도 대기 (10초부터 2배씩, 최대 10분)
    last_error VARCHAR(500) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX ix_vector_sync_outbox_due (status, next_attempt_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 최종 실패(5회) 요청 확인: SELECT * FROM vector_sync_outbox WHERE status = 'FAILED';
-- 다시 시도: UPDATE vector_sync_outbox SET status = 'PENDING', attempts = 0, next_attempt_at = NOW(6) WHERE status = 'FAILED';
