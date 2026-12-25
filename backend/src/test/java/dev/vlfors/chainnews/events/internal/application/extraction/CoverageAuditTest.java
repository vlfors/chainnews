package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CoverageAuditTest {

    private static final List<ArticleSegment> SEGMENTS =
            List.of(new ArticleSegment("P001", 0, 5, "First"), new ArticleSegment("P002", 6, 12, "Second"));

    @Test
    void acceptsOneDispositionPerSegment() {
        var audit = CoverageAudit.validate(
                List.of(
                        new CoverageLedgerEntryDraft("P001", List.of("M1"), List.of()),
                        new CoverageLedgerEntryDraft("P002", List.of(), List.of("NO_EVENT"))),
                SEGMENTS);

        assertThat(audit.status()).isEqualTo(CoverageAudit.Status.COMPLETE);
        assertThat(audit.violations()).isEmpty();
    }

    @Test
    void reportsMalformedAndMissingEntriesWithoutThrowing() {
        var audit = CoverageAudit.validate(
                List.of(
                        new CoverageLedgerEntryDraft("P001", List.of(), List.of("UNKNOWN")),
                        new CoverageLedgerEntryDraft(null, null, null)),
                SEGMENTS);

        assertThat(audit.status()).isEqualTo(CoverageAudit.Status.INVALID);
        assertThat(audit.violations()).anyMatch(value -> value.contains("unsupported disposition"));
        assertThat(audit.violations()).contains("missing segment P002");
    }
}
