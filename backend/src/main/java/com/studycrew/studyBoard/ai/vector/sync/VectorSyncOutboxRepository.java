package com.studycrew.studyBoard.ai.vector.sync;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * vector_sync_outbox 접근. JPA 엔티티로 만들지 않아 Vector 검색을 켜지 않은 환경의 스키마에는 영향을 주지 않는다.
 * 테이블은 Vector 검색을 켠 환경에서만 시작 시 생성한다 (db/manual/04 스크립트와 동일).
 */
@Repository
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.vector", name = "enabled", havingValue = "true")
public class VectorSyncOutboxRepository {

    static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS vector_sync_outbox (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                study_post_id BIGINT NOT NULL,
                sync_type VARCHAR(20) NOT NULL,
                status VARCHAR(20) NOT NULL,
                attempts INT NOT NULL DEFAULT 0,
                next_attempt_at DATETIME(6) NOT NULL,
                last_error VARCHAR(500) NULL,
                created_at DATETIME(6) NOT NULL,
                updated_at DATETIME(6) NOT NULL,
                INDEX ix_vector_sync_outbox_due (status, next_attempt_at, id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """;

    private static final RowMapper<OutboxRow> ROW_MAPPER = (rs, rowNum) -> new OutboxRow(
            rs.getLong("id"), rs.getLong("study_post_id"), VectorSyncType.valueOf(rs.getString("sync_type")),
            OutboxStatus.valueOf(rs.getString("status")), rs.getInt("attempts"));

    private final JdbcTemplate jdbcTemplate;

    @PostConstruct
    void createTableIfNotExists() {
        jdbcTemplate.execute(CREATE_TABLE);
    }

    public void insert(Long studyPostId, VectorSyncType type) {
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update("""
                INSERT INTO vector_sync_outbox (study_post_id, sync_type, status, attempts, next_attempt_at, created_at, updated_at)
                VALUES (?, ?, 'PENDING', 0, ?, ?, ?)
                """, studyPostId, type.name(), now, now, now);
    }

    public List<OutboxRow> findDue(int limit) {
        return jdbcTemplate.query("""
                SELECT id, study_post_id, sync_type, status, attempts FROM vector_sync_outbox
                WHERE status = 'PENDING' AND next_attempt_at <= ?
                ORDER BY id LIMIT ?
                """, ROW_MAPPER, Timestamp.valueOf(LocalDateTime.now()), limit);
    }

    public void markDone(Collection<Long> ids) {
        updateRows("status = 'DONE', last_error = NULL", List.of(), ids);
    }

    public void markRetry(Collection<Long> ids, int attempts, LocalDateTime nextAttemptAt, String error) {
        updateRows("attempts = ?, next_attempt_at = ?, last_error = ?", List.of(attempts, nextAttemptAt, error), ids);
    }

    public void markFailed(Collection<Long> ids, int attempts, String error) {
        updateRows("status = 'FAILED', attempts = ?, last_error = ?", List.of(attempts, error), ids);
    }

    private void updateRows(String setClause, List<Object> setArgs, Collection<Long> ids) {
        String placeholders = ids.stream().map(id -> "?").collect(Collectors.joining(","));
        Object[] args = Stream.of(setArgs.stream(), Stream.of(LocalDateTime.now()), ids.stream())
                .flatMap(s -> s)
                .toArray();
        jdbcTemplate.update("UPDATE vector_sync_outbox SET " + setClause + ", updated_at = ? WHERE id IN (" + placeholders + ")", args);
    }

    public enum OutboxStatus { PENDING, DONE, FAILED }

    public record OutboxRow(long id, long studyPostId, VectorSyncType type, OutboxStatus status, int attempts) {}
}
