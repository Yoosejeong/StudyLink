package com.studycrew.studyBoard.repository;

import com.studycrew.studyBoard.entity.StudyPost;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface StudyPostRepository extends StudyPostRepositoryCustom, JpaRepository<StudyPost, Long> {
    Optional<StudyPost> findByIdAndDeletedFalse(Long id);
    List<StudyPost> findAllByDeletedFalseOrderByIdAsc();

    @EntityGraph(attributePaths = {"user", "postTags.tag"})
    Optional<StudyPost> findWithUserAndTagsByIdAndDeletedFalse(Long id);

    @EntityGraph(attributePaths = {"postTags.tag"})
    List<StudyPost> findWithTagsByIdIn(Collection<Long> ids);
}
