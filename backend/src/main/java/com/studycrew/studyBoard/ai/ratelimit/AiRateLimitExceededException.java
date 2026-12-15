package com.studycrew.studyBoard.ai.ratelimit;

import com.studycrew.studyBoard.apiPayload.exception.GeneralException;
import lombok.Getter;

@Getter
public class AiRateLimitExceededException extends GeneralException {

    private final AiRateLimitScope scope;
    private final long retryAfterSeconds;

    public AiRateLimitExceededException(AiRateLimitScope scope, long retryAfterSeconds) {
        super(scope.getErrorStatus());
        this.scope = scope;
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
