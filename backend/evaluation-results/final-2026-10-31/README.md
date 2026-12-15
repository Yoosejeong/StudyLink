# 최종 검색 품질 재평가 (2026-10-31)

- 데이터: 로컬 MySQL 모집글 30건(체크섬 478214462, 변경 없음), FULLTEXT `ft_study_posts_title_content`(불용어 없이 재생성), Qdrant `study_posts` 30개 벡터
- 평가셋: `src/test/resources/evaluation/search-queries.json` 15개 질문 (변경 없음), 상위 5개 기준
- Gemini 호출: Embedding 30회(Vector 평가 15 + Hybrid 후보 수집 15), Chat 0회
- Hybrid 계열은 이번에 새로 수집한 `hybrid-candidates.csv`로 RRF 설정만 바꿔 계산 (재계산 시간은 지연시간으로 쓰지 않음)

## 전체 / 유형별 (Recall@5 / nDCG@5)
| 유형 | FULLTEXT | Vector | Hybrid RRF (v1) | Hybrid RRF (동점 개선) | Hybrid 가중 (FT 0.5) | **동점 개선 + 기술 조건** |
|---|---|---|---|---|---|---|
| 전체 | 0.750 / 0.759 | 0.962 / **0.982** | 0.974 / 0.939 | **0.974** / 0.953 | 0.974 / 0.953 | 0.938 / 0.941 |
| EXACT | 0.875 / 0.903 | 1.000 / 0.980 | 1.000 / 0.980 | 1.000 / 0.980 | 1.000 / 0.980 | 1.000 / 0.980 |
| BROAD | 0.500 / 0.609 | 0.667 / 0.946 | 0.833 / 0.981 | 0.833 / 0.981 | 0.833 / 0.981 | 0.833 / 0.981 |
| CONTENT | 1.000 / 0.959 | 1.000 / 1.000 | 1.000 / 0.959 | 1.000 / 1.000 | 1.000 / 1.000 | 0.900 / 0.965 |
| SEMANTIC | 0.375 / 0.403 | 0.950 / 0.971 | 0.950 / 0.860 | 0.950 / 0.860 | 0.950 / 0.860 | 0.950 / 0.860 |
| 결과 없음 (Rust) | 정답 | 오답 | 오답 | 오답 | 오답 | **정답** |

## 지연시간 (실측)
| 방식 | 평균 | p50 | p95 | 비고 |
|---|---|---|---|---|
| FULLTEXT | 1.76ms | 1.71ms | 2.97ms | Service 경로, 질문당 20회 |
| Vector | 488.9ms | 498.5ms | 738.2ms | Gemini Embedding 포함, 질문당 1회 |
| Hybrid 후보 수집 | 449.9ms | 423.1ms | 507.8ms | FULLTEXT + Gemini Embedding + Qdrant. RRF 결합·MySQL 재검증 시간은 별도 측정하지 않음 |

## 이전 평가와 비교
- 15개 질문 모두 방식별 결과 ID가 이전 평가(`../`의 FULLTEXT·Vector·Hybrid 재계산 결과)와 동일하고, 새로 수집한 Hybrid 후보(FULLTEXT 10 + Vector 10)도 이전 후보와 동일하다.
- 불용어 제거로 바뀐 FULLTEXT 인덱스가 평가셋 15개 질문의 후보·결과를 바꾸지 않았다. 평가셋에는 불용어 영향을 받는 Java·JavaScript 같은 질문이 없어 이 개선 효과는 이 평가셋으로 측정되지 않는다.

## 별도 확인
- Rust (Q15): FULLTEXT 후보 없음, Vector 후보 10개(1, 19, 6, 3, 5 ...) → RRF는 무관한 글 5개, 기술 조건(KNOWN: RUST) 적용 시 결과 없음.
- React / React Native (Q07): RRF(동점 개선)는 6(ft2/v1), 8(ft1/v2) 순으로 정답 2개 포함. 기술 조건(KNOWN: REACT) 적용 시 8(React Native, 부분 정답)이 제외되어 Recall 1.0 → 0.5, nDCG 1.0 → 0.826.
- Q11 서버 개발: FULLTEXT 키워드 "서버 개발"이 19(리눅스 서버), 29(게임 개발)를 찾고 둘 다 Vector 후보(5위, 7위)에도 있어 RRF 1·2위가 됨. 정답 28은 3위 → nDCG 0.520 (Vector 단독 0.964). 기술 조건 없음(NONE)이라 동일.
