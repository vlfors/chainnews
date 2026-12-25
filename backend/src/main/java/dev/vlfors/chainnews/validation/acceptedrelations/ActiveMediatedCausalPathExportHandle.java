package dev.vlfors.chainnews.validation.acceptedrelations;

import java.time.Instant;

/** One open PostgreSQL snapshot of the current ACTIVE mediated-path set. */
public record ActiveMediatedCausalPathExportHandle(
        String exportId, String watermark, Instant openedAt, Instant expiresAt) {}
