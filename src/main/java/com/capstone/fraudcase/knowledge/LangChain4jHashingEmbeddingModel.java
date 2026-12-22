package com.capstone.fraudcase.knowledge;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.request.EmbeddingRequest;
import dev.langchain4j.model.embedding.response.EmbeddingResponse;

import java.util.List;

/**
 * LangChain4j embedding-model adapter around the same deterministic offline
 * hashing embedding used by the baseline. Keeping the vectorisation identical
 * makes framework comparison meaningful and keeps tests free of external services.
 */
public class LangChain4jHashingEmbeddingModel implements EmbeddingModel {

    private final HashingEmbeddingModel delegate = new HashingEmbeddingModel();

    @Override
    public EmbeddingResponse doEmbed(EmbeddingRequest request) {
        List<Embedding> embeddings = request.inputs().stream()
                .map(input -> Embedding.from(delegate.embedText(input.text())))
                .toList();
        return EmbeddingResponse.builder()
                .embeddings(embeddings)
                .modelName(HashingEmbeddingModel.MODEL_NAME)
                .build();
    }

    @Override
    public int dimension() {
        return HashingEmbeddingModel.DIMENSIONS;
    }

    @Override
    public String modelName() {
        return HashingEmbeddingModel.MODEL_NAME;
    }
}
