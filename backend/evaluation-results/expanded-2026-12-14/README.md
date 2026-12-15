# 검색 평가 v2: 평가셋 확장 + Vector·기술 조건 분리 비교 (2026-12-14)

## 목적
v1(질문 15개, 모집글 30건)에서 최종 방식(Hybrid + 기술 조건)이 Vector보다 nDCG@5가 낮았다.
최종 방식의 이점이 **FULLTEXT 결합** 덕분인지 **기술 조건 필터** 덕분인지 나누기 위해 `Vector + 기술 조건`을 추가하고, 평가셋을 키워 다시 비교했다.

## 환경
- 평가 전용 스키마 `studycrewdb_eval`, Qdrant 컬렉션 `study_posts_eval` (개발 DB·컬렉션과 분리)
- 모집글 88건 = 기존 30건 + 평가용 합성 글 58건 (`db/eval/01_seed_eval_posts.sql`, 실제 사용자 글 아님)
  - 비슷하지만 정답이 아닌 글(Node.js 백엔드, SQL 데이터 분석, SQLD, 언리얼, ELK, Jenkins 등), 기술을 지나가듯 언급만 하는 글, 마감 5건, 삭제 3건, 스터디가 아닌 글 1건 포함
- 질문 47개 (`src/test/resources/evaluation/search-queries-v2.json`): EXACT 12, CONTENT 12, SEMANTIC 12, BROAD 5, NO_RESULT 6
- 라벨: 2 = 질문이 찾는 스터디, 1 = 일부를 다루는 스터디, 0 = 기술을 지나가듯 언급만 하거나 마감·삭제·스터디가 아닌 글. 평가 실행 전에 확정함
- 네 방식 모두 같은 후보(`hybrid-candidates.csv`, FULLTEXT 10 + Vector 10)로 계산. Gemini Embedding은 글 색인 85회 + 질문 47회 호출
- 상위 5개 기준. Recall = 맞춘 정답 수 / 전체 정답 수라서, 정답이 5개를 넘는 BROAD 질문은 Recall 1.0이 나올 수 없음

## 결과 (Recall@5 / nDCG@5)
| 유형 | Vector | Vector + 기술 조건 | Hybrid | Hybrid + 기술 조건 (현재 최종) |
|---|---|---|---|---|
| 전체 | 0.834 / **0.926** | 0.785 / 0.900 | **0.843** / 0.905 | 0.790 / 0.888 |
| EXACT | 0.875 / 0.933 | 0.708 / 0.840 | 0.875 / 0.891 | 0.708 / 0.838 |
| CONTENT | 0.983 / 0.979 | 0.983 / 0.982 | 1.000 / 0.984 | 0.983 / 0.979 |
| SEMANTIC | 0.821 / 0.920 | 0.821 / 0.920 | 0.837 / 0.893 | 0.837 / 0.893 |
| BROAD | 0.407 / 0.801 | 0.407 / 0.801 | 0.407 / 0.777 | 0.407 / 0.777 |
| 결과 없음 (6개) | 0/6 | **6/6** | 0/6 | **6/6** |

## 해석
1. **결과 없음 판단은 기술 조건 필터가 만든다.** Vector에 필터만 붙여도 6/6이다. FULLTEXT 결합과는 무관하다.
2. **Hybrid + 기술 조건과 Vector + 기술 조건은 사실상 같다.** Recall은 +0.005, nDCG는 -0.012다. v1(15문항)과 같은 경향이다.
   - 두 방식의 nDCG가 다른 질문 9개 중 Vector가 나은 것이 6개(Q01, Q05, Q07, Q11, Q24, Q33), Hybrid가 나은 것이 3개(Q25, Q37, Q40)다.
   - FULLTEXT가 해가 된 경우는 키워드가 글자만 겹치는 글을 올린 경우다. "DB 성능" 질문에 9 "웹 성능 최적화"가 1위로 올랐고(nDCG 1.00 → 0.69), "백엔드 스터디" 질문에 87 "백엔드 커피챗 모임(스터디 아님)"이 1위로 올랐다.
   - FULLTEXT가 도움이 된 경우는 Q37 "배포 자동화"다. 73 GitHub Actions 글을 찾아 Recall이 0.8에서 1.0이 됐다.
3. **기술 조건 필터가 EXACT Recall을 깎는다(0.875 → 0.708).** 필터는 질문의 기술명이 글에 그대로 있어야 통과시키고, 사전에 정의된 관련 기술은 보지 않는다.
   - SQL 튜닝: 40 "MySQL 실행계획"이 빠짐 ("MySQL" 안의 sql은 표기 경계 규칙 때문에 SQL로 인정되지 않음)
   - 쿠버네티스: 3 도커 입문이 빠짐 / SwiftUI: 50 Swift 기초가 빠짐 / Pandas: 15 시각화가 빠짐
   - 자바 백엔드: "자바"라는 단어가 없는 Spring 글(1, 33, 88)이 모두 빠짐 (Recall 0.50 → 0.33)

## 결론
- 지표만 보면 FULLTEXT 결합의 이득은 이 평가셋에서 입증되지 않는다. 최종 방식의 핵심 기여는 기술 조건 필터(결과 없음 판단)다.
- 필터는 결과 없음을 지키는 대신 EXACT Recall을 잃는다. 관련 기술(SQL → MySQL, Java → Spring 등)을 허용하면 일부를 되찾을 수 있다. 다만 관련 기술까지 허용했을 때 결과 없음 판단이 유지되는지 같은 후보로 다시 확인해야 한다.

## 필터 개선: 상위 기술 인정 (`after-broader/`)
- 사전에 `broader`(상위 기술) 관계를 추가했다. Spring·Spring Boot·JPA → Java, MySQL·PostgreSQL → SQL, EC2·RDS → AWS, Django·Pandas·NumPy·PyTorch → Python, Node.js → JavaScript, Next.js → React
- 한 방향으로만 인정한다. MySQL 글은 SQL 조건을 통과하지만, SQL 글은 MySQL 조건을 통과하지 않는다.
- 기존 `related`(관련 기술, 예: Docker ↔ 쿠버네티스, Java ↔ Kotlin)는 여전히 인정하지 않는다.
- React Native → React, SwiftUI → Swift는 넣지 않았다. 기존 테스트가 이 둘을 별개 기술로 다루는 의도적인 설계이기 때문이다.

| 방식 | 개선 전 | 개선 후 | EXACT 개선 전 → 후 | 결과 없음 |
|---|---|---|---|---|
| Vector + 기술 조건 | 0.785 / 0.900 | **0.809 / 0.923** | 0.708 / 0.840 → 0.792 / 0.917 | 6/6 유지 |
| Hybrid + 기술 조건 | 0.790 / 0.888 | 0.806 / 0.902 | 0.708 / 0.838 → 0.764 / 0.884 | 6/6 유지 |

- 바뀐 질문은 2개이고 둘 다 좋아졌다. 나빠진 질문은 없다.
  - Q04 SQL 튜닝: 40 MySQL 글 포함. Recall 0.50 → 1.00
  - Q24 자바 백엔드: Spring 글 포함. Vector + 기술 조건은 Recall 0.33 → 0.83. Hybrid + 기술 조건은 0.33 → 0.50에 그쳤다. FULLTEXT "자바"가 백엔드가 아닌 자바 글(79 디자인 패턴, 76 자료구조)을 위로 올렸기 때문이다.
- v1(15문항)은 변화가 없다. v1에서 빠지던 글은 React Native(Q07)였고, 이번에 의도적으로 바꾸지 않았다.

## 라벨 기준 수정 (`relabel-2026-12-15/`, 2026-12-15)
- 넓은 질문(BROAD)의 라벨 기준을 통일했다. 그 분야의 스터디는 2, 그 분야에 걸쳐 있기만 한 글은 1이다.
  - 이전에는 v1 라벨에 맞추느라 "제목에 '프론트엔드'가 있는 글만 2"처럼 겉모습으로 나뉘어 있었다.
- 1에서 2로 올린 글:
  - 프론트엔드: 9건
  - 모바일 앱 개발: 3건 (안드로이드 코루틴, 모바일 테스트, Swift 기초)
  - 데이터 사이언스: 2건 (머신러닝 기초 수학, 추천 시스템)
  - 데브옵스: 9건
  - 백엔드: 1건 (MySQL 실행계획)
- 현재 코드(상위 기술 인정 포함)로 같은 후보를 다시 채점했다.

| 방식 | Recall@5 | nDCG@5 | 결과 없음 |
|---|---|---|---|
| Vector | 0.834 | 0.942 | 0/6 |
| Vector + 기술 조건 | 0.809 | **0.938** | 6/6 |
| Hybrid | 0.843 | 0.918 | 0/6 |
| Hybrid + 기술 조건 | 0.806 | 0.915 | 6/6 |

- Recall은 1과 2를 똑같이 정답으로 세기 때문에 바뀌지 않았다. nDCG만 바뀌었다.
- Vector + 기술 조건과 Hybrid + 기술 조건의 nDCG 차이는 0.021에서 0.023으로 거의 같아서, 결론은 바뀌지 않는다.

## 의미 기준 1차 검토 (`relabel-meaning-2026-12-15/`)
- 관련도는 글자가 아니라 **하고 싶은 일이 비슷한지**로 판단한다.
  - 2 = 하고 싶은 일이 같은 스터디
  - 1 = 가깝거나 일부 겹치는 스터디
  - 0 = 하고 싶은 일이 다른 스터디 (같은 기술을 써도 0)
  - 예: SQL 튜닝 질문에 SQLD·SQL 데이터 분석은 0, 쿠버네티스 질문에 도커 입문은 1
- 바꾼 라벨 23건:
  - Spring Boot·React·서버 개발 질문에서 그 기술로 직접 만드는 스터디를 2로
  - 도커 ↔ 쿠버네티스, React ↔ React Native처럼 가까운 기술을 양쪽 모두 1로 맞춤
  - 머신러닝 기초, 인공지능, 아이폰 앱, 데브옵스 질문에서 빠져 있던 가까운 스터디를 추가
- 검토 기록: `label-review.md`

| 방식 | Recall@5 | nDCG@5 | 결과 없음 |
|---|---|---|---|
| Vector | 0.809 | 0.940 | 0/6 |
| Vector + 기술 조건 | 0.763 | **0.932** | 6/6 |
| Hybrid | 0.818 | 0.920 | 0/6 |
| Hybrid + 기술 조건 | 0.759 | 0.911 | 6/6 |

- Vector + 기술 조건이 Hybrid + 기술 조건보다 Recall과 nDCG 모두 같거나 높다. nDCG가 갈린 질문 7개 중 5개에서 Vector + 기술 조건이 앞섰다.
- 기술 조건은 EXACT Recall을 0.858에서 0.700으로 낮춘다. 의미가 가까워 1점을 준 다른 기술 글(쿠버네티스 질문의 도커 글 등)을 기술명이 다르다는 이유로 빼기 때문이다. 결과 없음 판단(6/6)과 맞바꾼 비용이다.

## 모집글 본문을 반영한 라벨 재검토 (`relabel-final-2026-12-15/`, 최종)

[검토 기록](label-review.md)에 따라 1차 검토 대비 23건을 변경했다. 기술을 지정한 질문에서 **1점(일부 겹침)은 질문한 것 자체를 그 스터디에서 배울 때만 준다.** 선행 지식이 되는 것만으로는 1점을 주지 않는다.

- Q31 코루틴 질문의 35번(코틀린 서버, 후반부에 코루틴 파트): 코루틴 자체를 배우므로 1점
- Q07 React 질문의 React Native 글: React 코드(컴포넌트, 상태, Hook)를 실제로 작성하므로 1점
- Q33 DB 성능 질문의 JPA 강의: N+1을 다루지만 DB 성능 개선 자체를 가르치지 않아 0점
- Q16·Q32 쿠버네티스·오케스트레이션 질문의 도커 입문, Q20 SwiftUI 질문의 Swift 기초, Q23 React Native 질문의 React 웹 스터디: 선행 지식일 뿐 질문한 것을 가르치지 않아 0점
- Q24 자바 백엔드 질문의 코틀린 서버, Q03 도커 질문의 쿠버네티스 글: 질문한 것을 가르치지 않아 0점
- 분야를 묻는 질문(백엔드, 클라우드 인프라 등)은 분야 기준을 그대로 쓴다

같은 후보로 새 라벨을 다시 채점했다(`relabel-final-2026-12-15/`). 검색 결과는 그대로여서 결과 없음 6문항의 판정도 같다. `relabel-meaning-2026-12-15/`는 변경 전 기록이다.

| 방식 | Recall@5 | nDCG@5 | 결과 없음 |
|---|---|---|---|
| Vector | 0.8479 | 0.9473 | 0/6 |
| Vector + 기술 조건 | 0.8528 | 0.9546 | 6/6 |
| Hybrid | 0.8479 | 0.9235 | 0/6 |
| Hybrid + 기술 조건 | 0.8430 | 0.9300 | 6/6 |

- Vector + 기술 조건이 Hybrid + 기술 조건보다 Recall과 nDCG 모두 높다. nDCG가 갈린 질문 7개 중 6개에서 Vector + 기술 조건이 앞섰고, Hybrid가 앞선 것은 Q25(VPC) 하나다.
- 필터 없이 비교해도 FULLTEXT를 섞으면 Recall은 같고 nDCG는 0.024 낮다.
- 기술 조건은 EXACT Recall을 오히려 0.925에서 0.942로 올린다. 조건에 맞지 않는 글을 빼면 후보 10개 중 아래에 있던 정답이 상위 5개로 올라오기 때문이다. 이전 기준에서 보였던 Recall 손실(0.908 → 0.822)은 선행 지식 글에 준 1점을 필터가 빼면서 생긴 것이었다.
- 민감도 확인: 판단이 남은 Q07의 React Native 글 2건을 0점으로 바꿔도 Vector + 기술 조건 0.858/0.955, Hybrid + 기술 조건 0.848/0.929로 결론이 같다.

## 재현
```bash
# 1) 평가 전용 DB·컬렉션 생성 (Embedding 85회)
SEARCH_EVAL_SETUP=true GEMINI_API_KEY=... ./gradlew test --tests '*EvalDatasetSetupTest'
# 2) 후보 수집 (Embedding 47회) 3) 네 방식 비교 (Gemini 호출 없음)
export SEARCH_EVAL=true SEARCH_EVAL_DB=studycrewdb_eval SEARCH_EVAL_COLLECTION=study_posts_eval \
  SEARCH_EVAL_DATASET=evaluation/search-queries-v2.json SEARCH_EVAL_OUTPUT_DIR=evaluation-results/expanded-2026-12-14 \
  REPLAY_CANDIDATES_DIR=evaluation-results/expanded-2026-12-14 REPLAY_OUTPUT_DIR=evaluation-results/expanded-2026-12-14
GEMINI_API_KEY=... ./gradlew test --tests '*HybridCandidateCollectionTest'
./gradlew test --tests '*VectorTechConditionReplayEvaluationTest'
```
