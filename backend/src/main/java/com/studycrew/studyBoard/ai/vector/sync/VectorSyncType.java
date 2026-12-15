package com.studycrew.studyBoard.ai.vector.sync;

/**
 * 동기화 요청 사유. 처리 시에는 사유와 관계없이 MySQL의 최신 상태를 기준으로 반영하므로 기록·로그 용도다.
 */
public enum VectorSyncType {
    /** 등록, 제목·본문 수정 */
    CONTENT,
    /** 모집 마감 등 상태 변경 */
    STATUS,
    /** 삭제 */
    DELETE
}
