package com.studycrew.studyBoard.ai.vector.sync;

/** 모집글 변경을 Qdrant에 반영하도록 요청을 남긴다. 호출한 트랜잭션과 함께 커밋·롤백된다. */
public interface VectorSyncRecorder {

    void record(Long studyPostId, VectorSyncType type);
}
