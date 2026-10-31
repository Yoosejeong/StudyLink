package com.studycrew.studyBoard.ai.vector.sync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 대기 중인 Qdrant 동기화 요청을 주기적으로 처리한다. 테스트에서는 꺼 두고 processDue()를 직접 호출한다. */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${app.vector.enabled:false} and ${app.vector.sync.scheduler-enabled:true}")
public class VectorSyncScheduler {

    private final VectorSyncProcessor processor;

    @Scheduled(initialDelayString = "${app.vector.sync.poll-interval-ms:5000}",
            fixedDelayString = "${app.vector.sync.poll-interval-ms:5000}")
    public void run() {
        try {
            VectorSyncProcessor.SyncSummary summary = processor.processDue();
            if (summary.posts() > 0) {
                log.info("Qdrant 동기화 배치: posts={}, succeeded={}, failed={}",
                        summary.posts(), summary.succeeded(), summary.failed());
            }
        } catch (RuntimeException e) {
            // outbox 조회 자체가 실패해도 다음 주기에 다시 시도
            log.error("Qdrant 동기화 배치 실패: {}", e.toString());
        }
    }
}
