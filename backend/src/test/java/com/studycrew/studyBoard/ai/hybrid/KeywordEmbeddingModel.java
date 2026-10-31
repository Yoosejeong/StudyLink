package com.studycrew.studyBoard.ai.hybrid;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

/**
 * 테스트용 가짜 임베딩: 텍스트(소문자)에 포함된 키워드 위치를 1로 채운다. 마지막 차원은 0 벡터 방지용.
 * 차원 수 = keywords.size() + 1
 */
public class KeywordEmbeddingModel implements EmbeddingModel {

    private final List<String> keywords;

    public KeywordEmbeddingModel(List<String> keywords) {
        this.keywords = keywords.stream().map(k -> k.toLowerCase(Locale.ROOT)).toList();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> embeddings = new ArrayList<>();
        List<String> texts = request.getInstructions();
        for (int i = 0; i < texts.size(); i++) {
            embeddings.add(new Embedding(vector(texts.get(i)), i));
        }
        return new EmbeddingResponse(embeddings);
    }

    @Override
    public float[] embed(Document document) {
        return vector(document.getText());
    }

    private float[] vector(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        float[] vector = new float[keywords.size() + 1];
        IntStream.range(0, keywords.size()).filter(i -> normalized.contains(keywords.get(i))).forEach(i -> vector[i] = 1f);
        vector[keywords.size()] = 0.1f;
        return vector;
    }
}
