package com.studycrew.studyBoard.ai.ratelimit;

import com.studycrew.studyBoard.apiPayload.code.status.ErrorStatus;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Lua 스크립트가 거절 사유로 반환하는 한도. */
@Getter
@RequiredArgsConstructor
public enum AiRateLimitScope {
    USER_MINUTE(ErrorStatus._AI_SEARCH_USER_LIMIT_EXCEEDED),
    USER_DAY(ErrorStatus._AI_SEARCH_USER_LIMIT_EXCEEDED),
    GLOBAL_MINUTE(ErrorStatus._AI_SEARCH_GLOBAL_LIMIT_EXCEEDED),
    GLOBAL_DAY(ErrorStatus._AI_SEARCH_GLOBAL_LIMIT_EXCEEDED);

    private final ErrorStatus errorStatus;
}
