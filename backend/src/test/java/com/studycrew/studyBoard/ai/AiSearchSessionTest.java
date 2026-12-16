package com.studycrew.studyBoard.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AiSearchSessionTest {

    @Test
    void 검색_장애만_있으면_검색_불가이고_완료된_검색으로_보지_않는다() {
        AiSearchSession session = new AiSearchSession("코딩테스트 같이 준비할 사람");

        session.recordToolResult(StudySearchTool.SEARCH_UNAVAILABLE);

        assertThat(session.isSearchUnavailable()).isTrue();
        // 완료된 검색이 아니므로 Chat이 실패하면 Gemini 없이 다시 검색한다
        assertThat(session.hasCompletedSearch()).isFalse();
    }

    @Test
    void 장애_뒤에_정상_검색이_한_번이라도_있으면_검색_불가가_아니다() {
        AiSearchSession session = new AiSearchSession("코딩테스트 같이 준비할 사람");

        session.recordToolResult(StudySearchTool.SEARCH_UNAVAILABLE);
        session.recordToolResult("NO_RESULT");

        assertThat(session.isSearchUnavailable()).isFalse();
    }

    @Test
    void 검색을_하지_않았으면_검색_불가가_아니다() {
        assertThat(new AiSearchSession("질문").isSearchUnavailable()).isFalse();
    }
}
