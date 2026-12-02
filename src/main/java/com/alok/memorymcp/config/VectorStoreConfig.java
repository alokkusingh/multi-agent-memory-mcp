package com.alok.memorymcp.config;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.File;
import java.nio.file.Path;

@Configuration
public class VectorStoreConfig {

    @Bean
    public VectorStore memoryVectorStore(
            EmbeddingModel embeddingModel,
            @Value("${memory.storage-dir}") String storageDir) {

        SimpleVectorStore store = SimpleVectorStore.builder(embeddingModel).build();
        File vectorFile = Path.of(storageDir, "vectors.json").toFile();
        if (vectorFile.exists()) {
            store.load(vectorFile);
        }
        return store;
    }
}
