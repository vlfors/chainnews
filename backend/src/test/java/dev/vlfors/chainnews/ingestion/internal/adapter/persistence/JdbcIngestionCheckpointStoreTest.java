package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcIngestionCheckpointStoreTest {

    @Test
    void checkpointKeyIsStableAndScopedByTopicLanguageAndCountry() {
        var base = JdbcIngestionCheckpointStore.queryKey(new NewsQuery("artificial intelligence", "en", "US"));

        assertThat(base)
                .hasSize(64)
                .matches("[0-9a-f]{64}")
                .isEqualTo(
                        JdbcIngestionCheckpointStore.queryKey(new NewsQuery(" artificial intelligence ", "EN", "us")));
        assertThat(JdbcIngestionCheckpointStore.queryKey(new NewsQuery("energy markets", "en", "US")))
                .isNotEqualTo(base);
        assertThat(JdbcIngestionCheckpointStore.queryKey(new NewsQuery("artificial intelligence", "ru", "US")))
                .isNotEqualTo(base);
        assertThat(JdbcIngestionCheckpointStore.queryKey(new NewsQuery("artificial intelligence", "en", "GB")))
                .isNotEqualTo(base);
    }
}
