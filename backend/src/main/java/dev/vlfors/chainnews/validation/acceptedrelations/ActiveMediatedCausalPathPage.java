package dev.vlfors.chainnews.validation.acceptedrelations;

import java.util.List;

/** One deterministic path-export page; the fingerprint covers ordered immutable path headers. */
public record ActiveMediatedCausalPathPage(
        String exportId, String watermark, List<MediatedCausalPath> items, String pageFingerprint, String nextCursor) {
    public ActiveMediatedCausalPathPage {
        items = List.copyOf(items);
    }
}
