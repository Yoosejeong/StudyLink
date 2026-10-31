package com.studycrew.studyBoard.ai.vector.sync;

import com.studycrew.studyBoard.ai.vector.GeminiEmbedder;
import com.studycrew.studyBoard.ai.vector.StudyPostEmbeddingText;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorStore;
import com.studycrew.studyBoard.ai.vector.sync.VectorSyncOutboxRepository.OutboxRow;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import io.qdrant.client.grpc.JsonWithInt.Value;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 커밋된 outbox 요청을 꺼내 Qdrant에 반영한다.
 * 요청 사유와 관계없이 MySQL의 최신 상태를 다시 읽어 반영하므로, 중복 실행되거나 순서가 바뀌어도 결과가 같다.
 * - 없거나 삭제됨 → point 삭제
 * - 임베딩 텍스트가 같음 → 상태 payload만 갱신 (Gemini 호출 없음)
 * - 새 글이거나 내용이 바뀜 → 임베딩 후 upsert
 * 단일 인스턴스 기준이며, 여러 인스턴스에서 실행하려면 행 잠금(SELECT ... FOR UPDATE SKIP LOCKED)이 필요하다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.vector", name = "enabled", havingValue = "true")
public class VectorSyncProcessor {

    static final int BATCH_SIZE = 50;
    static final int MAX_ATTEMPTS = 5;
    static final Duration BASE_BACKOFF = Duration.ofSeconds(10);
    static final Duration MAX_BACKOFF = Duration.ofMinutes(10);

    private final VectorSyncOutboxRepository outboxRepository;
    private final StudyPostRepository studyPostRepository;
    private final GeminiEmbedder geminiEmbedder;
    private final StudyPostVectorStore vectorStore;

    public SyncSummary processDue() {
        List<OutboxRow> rows = outboxRepository.findDue(BATCH_SIZE);
        if (rows.isEmpty()) {
            return SyncSummary.EMPTY;
        }
        // 같은 모집글의 대기 요청은 최신 상태로 한 번만 반영 (등록 직후 수정 시 임베딩 1회)
        Map<Long, List<OutboxRow>> byPost = rows.stream()
                .collect(Collectors.groupingBy(OutboxRow::studyPostId, LinkedHashMap::new, Collectors.toList()));

        int succeeded = 0;
        int failed = 0;
        for (Map.Entry<Long, List<OutboxRow>> entry : byPost.entrySet()) {
            List<Long> rowIds = entry.getValue().stream().map(OutboxRow::id).toList();
            try {
                vectorStore.ensureCollection();
                SyncAction action = sync(entry.getKey());
                outboxRepository.markDone(rowIds);
                succeeded++;
                log.info("Qdrant 동기화 완료: studyPostId={}, action={}, requests={}", entry.getKey(), action,
                        entry.getValue().stream().map(OutboxRow::type).toList());
            } catch (RuntimeException e) {
                failed++;
                handleFailure(entry.getKey(), entry.getValue(), e);
            }
        }
        return new SyncSummary(byPost.size(), succeeded, failed);
    }

    private SyncAction sync(long studyPostId) {
        Optional<StudyPost> found = studyPostRepository.findById(studyPostId);
        if (found.isEmpty() || found.get().isDeleted()) {
            vectorStore.delete(studyPostId);
            return SyncAction.DELETED;
        }
        StudyPost post = found.get();
        String hash = StudyPostEmbeddingText.hash(post);
        boolean sameText = vectorStore.findPayload(studyPostId)
                .map(payload -> payload.getOrDefault(StudyPostVectorStore.TEXT_HASH, Value.getDefaultInstance()).getStringValue())
                .filter(hash::equals)
                .isPresent();
        if (sameText) {
            vectorStore.updateStatus(studyPostId, post.getStudyStatus());
            return SyncAction.STATUS_UPDATED;
        }
        float[] vector = geminiEmbedder.embedDocuments(List.of(StudyPostEmbeddingText.of(post))).get(0);
        vectorStore.upsert(List.of(post), List.of(vector));
        return SyncAction.EMBEDDED;
    }

    private void handleFailure(long studyPostId, List<OutboxRow> group, RuntimeException e) {
        List<Long> rowIds = group.stream().map(OutboxRow::id).toList();
        int attempts = group.stream().mapToInt(OutboxRow::attempts).max().orElse(0) + 1;
        String error = truncate(exceptionChain(e));
        if (attempts >= MAX_ATTEMPTS) {
            outboxRepository.markFailed(rowIds, attempts, error);
            log.error("Qdrant 동기화 최종 실패 (백필 필요): studyPostId={}, attempts={}, error={}", studyPostId, attempts, error);
            return;
        }
        LocalDateTime nextAttemptAt = LocalDateTime.now().plus(backoff(attempts));
        outboxRepository.markRetry(rowIds, attempts, nextAttemptAt, error);
        log.warn("Qdrant 동기화 실패, 재시도 예정: studyPostId={}, attempts={}, nextAttemptAt={}, error={}",
                studyPostId, attempts, nextAttemptAt, error);
    }

    // 10초, 20초, 40초 ... 최대 10분
    static Duration backoff(int attempts) {
        Duration delay = BASE_BACKOFF.multipliedBy(1L << Math.min(attempts - 1, 16));
        return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
    }

    // 감싼 예외만 남기면 실제 원인(예: Gemini 429)을 알 수 없어 원인 예외까지 기록 (API 키는 예외 메시지에 포함되지 않음)
    private String exceptionChain(Throwable e) {
        List<String> chain = new ArrayList<>();
        for (Throwable t = e; t != null && chain.size() < 3; t = t.getCause()) {
            chain.add(t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return String.join(" <- ", chain);
    }

    private String truncate(String value) {
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    public enum SyncAction { EMBEDDED, STATUS_UPDATED, DELETED }

    public record SyncSummary(int posts, int succeeded, int failed) {
        static final SyncSummary EMPTY = new SyncSummary(0, 0, 0);
    }
}
