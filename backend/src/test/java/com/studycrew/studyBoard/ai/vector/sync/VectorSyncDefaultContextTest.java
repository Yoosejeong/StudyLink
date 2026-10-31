package com.studycrew.studyBoard.ai.vector.sync;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/** Vector 검색을 켜지 않은 기본 설정(운영과 동일)에서는 동기화 요청을 기록하지 않고 처리기·outbox도 만들지 않는다. */
@SpringBootTest
class VectorSyncDefaultContextTest {

    @Autowired
    ApplicationContext context;

    @Test
    void 기본_설정에서는_아무것도_기록하지_않는다() {
        assertThat(context.getBean(VectorSyncRecorder.class)).isInstanceOf(NoOpVectorSyncRecorder.class);
        assertThat(context.getBeanNamesForType(VectorSyncOutboxRepository.class)).isEmpty();
        assertThat(context.getBeanNamesForType(VectorSyncProcessor.class)).isEmpty();
        assertThat(context.getBeanNamesForType(VectorSyncScheduler.class)).isEmpty();
    }
}
