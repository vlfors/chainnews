package dev.vlfors.chainnews.events.internal.application.entity;

import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionReason.*;
import static org.assertj.core.api.Assertions.assertThat;

class EntityResolutionMethodTest {

    @Test
    void methodIsDerivedFromTheDeterministicReasonsAndIsIndependentOfStatus() {
        assertThat(EntityResolutionMethod.of(List.of(EXACT_CANONICAL_NAME)))
                .isEqualTo(EntityResolutionMethod.CATALOG_EXACT);
        assertThat(EntityResolutionMethod.of(List.of(EXACT_CONFIRMED_ALIAS)))
                .isEqualTo(EntityResolutionMethod.CATALOG_EXACT);
        assertThat(EntityResolutionMethod.of(List.of(EXACT_NAME_ROLE_PREFERENCE)))
                .isEqualTo(EntityResolutionMethod.CATALOG_ROLE_PREFERENCE);
        assertThat(EntityResolutionMethod.of(List.of(MULTIPLE_EXACT_MATCHES)))
                .isEqualTo(EntityResolutionMethod.AMBIGUOUS_EXACT);
        assertThat(EntityResolutionMethod.of(List.of(FUZZY_MATCH_REQUIRES_REVIEW)))
                .isEqualTo(EntityResolutionMethod.FUZZY_CANDIDATES);
        assertThat(EntityResolutionMethod.of(List.of(NO_CANDIDATES_PROVISIONAL)))
                .isEqualTo(EntityResolutionMethod.PROVISIONAL_NEW);
    }
}
