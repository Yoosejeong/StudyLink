package com.studycrew.studyBoard.evaluation.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

public final class EvaluationDataset {

    // SEARCH_EVAL_DATASET으로 다른 평가셋(예: evaluation/search-queries-v2.json)을 지정할 수 있다
    public static final String DEFAULT_PATH = System.getenv().getOrDefault("SEARCH_EVAL_DATASET", "evaluation/search-queries.json");

    private EvaluationDataset() {}

    public static List<EvalQuery> load(String classpath) {
        try (InputStream in = new ClassPathResource(classpath).getInputStream()) {
            return new ObjectMapper().readValue(in, new TypeReference<>() {});
        } catch (IOException e) {
            throw new UncheckedIOException("평가 데이터셋을 읽을 수 없습니다: " + classpath, e);
        }
    }
}
