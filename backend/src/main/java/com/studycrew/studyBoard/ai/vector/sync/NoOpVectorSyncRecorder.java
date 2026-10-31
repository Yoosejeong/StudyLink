package com.studycrew.studyBoard.ai.vector.sync;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Vector 검색을 켜지 않은 환경(운영, 테스트 기본값)에서는 아무것도 기록하지 않는다. */
@Component
@ConditionalOnProperty(prefix = "app.vector", name = "enabled", havingValue = "false", matchIfMissing = true)
public class NoOpVectorSyncRecorder implements VectorSyncRecorder {

    @Override
    public void record(Long studyPostId, VectorSyncType type) {
    }
}
