package com.studycrew.studyBoard.repository;

import com.studycrew.studyBoard.dto.StudyPostDTO.StudyPostResponseDTO.StudyPostCursorResponse;
import com.studycrew.studyBoard.enums.StudyStatus;

import java.time.LocalDateTime;
import java.util.List;

public interface StudyPostRepositoryCustom {
    StudyPostCursorResponse searchByStatusAndNotDeleted(String rawKeyword, StudyStatus status,
                                                        LocalDateTime lastCreatedAt, Long lastId, int size);

    List<Long> findFulltextIdsByRelevance(String rawKeyword, StudyStatus status, int limit);
}
