package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceDisabledException;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public class JdbcNewsSourceRepository implements NewsSourceRepository {

    private final JdbcClient jdbcClient;

    public JdbcNewsSourceRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    @Transactional
    public UUID registerAndRequireEnabled(NewsSourceDefinition source) {
        var sourceRow = jdbcClient
                .sql("""
                        INSERT INTO news_sources (
                            id,
                            code,
                            display_name,
                            adapter_type,
                            enabled,
                            created_at,
                            updated_at
                        )
                        VALUES (
                            :id,
                            :code,
                            :displayName,
                            :adapterType,
                            TRUE,
                            CURRENT_TIMESTAMP,
                            CURRENT_TIMESTAMP
                        )
                        ON CONFLICT (code) DO UPDATE
                        SET display_name = EXCLUDED.display_name,
                            adapter_type = EXCLUDED.adapter_type,
                            updated_at = CURRENT_TIMESTAMP
                        RETURNING id, enabled
                        """)
                .param("id", UUID.randomUUID())
                .param("code", source.code())
                .param("displayName", source.displayName())
                .param("adapterType", source.adapterType().name())
                .query((resultSet, rowNumber) ->
                        new SourceRow(resultSet.getObject("id", UUID.class), resultSet.getBoolean("enabled")))
                .single();

        if (!sourceRow.enabled()) {
            throw new NewsSourceDisabledException(source.code());
        }
        return sourceRow.id();
    }

    private record SourceRow(UUID id, boolean enabled) {}
}
