package com.studycrew.studyBoard.ai;

import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import org.springframework.util.StringUtils;

import java.io.InterruptedIOException;
import java.util.List;

/**
 * google-genai SDK의 HTTP 설정과 timeout 판별.
 * SDK 기본값은 연결·읽기·쓰기 timeout이 0(무제한)이고 RetryInterceptor가 최대 5회 재시도한다.
 */
public final class GeminiHttp {

    private GeminiHttp() {}

    /**
     * @param timeoutMs 요청 1건 전체(연결~응답 완료) 제한. OkHttp callTimeout과 서버 X-Server-Timeout 헤더에 적용된다
     * @param baseUrl   비어 있으면 Gemini API 기본 주소 (테스트에서 지연 서버를 지정할 때만 사용)
     */
    public static HttpOptions options(int timeoutMs, String baseUrl) {
        HttpOptions.Builder builder = HttpOptions.builder()
                .timeout(timeoutMs)
                // 실패 시 대체 검색으로 바로 넘어가도록 SDK 재시도를 끈다. SDK 1.28.0은 attempts=1이어도 503 등을 받으면
                // 0~2초 대기 후 timeout으로 끝나므로, 재시도 대상 상태 코드도 비워 오류 응답을 즉시 반환하게 한다
                .retryOptions(HttpRetryOptions.builder().attempts(1).httpStatusCodes(List.of()));
        if (StringUtils.hasText(baseUrl)) {
            builder.baseUrl(baseUrl);
        }
        return builder.build();
    }

    /** OkHttp timeout은 InterruptedIOException(SocketTimeoutException 포함)으로 원인 체인에 남는다. */
    public static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof InterruptedIOException) {
                return true;
            }
        }
        return false;
    }
}
