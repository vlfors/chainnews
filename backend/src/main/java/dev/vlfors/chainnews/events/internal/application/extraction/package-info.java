/**
 * Converts one immutable article into zero or more validated, source-bound
 * event mentions. Extractor drafts remain untrusted until deterministic
 * validation and conversion have completed.
 *
 * <p>Extraction may interpret only information present in the source article.
 * It must not verify that an event happened, resolve mentions into canonical
 * events, merge mentions, infer causal relationships, or create graph
 * projections.</p>
 */
package dev.vlfors.chainnews.events.internal.application.extraction;
