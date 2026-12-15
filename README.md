# StudyLink

스터디 모집글을 올리고, 지원하고, 팀원을 관리하는 스터디 매칭 플랫폼입니다.

<br>

## 주요 기능

- 스터디 모집글 작성·수정·삭제, 모집 마감
- 모집글 목록 조회: 모집 상태 필터, 제목+본문 검색, 커서 기반 더보기
- 스터디 지원·취소, 작성자의 지원 승인·거절, 정원이 차면 자동 마감
- 내 지원 목록과 지원 상태 확인
- 자연어 AI 스터디 추천
- 프로필 이미지 업로드 (S3 Presigned URL)

<br>

## 화면 구성

<details>
<summary><strong>스터디 모집글 목록</strong></summary>
<br>

<img src="docs/images/study-list.png" alt="일반 검색 탭의 스터디 모집글 목록" width="900" />

</details>

<details>
<summary><strong>AI 스터디 추천 검색</strong></summary>
<br>

<img src="docs/images/ai-recommendation-search.png" alt="AI 스터디 추천 검색창과 입력 예시" width="900" />

</details>

<details>
<summary><strong>AI 스터디 추천 결과</strong></summary>
<br>

<img src="docs/images/ai-recommendation-results.png" alt="조건에 맞는 스터디와 추천 이유가 표시된 결과" width="900" />

</details>

<br>

## 아키텍처

<img src="docs/images/architecture.png" alt="StudyLink 아키텍처" width="640" />


### 기술 스택

| 구분 | 기술 |
| :--- | :--- |
| **Backend** | Java 21, Spring Boot 3.4, Spring Security, JWT, JPA, QueryDSL |
| **AI · 검색** | Spring AI, Gemini (Chat, Embedding), Qdrant, MySQL FULLTEXT (ngram) |
| **Database** | MySQL, Redis |
| **Infra** | AWS (EC2, RDS, S3, ECR, VPC), Docker, Docker Compose, Nginx, Certbot |
| **CI/CD** | GitHub Actions, Vercel |
| **Monitoring** | Prometheus, Grafana, AWS CloudWatch |
| **Test** | JUnit 5, Testcontainers |
| **Frontend** | SvelteKit |

### ERD

```mermaid
erDiagram
    users ||--o{ study_posts : "작성"
    users ||--o{ study_applications : "지원"
    study_posts ||--o{ study_applications : "지원받음"
    study_posts ||--o{ study_post_tags : ""
    tags ||--o{ study_post_tags : ""

    users {
        bigint id PK
        varchar email UK
        varchar nickname UK
        varchar username
        varchar role
        varchar profile_key
    }
    study_posts {
        bigint id PK
        bigint user_id FK
        varchar title
        text content
        varchar category
        int max_people
        int accepted_people
        varchar study_status
        boolean deleted
    }
    study_applications {
        bigint id PK
        bigint user_id FK
        bigint study_post_id FK
        varchar application_status
        int version "낙관적 락"
    }
    tags {
        bigint id PK
        varchar name
    }
    study_post_tags {
        bigint id PK
        bigint post_id FK
        bigint tag_id FK
    }
```

<br>

## 트러블 슈팅

<details>
<summary><strong>검색 품질 개선: LIKE → FULLTEXT → Vector + 기술 조건 (제목 검색 대비 Recall@5 0.393 → 0.926, nDCG@5 0.417 → 0.970)</strong></summary>
<br>

- **문제:** 제목 LIKE 검색이라 본문에만 있는 키워드를 찾지 못하고, "서버 개발"처럼 표현이 다른 질문은 "백엔드" 모집글을 찾지 못함
- **해결**
  - 제목+본문 FULLTEXT(ngram) 인덱스로 변경. 불용어 목록 때문에 `Java` 검색이 누락되는 문제를 발견해 불용어 없이 재생성
  - Gemini Embedding + Qdrant로 의미 기반 Vector 검색 추가
  - "Rust"처럼 질문에 기술 조건이 있으면 해당 기술이 없는 글은 제외해 **결과 없음**도 판단. 상위 기술은 한 방향으로만 인정 (Spring 글 → Java 조건 충족, 반대는 불충족)
  - 처음에는 FULLTEXT와 Vector를 RRF로 섞은 Hybrid를 최종 방식으로 정했으나, 분리 평가에서 결합의 이득이 확인되지 않아 **순위는 Vector + 기술 조건으로 정하고 FULLTEXT는 Gemini 장애 시 대체 경로로 변경**
- **결과 1: 방식별 비교** (모집글 30건, 라벨링한 질문 15개, 상위 5개 기준)

  | 방식 | Recall@5 | nDCG@5 | 의미 검색 Recall | 결과 없음 판단 | 응답 시간 p50 |
  |---|---|---|---|---|---|
  | FULLTEXT 제목 | 0.393 | 0.417 | 0.375 | ✅ | 0.6ms |
  | FULLTEXT 제목+본문 | 0.750 | 0.759 | 0.375 | ✅ | 1.7ms |
  | Vector | 0.962 | 0.982 | 0.950 | ❌ | 499ms |
  | Hybrid (RRF) | 0.974 | 0.953 | 0.950 | ❌ | 423ms |
  | Hybrid + 기술 조건 | 0.938 | 0.941 | 0.950 | ✅ | 423ms |
  | **Vector + 기술 조건 (최종)** | 0.926 | **0.970** | 0.950 | ✅ | 499ms |

  - 기술 조건이 결과 없음을 지키는 대신 Recall이 조금 낮아짐 (React 질문에서 React Native 글을 제외)
  - Vector 계열의 응답 시간은 대부분 Gemini Embedding 호출 시간. Vector + 기술 조건은 Vector와 같은 경로라 Vector 측정값으로 표기
- **결과 2: FULLTEXT 결합 효과 검증** (평가 전용 DB, 모집글 88건, 질문 47개, 같은 후보로 채점)

  | 방식 | Recall@5 | nDCG@5 | 결과 없음 판단 (6개) |
  |---|---|---|---|
  | Vector | 0.848 | 0.947 | 0/6 |
  | Hybrid (RRF) | 0.848 | 0.924 | 0/6 |
  | Hybrid + 기술 조건 | 0.843 | 0.930 | 6/6 |
  | **Vector + 기술 조건 (최종)** | **0.853** | **0.955** | 6/6 |

  - 결과 없음 판단은 기술 조건이 만들고, 기술 조건을 붙인 상태에서는 FULLTEXT를 섞어도 Recall·nDCG 모두 오르지 않음. 필터 없이도 Recall은 같고 nDCG는 0.024 낮아짐 (15문항 평가와 같은 경향)
  - 관련도는 글자가 아니라 하고 싶은 일이 비슷한지로 라벨링. 질문한 것 자체를 배우는 글만 정답이나 부분 정답으로 인정 (예: SQL 튜닝 질문에 SQLD, 쿠버네티스 질문에 도커 입문은 정답 아님)
  - 키워드만 겹치는 글이 올라오는 노이즈를 확인: "DB 성능" 질문에 "웹 성능 최적화", "백엔드 스터디" 질문에 스터디가 아닌 "백엔드 커피챗 모임"이 1위
  - 모집글 88건 중 58건은 평가를 위해 실제 모집글 형식으로 작성한 데이터. 규모가 작아 실제 사용자 질문이 쌓이면 다시 검증 필요
- **자세히:** [15문항 평가](backend/evaluation-results/final-2026-10-31/README.md), [47문항 분리 평가](backend/evaluation-results/expanded-2026-12-14/README.md), PR #65, #68

</details>

<details>
<summary><strong>외부 AI 의존성 안정화: 타임아웃·대체 검색·호출 제한</strong></summary>
<br>

- **문제:** Gemini가 느리거나 실패하면 요청 스레드가 오래 묶이고, 무료 쿼터를 넘기면 서비스 전체가 막힘
- **해결**
  - Gemini 호출마다 타임아웃(Chat 6초, Embedding 3초)을 두고 재시도는 끔. Chat이 실패하면 Gemini 추천 없이 검색 결과로 대체 응답하고, Embedding까지 실패하면 FULLTEXT로 대체
  - Redis Lua 스크립트로 사용자별(분당 3회, 하루 20회)·서비스 전체 호출 한도를 원자적으로 판정. 초과 시 429와 `Retry-After`
  - Rate Limiter는 전용 Redis 연결에 짧은 타임아웃을 둬, 인증용 Redis 동작에 영향을 주지 않음
  - Gemini가 추천한 ID는 실제 검색 후보 안에 있는지 검증하고, 제목 등은 DB 값으로 응답
- **결과:** 실제 Gemini 호출 기준 응답 2.1~2.7초. 지연·503을 재현하는 가짜 Gemini 서버로 대체 경로를 통합 테스트
- **자세히:** [실제 Gemini 회귀 결과](backend/evaluation-results/ai-search/gemini-e2e-2026-10-31.md)

</details>

<details>
<summary><strong>모집글과 벡터 데이터 동기화: Transactional Outbox</strong></summary>
<br>

- **문제:** 모집글 저장 트랜잭션 안에서 Qdrant를 바로 갱신하면, Qdrant 장애가 글 작성 실패로 이어지거나 DB와 벡터가 어긋남
- **해결:** 모집글 변경과 같은 트랜잭션에서 Outbox 테이블에 동기화 요청을 기록하고, 스케줄러가 비동기로 Qdrant에 반영. 실패하면 10초부터 2배씩 늘려 최대 5회 재시도
- **결과:** 외부 저장소 장애와 상관없이 글 작성이 성공하고, 서버가 재시작돼도 남은 요청을 이어서 처리 (재시작 복구 테스트로 확인)

</details>

<details>
<summary><strong>지원 취소와 승인·거절의 동시성 제어: 낙관적 락</strong></summary>
<br>

- **문제:** 지원자가 취소하는 순간 작성자가 승인하면, 취소된 지원이 승인되어 인원이 잘못 계산될 수 있음
- **해결:** `StudyApplication`에 `@Version` 낙관적 락을 적용하고, 충돌 시 409로 응답
- **결과:** 동시 요청 테스트로 둘 중 하나만 반영되는 것을 확인
- **자세히:** PR #55, #59

</details>

<details>
<summary><strong>목록 조회 성능 개선: 커서 기반 페이지네이션</strong></summary>
<br>

- **문제:** Offset 페이지네이션은 뒤 페이지로 갈수록 느려지고, 매번 전체 개수를 세는 count 쿼리가 실행됨
- **해결:** `Page` → `Slice`로 count 쿼리를 없애고, `(createdAt, id)` 커서 기반 페이지네이션으로 변경. 목록 조회의 N+1은 `@EntityGraph`로 해결
- **자세히:** PR #16, #62

</details>

<br>

<br>

## 로컬 실행

```bash
# 1. Redis (+ Vector 검색을 쓸 경우 Qdrant)
docker compose up -d redis
docker compose --profile vector up -d qdrant

# 2. MySQL에 FULLTEXT 인덱스와 Outbox 테이블 생성
mysql -u<user> -p studycrewdb < backend/db/manual/03_rebuild_ft_study_posts_without_stopword.sql
mysql -u<user> -p studycrewdb < backend/db/manual/04_create_vector_sync_outbox.sql

# 3. backend/src/main/resources/application-local.yml 작성 후 실행
cd backend && ./gradlew bootRun
```

`application-local.yml`에 필요한 값: MySQL 접속 정보, Redis, JWT secret, AWS S3, Gemini API 키(`spring.ai.google.genai.api-key`, `app.vector.gemini-api-key`), `app.vector.*`
