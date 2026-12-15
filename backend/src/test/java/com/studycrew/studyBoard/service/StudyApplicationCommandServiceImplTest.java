package com.studycrew.studyBoard.service;

import com.studycrew.studyBoard.apiPayload.exception.handler.StudyApplicationHandler;
import com.studycrew.studyBoard.apiPayload.exception.handler.StudyPostHandler;
import com.studycrew.studyBoard.dto.StudyApplicationDTO.StudyApplicationResponseDTO.MyStudyApplicationResponse;
import com.studycrew.studyBoard.dto.StudyApplicationDTO.StudyApplicationResponseDTO.StudyApplicationListResponse;
import com.studycrew.studyBoard.entity.StudyApplication;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.entity.User;
import com.studycrew.studyBoard.enums.ApplicationStatus;
import com.studycrew.studyBoard.enums.StudyStatus;
import com.studycrew.studyBoard.repository.StudyApplicationRepository;
import com.studycrew.studyBoard.repository.StudyPostRepository;
import com.studycrew.studyBoard.repository.UserRepository;
import com.studycrew.studyBoard.service.studyApplication.StudyApplicationCommandService;
import com.studycrew.studyBoard.service.studyApplication.StudyApplicationQueryService;
import com.studycrew.studyBoard.service.studyPost.StudyPostCommandService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;
import org.checkerframework.checker.units.qual.A;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class StudyApplicationCommandServiceImplTest {

    @Autowired
    private StudyApplicationCommandService studyApplicationCommandService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private StudyPostRepository studyPostRepository;
    @Autowired
    private StudyApplicationRepository studyApplicationRepository;
    @Autowired
    private StudyApplicationQueryService studyApplicationQueryService;
    @Autowired
    private StudyPostCommandService studyPostCommandService;
    @Autowired
    private EntityManagerFactory emf;

    @Test
    void 스터디_지원하기_테스트(){
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);
        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);
        StudyApplication studyApplication = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);
        assertThat(studyApplication.getStudyPost()).isEqualTo(studyPost);
        assertThat(studyApplication.getUser()).isEqualTo(user2);
        assertThat(studyApplication.getApplicationStatus()).isEqualTo(ApplicationStatus.PENDING);
    }

    @Test
    void 스터디_모집종료_상태_지원_예외발생() {
        User user =  getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);
        StudyPost closedStudyPost = getClosedStudyPost(user);
        studyPostRepository.save(closedStudyPost);
        Throwable thrown = catchThrowable(() ->
                studyApplicationCommandService.applyStudyApplication(closedStudyPost.getId(), user2)
        );
        assertThat(thrown).isInstanceOf(StudyPostHandler.class);

        StudyPostHandler exception = (StudyPostHandler) thrown;
        assertThat(exception.getErrorReason().getCode()).isEqualTo("POST4090");
        assertThat(exception.getErrorReason().getMessage()).contains("이미 모집이 종료된 스터디글입니다.");
    }

    @Test
    void 스터디_지원한_회원목록_조회() {
        User user1 = getUser();
        User user2 = getUser2();
        User user3 = getUser3();
        userRepository.save(user1);
        userRepository.save(user2);
        userRepository.save(user3);

        StudyPost studyPost = getStudyPost(user1);
        studyPostRepository.save(studyPost);

        studyApplicationCommandService.applyStudyApplication(studyPost.getId(), user2);
        studyApplicationCommandService.applyStudyApplication(studyPost.getId(), user3);
        List<StudyApplicationListResponse> list = studyApplicationQueryService.findAllApplicants(
                studyPost.getId());
        assertThat(list.size()).isEqualTo(2);
        assertThat(list).extracting("userId")
                .containsExactlyInAnyOrder(user2.getId(), user3.getId());
    }

    @Test
    void 스터디_중복지원_예외발생() {
        User user = getUser();
        User user2 = getUser2();

        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        studyApplicationCommandService.applyStudyApplication(studyPost.getId(), user2);
        Throwable thrown = catchThrowable(() ->
                studyApplicationCommandService.applyStudyApplication(studyPost.getId(), user2)
        );
        StudyPostHandler exception = (StudyPostHandler) thrown;
        assertThat(exception.getErrorReason().getCode()).isEqualTo("APPLICATION4090");
        assertThat(exception.getErrorReason().getMessage()).contains("이미 해당 스터디에 지원했습니다.");

    }

    @Test
    void 회원이_지원한_스터디_목록_조회() {
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        StudyPost studyPost2 = getStudyPost2(user);
        studyPostRepository.save(studyPost);
        studyPostRepository.save(studyPost2);

        studyApplicationCommandService.applyStudyApplication(studyPost.getId(), user2);
        studyApplicationCommandService.applyStudyApplication(studyPost2.getId(), user2);

        List<MyStudyApplicationResponse> list = studyApplicationQueryService.findMyStudyApplications(
                user2.getId());

        assertThat(list.size()).isEqualTo(2);
        assertThat(list).extracting(MyStudyApplicationResponse::getStudyPostId)
                .containsExactlyInAnyOrder(studyPost.getId(), studyPost2.getId());
    }

    @Test
    void 스터디_승인_완료() {
        // given: 글 작성자와 지원자 생성 및 저장
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 지원자가 스터디에 지원하고, 승인 처리
        StudyApplication studyApplication = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);
        StudyApplication approvedStudyApplication = studyApplicationCommandService.approveStudyApplication(
                studyApplication.getId(), user);

        // then: 승인 상태로 바뀌었는지 확인
        assertThat(approvedStudyApplication.getApplicationStatus()).isEqualTo(ApplicationStatus.ACCEPTED);
        // then: 해당 스터디 글과 연결되어 있는지 확인
        assertThat(approvedStudyApplication.getStudyPost().getId()).isEqualTo(studyPost.getId());
        // then: 승인된 인원이 1 증가했는지 확인
        assertThat(approvedStudyApplication.getStudyPost().getAcceptedPeople()).isEqualTo(1);

    }

    @Test
    void 이미_승인된_신청에_승인_요청시에_예외발생() {
        // given: 글 작성자와 지원자 생성 및 저장
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 지원자가 스터디에 지원하고, 승인 처리
        StudyApplication studyApplication = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);
        StudyApplication approvedStudyApplication = studyApplicationCommandService.approveStudyApplication(
                studyApplication.getId(), user);

        // when & then: 2차 승인 → 예외 발생해야 함
        Throwable thrown = catchThrowable(() ->
                studyApplicationCommandService.approveStudyApplication(studyApplication.getId(), user)
        );

        StudyApplicationHandler exception = (StudyApplicationHandler) thrown;

        assertThat(exception.getErrorReason().getCode()).isEqualTo("APPLICATION4091");
        assertThat(exception.getErrorReason().getMessage()).contains("이미 처리된 지원입니다.");
    }

    @Test
    void 스터디_지원_거절_완료() {
        // given: 글 작성자와 지원자 생성 및 저장
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 지원자가 스터디에 지원하고, 거절 처리
        StudyApplication studyApplication = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);
        StudyApplication rejectStudyApplication = studyApplicationCommandService.rejectStudyApplication(
                studyApplication.getId(), user);

        // then: 지원한 스터디 status가 REJECT인지 확인
        assertThat(rejectStudyApplication.getApplicationStatus()).isEqualTo(ApplicationStatus.REJECTED);
    }

    @Test
    void 자신의_스터디글_아닐경우_지원_거절_불가_예외() {
        // given: 글 작성자와 지원자 생성 및 저장
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 지원자가 스터디에 지원
        StudyApplication studyApplication = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);

        // when & then: 글 작성자가 아닌 회원이 거절 할 경우 예외 발생
        Throwable thrown = catchThrowable(() ->  studyApplicationCommandService.rejectStudyApplication(
                studyApplication.getId(), user2) );

        StudyApplicationHandler exception = (StudyApplicationHandler) thrown;

        assertThat(exception.getErrorReason().getCode()).isEqualTo("APPLICATION4030");
        assertThat(exception.getErrorReason().getMessage()).contains("스터디 지원에 권한이 없습니다.");

    }

    @Test
    void 삭제된_스터디글_지원_불가() {
        // given: 회원, 스터디글 생성
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 스터디글 삭제하기
        studyPostCommandService.deleteStudyPost(studyPost.getId(), user);

        // then: 삭제된 스터디글애 지원시 에러 발생
        Throwable thrown = catchThrowable(() ->  studyApplicationCommandService.applyStudyApplication(
                studyPost.getId(), user2));
        StudyPostHandler exception = (StudyPostHandler ) thrown;

        assertThat(exception.getErrorReason().getCode()).isEqualTo("POST4040");
        assertThat(exception.getErrorReason().getMessage()).contains("스터디글이 없습니다.");
    }

    @Test
    void 삭제된_스터디글_승인_불가() {
        // given: 회원, 스터디글 생성
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 스터디글 지원 후 삭제
        StudyApplication studyApplication = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);
        studyPostCommandService.deleteStudyPost(studyPost.getId(), user);

        // then: 삭제된 스터디글애 승인시 에러 발생
        Throwable thrown = catchThrowable(() ->  studyApplicationCommandService.approveStudyApplication(
                studyApplication.getId(), user));
        StudyApplicationHandler exception = (StudyApplicationHandler) thrown;

        assertThat(exception.getErrorReason().getCode()).isEqualTo("POST4040");
        assertThat(exception.getErrorReason().getMessage()).contains("스터디글이 없습니다.");
    }

    @Test
    void 삭제된_스터디글_거절_불가() {
        // given: 회원, 스터디글 생성
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 스터디글 지원 후 삭제
        StudyApplication studyApplication = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);
        studyPostCommandService.deleteStudyPost(studyPost.getId(), user);

        // then: 삭제된 스터디글애 거절시 에러 발생
        Throwable thrown = catchThrowable(() ->  studyApplicationCommandService.rejectStudyApplication(
                studyApplication.getId(), user));
        StudyApplicationHandler exception = (StudyApplicationHandler) thrown;

        assertThat(exception.getErrorReason().getCode()).isEqualTo("POST4040");
        assertThat(exception.getErrorReason().getMessage()).contains("스터디글이 없습니다.");
    }

    @Test
    void 스터디_정원_초과시_자동마감() {
        // given: 회원, 스터디글 생성
        User user = getUser();
        User user2 = getUser2();
        User user3 = getUser3();
        userRepository.save(user);
        userRepository.save(user2);
        userRepository.save(user3);

        StudyPost studyPost = getMaxStudyPost(user);
        studyPostRepository.save(studyPost);

        // when: 스터디 지원하기
        StudyApplication studyApplication1 = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user2);
        StudyApplication studyApplication2 = studyApplicationCommandService.applyStudyApplication(studyPost.getId(),
                user3);

        // when & then : 정원보다 적을 때 승인 할 시 모집 상태 RECURITTING
        studyApplicationCommandService.approveStudyApplication(studyApplication1.getId(), user);
        assertThat(studyPost.getStudyStatus()).isEqualTo(StudyStatus.RECRUITING);

        // when & then: 승인 후 정원 다 찼을 때 모집 상태 CLOSED로 변경
        studyApplicationCommandService.approveStudyApplication(studyApplication2.getId(), user);
        assertThat(studyPost.getStudyStatus()).isEqualTo(StudyStatus.CLOSED);
    }

    @Test
    void 자신의_글에는_지원불가() {
        User user = getUser();
        userRepository.save(user);

        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);

        Throwable thrown = catchThrowable(() ->  studyApplicationCommandService.applyStudyApplication(
                studyPost.getId(), user));
        StudyApplicationHandler exception = (StudyApplicationHandler) thrown;

        assertThat(exception.getErrorReason().getCode()).isEqualTo("APPLICATION4031");
        assertThat(exception.getErrorReason().getMessage()).contains("자신의 글에는 지원할 수 없습니다.");
    }
    
    @Test
    @DisplayName("지원 취소 테스트")
    void application_cancel_test() {
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);
        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);
        StudyApplication st = StudyApplication.builder()
                .user(user2)
                .studyPost(studyPost)
                .applicationStatus(ApplicationStatus.PENDING)
                .build();
        studyApplicationRepository.save(st);

        studyApplicationCommandService.cancelApplication(st.getId(), user2);

        assertThat(st.getApplicationStatus()).isEqualTo(ApplicationStatus.CANCELED);
    }

    @Test
    @DisplayName("지원 취소와 지원 승인이 동시에 발생하면 한 쪽은 충돌(OptimisticLockException)이 발생한다")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void optimistic_lock_concurrency_test() throws InterruptedException {
        User user = getUser();
        User user2 = getUser2();
        userRepository.save(user);
        userRepository.save(user2);
        StudyPost studyPost = getStudyPost(user);
        studyPostRepository.save(studyPost);
        StudyApplication st = StudyApplication.builder()
                .user(user2)
                .studyPost(studyPost)
                .applicationStatus(ApplicationStatus.PENDING)
                .build();
        studyApplicationRepository.save(st);

        // 트랜잭션 없이 커밋한 데이터라 롤백되지 않는다. 같은 실행의 다른 테스트가 같은 이메일로 가입할 수 있도록 직접 지운다
        try {
            // given
            int threadCount = 2; // 동시 실행 스레드 수
            ExecutorService executorService = Executors.newFixedThreadPool(threadCount);

            // 출발 신호용 래치
            CountDownLatch startLatch = new CountDownLatch(1);
            // 종료 대기용 래치
            CountDownLatch doneLatch = new CountDownLatch(threadCount); // 스레드 2개가 모두 끝날 때까지 대기

            AtomicInteger successCount = new AtomicInteger(0); // 성공 카운트
            AtomicInteger conflictCount = new AtomicInteger(0); // 충돌(예외) 카운트

            // when
            // 스레드 1: 작성자가 '승인' 시도
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    studyApplicationCommandService.approveStudyApplication(st.getId(), user);
                    successCount.incrementAndGet(); // 성공
                } catch (ObjectOptimisticLockingFailureException e) {
                    conflictCount.incrementAndGet(); // 충돌
                } catch (Exception e) {
                    e.printStackTrace(); // 기타 예외
                } finally {
                    doneLatch.countDown();
                }
            });

            // 스레드 2: 지원자가 '취소' 시도
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    studyApplicationCommandService.cancelApplication(st.getId(), user2);
                    successCount.incrementAndGet(); // 성공
                } catch (ObjectOptimisticLockingFailureException e) {
                    conflictCount.incrementAndGet(); // 충돌
                } catch (Exception e) {
                    e.printStackTrace(); // 기타 예외
                } finally {
                    doneLatch.countDown();
                }
            });

            startLatch.countDown();

            doneLatch.await();

            executorService.shutdown();

            // then
            // 둘 중 하나는 성공하고, 하나는 반드시 충돌해야 함
            assertThat(successCount.get()).isEqualTo(1);
            assertThat(conflictCount.get()).isEqualTo(1);

            // 최종 DB 상태 확인
            StudyApplication finalApplication = studyApplicationRepository.findById(st.getId()).get();
            // 성공한 작업의 상태(ACCEPTED 또는 CANCELED)로 변경되었는지 확인
            assertThat(finalApplication.getApplicationStatus()).isIn(ApplicationStatus.ACCEPTED, ApplicationStatus.CANCELED);
            // 버전이 1 증가했는지 확인 (초기 버전 0 -> 1)
            assertThat(finalApplication.getVersion()).isEqualTo(1);
        } finally {
            studyApplicationRepository.deleteById(st.getId());
            studyPostRepository.deleteById(studyPost.getId());
            userRepository.deleteAllById(List.of(user.getId(), user2.getId()));
        }
    }

    private static User getUser() {
        return User.builder()
                .email("이메일@email.com")
                .nickname("닉네임")
                .username("이름")
                .password("비밀번호")
                .role("ROLE_USER")
                .build();
    }

    private static User getUser2() {
        return User.builder()
                .email("이메일2@email.com")
                .nickname("닉네임2")
                .username("이름2")
                .password("비밀번호2")
                .role("ROLE_USER")
                .build();
    }

    private static User getUser3() {
        return User.builder()
                .email("이메일3@email.com")
                .nickname("닉네임3")
                .username("이름3")
                .password("비밀번호3")
                .role("ROLE_USER")
                .build();
    }

    private StudyPost getStudyPost(User user) {

        return StudyPost.builder()
                .title("제목")
                .content("내용")
                .studyStatus(StudyStatus.RECRUITING)
                .acceptedPeople(0)
                .maxPeople(23)
                .user(user)
                .build();
    }

    private StudyPost getStudyPost2(User user) {

        return StudyPost.builder()
                .title("제목2")
                .content("내용2")
                .studyStatus(StudyStatus.RECRUITING)
                .acceptedPeople(0)
                .maxPeople(24)
                .user(user)
                .build();
    }

    private StudyPost getMaxStudyPost(User user) {

        return StudyPost.builder()
                .title("제목2")
                .content("내용2")
                .studyStatus(StudyStatus.RECRUITING)
                .acceptedPeople(0)
                .maxPeople(2)
                .user(user)
                .build();
    }

    private StudyPost getClosedStudyPost(User user) {

        return StudyPost.builder()
                .title("제목")
                .content("내용")
                .studyStatus(StudyStatus.CLOSED)
                .acceptedPeople(23)
                .maxPeople(23)
                .user(user)
                .build();
    }

}