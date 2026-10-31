package com.studycrew.studyBoard.ai.vector.sync;

import com.studycrew.studyBoard.apiPayload.exception.handler.StudyPostHandler;
import com.studycrew.studyBoard.dto.StudyPostDTO.StudyPostRequestDTO.StudyPostCreate;
import com.studycrew.studyBoard.dto.StudyPostDTO.StudyPostRequestDTO.StudyPostRequestUpdate;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.entity.User;
import com.studycrew.studyBoard.enums.Category;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.repository.StudyApplicationRepository;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import com.studycrew.studyBoard.repository.TagRepository;
import com.studycrew.studyBoard.service.studyPost.StudyPostCommandServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 모집글 등록·수정·마감·삭제가 각각 맞는 Qdrant 동기화 요청을 남기는지 확인한다. */
class StudyPostCommandServiceVectorSyncTest {

    private StudyPostRepository studyPostRepository;
    private StudyApplicationRepository studyApplicationRepository;
    private VectorSyncRecorder recorder;
    private StudyPostCommandServiceImpl service;
    private User owner;

    @BeforeEach
    void setUp() {
        studyPostRepository = mock(StudyPostRepository.class);
        studyApplicationRepository = mock(StudyApplicationRepository.class);
        recorder = mock(VectorSyncRecorder.class);
        service = new StudyPostCommandServiceImpl(studyPostRepository, studyApplicationRepository,
                mock(TagRepository.class), recorder);
        owner = User.builder().id(1L).email("owner@test.com").build();
    }

    @Test
    void 등록하면_CONTENT_요청을_남긴다() {
        when(studyPostRepository.save(any())).thenReturn(post(10L, StudyStatus.RECRUITING));

        service.createStudyPost(StudyPostCreate.builder().title("Java").content("본문").category(Category.BACKEND)
                .maxPeople(5).build(), owner);

        verify(recorder).record(10L, VectorSyncType.CONTENT);
    }

    @Test
    void 수정하면_CONTENT_요청을_남긴다() {
        when(studyPostRepository.findByIdAndDeletedFalse(10L)).thenReturn(Optional.of(post(10L, StudyStatus.RECRUITING)));

        service.updateStudyPost(10L, owner, new StudyPostRequestUpdate("새 제목", "새 본문"));

        verify(recorder).record(10L, VectorSyncType.CONTENT);
    }

    @Test
    void 마감하면_STATUS_요청을_남긴다() {
        when(studyPostRepository.findByIdAndDeletedFalse(10L)).thenReturn(Optional.of(post(10L, StudyStatus.RECRUITING)));
        when(studyApplicationRepository.findAllByStudyPostAndApplicationStatus(any(), any())).thenReturn(List.of());

        service.closeStudyPost(10L, owner);

        verify(recorder).record(10L, VectorSyncType.STATUS);
    }

    @Test
    void 정원_초과_자동_마감도_같은_경로로_STATUS_요청을_남긴다() {
        when(studyApplicationRepository.findAllByStudyPostAndApplicationStatus(any(), any())).thenReturn(List.of());

        service.closeAndRejectPending(post(10L, StudyStatus.RECRUITING));

        verify(recorder).record(10L, VectorSyncType.STATUS);
    }

    @Test
    void 삭제하면_DELETE_요청을_남긴다() {
        when(studyPostRepository.findById(10L)).thenReturn(Optional.of(post(10L, StudyStatus.RECRUITING)));

        service.deleteStudyPost(10L, owner);

        verify(recorder).record(10L, VectorSyncType.DELETE);
    }

    @Test
    void 권한이_없거나_이미_마감이면_요청을_남기지_않는다() {
        User other = User.builder().id(2L).email("other@test.com").build();
        when(studyPostRepository.findById(10L)).thenReturn(Optional.of(post(10L, StudyStatus.RECRUITING)));
        when(studyPostRepository.findByIdAndDeletedFalse(11L)).thenReturn(Optional.of(post(11L, StudyStatus.CLOSED)));

        assertThatThrownBy(() -> service.deleteStudyPost(10L, other)).isInstanceOf(StudyPostHandler.class);
        assertThatThrownBy(() -> service.closeStudyPost(11L, owner)).isInstanceOf(StudyPostHandler.class);
        verify(recorder, never()).record(anyLong(), any());
    }

    private StudyPost post(Long id, StudyStatus status) {
        return StudyPost.builder().id(id).user(owner).title("Java").content("본문").studyStatus(status).build();
    }
}
