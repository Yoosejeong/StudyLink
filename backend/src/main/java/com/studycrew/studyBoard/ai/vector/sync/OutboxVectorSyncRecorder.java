package com.studycrew.studyBoard.ai.vector.sync;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 모집글 변경과 같은 트랜잭션에서 outbox 행을 저장한다. 모집글 변경이 롤백되면 동기화 요청도 남지 않고,
 * 커밋되면 앱이 재시작되어도 요청이 사라지지 않는다. Gemini·Qdrant는 이 트랜잭션 안에서 호출하지 않는다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.vector", name = "enabled", havingValue = "true")
public class OutboxVectorSyncRecorder implements VectorSyncRecorder {

    private final VectorSyncOutboxRepository outboxRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Long studyPostId, VectorSyncType type) {
        outboxRepository.insert(studyPostId, type);
    }
}
