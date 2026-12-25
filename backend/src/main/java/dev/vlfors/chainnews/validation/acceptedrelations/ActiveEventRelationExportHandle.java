package dev.vlfors.chainnews.validation.acceptedrelations;

import java.time.Instant;

/**
 * An open, stable export of the active relation set. Every page read with {@code exportId} sees the
 * same logical PostgreSQL snapshot. {@code watermark} is opaque: lifecycle changes committed inside it
 * are in the export, later ones arrive as {@code relation.*.v1}. The export closes explicitly or after
 * {@code expiresAt}, which each read extends.
 */
public record ActiveEventRelationExportHandle(String exportId, String watermark, Instant openedAt, Instant expiresAt) {}
