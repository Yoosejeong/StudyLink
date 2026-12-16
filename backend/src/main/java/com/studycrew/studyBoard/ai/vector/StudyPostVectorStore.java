package com.studycrew.studyBoard.ai.vector;

import com.google.common.util.concurrent.ListenableFuture;
import com.studycrew.studyBoard.entity.StudyPost;
import com.studycrew.studyBoard.enums.StudyStatus;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.VectorParams;
import io.qdrant.client.grpc.JsonWithInt.Value;
import io.qdrant.client.grpc.Points.DeletePoints;
import io.qdrant.client.grpc.Points.Filter;
import io.qdrant.client.grpc.Points.PointStruct;
import io.qdrant.client.grpc.Points.PointsIdsList;
import io.qdrant.client.grpc.Points.PointsSelector;
import io.qdrant.client.grpc.Points.QueryPoints;
import io.qdrant.client.grpc.Points.RetrievedPoint;
import io.qdrant.client.grpc.Points.SetPayloadPoints;
import io.qdrant.client.grpc.Points.UpsertPoints;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.stream.IntStream;

import static io.qdrant.client.ConditionFactory.matchKeyword;
import static io.qdrant.client.PointIdFactory.id;
import static io.qdrant.client.QueryFactory.nearest;
import static io.qdrant.client.ValueFactory.value;
import static io.qdrant.client.VectorsFactory.vectors;
import static io.qdrant.client.WithPayloadSelectorFactory.enable;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.vector", name = "enabled", havingValue = "true")
public class StudyPostVectorStore {

    public static final String STUDY_STATUS = "studyStatus";
    // 임베딩 텍스트(제목·카테고리·본문) 해시: 같으면 다시 임베딩하지 않는다
    public static final String TEXT_HASH = "textHash";
    private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(10);

    private final QdrantClient qdrantClient;
    private final VectorSearchProps props;

    public void ensureCollection() {
        String collection = props.collection();
        if (await(qdrantClient.collectionExistsAsync(collection), "컬렉션 확인")) {
            long size = await(qdrantClient.getCollectionInfoAsync(collection), "컬렉션 조회")
                    .getConfig().getParams().getVectorsConfig().getParams().getSize();
            if (size != props.dimensions()) {
                throw new VectorSearchException("Qdrant 컬렉션 차원이 설정과 다릅니다: collection=%s, expected=%d, actual=%d"
                        .formatted(collection, props.dimensions(), size));
            }
            return;
        }
        VectorParams params = VectorParams.newBuilder()
                .setSize(props.dimensions())
                .setDistance(Distance.Cosine)
                .build();
        await(qdrantClient.createCollectionAsync(collection, params), "컬렉션 생성");
        log.info("Qdrant 컬렉션 생성: collection={}, dimensions={}", collection, props.dimensions());
    }

    public void upsert(List<StudyPost> posts, List<float[]> vectors) {
        List<PointStruct> points = IntStream.range(0, posts.size())
                .mapToObj(i -> toPoint(posts.get(i), vectors.get(i)))
                .toList();
        UpsertPoints request = UpsertPoints.newBuilder()
                .setCollectionName(props.collection())
                .setWait(true)
                .addAllPoints(points)
                .build();
        await(qdrantClient.upsertAsync(request), "벡터 저장");
    }

    public List<VectorSearchResult> search(float[] queryVector, int topK) {
        return search(queryVector, topK, null);
    }

    /**
     * status가 있으면 그 모집 상태의 글만 후보로 가져온다.
     * 마감 글이 상위 후보 자리를 차지해, 걸러진 뒤 모집 중인 글이 남지 않는 문제를 막는다.
     * payload는 Outbox로 비동기 동기화되므로 호출하는 쪽은 MySQL 원본으로 다시 검증해야 한다.
     */
    public List<VectorSearchResult> search(float[] queryVector, int topK, @Nullable StudyStatus status) {
        QueryPoints.Builder request = QueryPoints.newBuilder()
                .setCollectionName(props.collection())
                .setQuery(nearest(queryVector))
                .setLimit(topK)
                .setWithPayload(enable(false));
        if (status != null) {
            request.setFilter(Filter.newBuilder().addMust(matchKeyword(STUDY_STATUS, status.name())));
        }
        return await(qdrantClient.queryAsync(request.build()), "벡터 검색").stream()
                .map(point -> new VectorSearchResult(point.getId().getNum(), point.getScore()))
                .toList();
    }

    public long count() {
        return await(qdrantClient.countAsync(props.collection()), "개수 조회");
    }

    public Optional<Map<String, Value>> findPayload(long studyPostId) {
        List<RetrievedPoint> points = await(
                qdrantClient.retrieveAsync(props.collection(), List.of(id(studyPostId)), true, false, null), "벡터 조회");
        return points.isEmpty() ? Optional.empty() : Optional.of(points.get(0).getPayloadMap());
    }

    // 임베딩 없이 모집 상태 payload만 갱신
    public void updateStatus(long studyPostId, StudyStatus status) {
        SetPayloadPoints request = SetPayloadPoints.newBuilder()
                .setCollectionName(props.collection())
                .setWait(true)
                .putAllPayload(Map.of(STUDY_STATUS, value(status == null ? "" : status.name())))
                .setPointsSelector(PointsSelector.newBuilder()
                        .setPoints(PointsIdsList.newBuilder().addIds(id(studyPostId))))
                .build();
        await(qdrantClient.setPayloadAsync(request, WRITE_TIMEOUT), "상태 갱신");
    }

    public void delete(long studyPostId) {
        DeletePoints request = DeletePoints.newBuilder()
                .setCollectionName(props.collection())
                .setWait(true)
                .setPoints(PointsSelector.newBuilder().setPoints(PointsIdsList.newBuilder().addIds(id(studyPostId))))
                .build();
        await(qdrantClient.deleteAsync(request, WRITE_TIMEOUT), "벡터 삭제");
    }

    // 모집글 ID를 point ID로 사용해 다시 실행해도 같은 point를 덮어쓴다
    private PointStruct toPoint(StudyPost post, float[] vector) {
        return PointStruct.newBuilder()
                .setId(id(post.getId()))
                .setVectors(vectors(vector))
                .putAllPayload(Map.of(
                        "studyPostId", value(post.getId()),
                        STUDY_STATUS, value(post.getStudyStatus() == null ? "" : post.getStudyStatus().name()),
                        "category", value(post.getCategory() == null ? "" : post.getCategory().name()),
                        TEXT_HASH, value(StudyPostEmbeddingText.hash(post))))
                .build();
    }

    private <T> T await(ListenableFuture<T> future, String action) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VectorSearchException("Qdrant %s 중 인터럽트되었습니다.".formatted(action), e);
        } catch (ExecutionException e) {
            log.error("Qdrant {} 실패: collection={}, cause={}", action, props.collection(), e.getCause().toString());
            throw new VectorSearchException("Qdrant %s에 실패했습니다.".formatted(action), e.getCause());
        }
    }
}
