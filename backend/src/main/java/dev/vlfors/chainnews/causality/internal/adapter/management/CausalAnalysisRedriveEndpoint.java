package dev.vlfors.chainnews.causality.internal.adapter.management;

import dev.vlfors.chainnews.causality.internal.application.analysis.RedriveFailedCausalGroups;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * Operator-only requeue of causal analysis groups that ended FAILED ({@code POST /actuator/causalanalysisredrive},
 * optional {@code groupId}, {@code limit}). Each requeued group is analysed again by the worker, which pays for a
 * new Luna call. Not exposed over the web unless added to {@code management.endpoints.web.exposure.include}.
 */
@Component
@Endpoint(id = "causalanalysisredrive")
class CausalAnalysisRedriveEndpoint {
    private static final int DEFAULT_LIMIT = 100;

    private final RedriveFailedCausalGroups redrive;

    CausalAnalysisRedriveEndpoint(RedriveFailedCausalGroups redrive) {
        this.redrive = redrive;
    }

    @WriteOperation
    Map<String, Object> redrive(@Nullable UUID groupId, @Nullable Integer limit) {
        return Map.of("requeued", redrive.redrive(groupId, limit == null ? DEFAULT_LIMIT : limit));
    }
}
