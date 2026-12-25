package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class UnclassifiedEventTypeFamilyTest {

    @ParameterizedTest
    @CsvSource({
        "WHEAT_PRICE_FALL, MARKET_MOVEMENT",
        "oil-price-jump, MARKET_MOVEMENT",
        "PRODUCTION_REDUCTION_ANNOUNCEMENT, PRODUCTION_CHANGE",
        "NORTH_BERTH_SHUTDOWN, FACILITY_CLOSURE",
        "CHIP_EXPORT_RULE_RESTRICTION, EXPORT_RULE_CHANGE"
    })
    void recognizesOnlyBoundedRetrievalFamilies(String rawLabel, UnclassifiedEventTypeFamily expected) {
        assertThat(UnclassifiedEventTypeFamily.fromRawLabel(rawLabel)).contains(expected);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "PUBLIC_STATEMENT",
                "TARGET_SHARE_PRICE_CUT",
                "INFLATION_FEARS_REVIVAL",
                "PROTOCOL_GOVERNANCE_VOTE"
            })
    void leavesLabelsOutsideBoundedFamiliesWithoutAFallback(String rawLabel) {
        assertThat(UnclassifiedEventTypeFamily.fromRawLabel(rawLabel)).isEmpty();
    }
}
