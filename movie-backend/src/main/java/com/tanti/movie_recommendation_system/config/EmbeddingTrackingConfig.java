package com.tanti.movie_recommendation_system.config;

import com.tanti.movie_recommendation_system.service.EmbeddingUsageTracker;
import com.tanti.movie_recommendation_system.service.TrackingEmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * Wraps the Gemini EmbeddingModel so embedding calls are counted. Disable with app.indexing.track-embeddings=false
 * (the application then works exactly as before, only without call counting and the dimension guard).
 */
@Configuration
@EnableConfigurationProperties(IndexingProperties.class)
public class EmbeddingTrackingConfig {

    @Bean
    @ConditionalOnProperty(prefix = "app.indexing", name = "track-embeddings", havingValue = "true", matchIfMissing = true)
    static BeanPostProcessor embeddingTrackingPostProcessor(ObjectProvider<EmbeddingUsageTracker> tracker,
                                                            org.springframework.core.env.Environment env) {
        int dims = env.getProperty("app.indexing.embedding-dimensions", Integer.class, 3072);
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof EmbeddingModel model && !(bean instanceof TrackingEmbeddingModel)) {
                    return new TrackingEmbeddingModel(model, tracker::getObject, dims);
                }
                return bean;
            }
        };
    }
}
