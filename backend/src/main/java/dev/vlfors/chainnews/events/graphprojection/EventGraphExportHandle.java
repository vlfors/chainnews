package dev.vlfors.chainnews.events.graphprojection;

import java.time.Instant;

/**
 * An open, stable Event export. Every page read with {@code exportId} sees the same logical PostgreSQL
 * snapshot. {@code watermark} is opaque: changes committed inside it are in the export, later changes
 * arrive as {@code event-graph-snapshot.changed.v1}. The export closes explicitly or after
 * {@code expiresAt}, which each read extends.
 */
public record EventGraphExportHandle(String exportId, String watermark, Instant openedAt, Instant expiresAt) {}
