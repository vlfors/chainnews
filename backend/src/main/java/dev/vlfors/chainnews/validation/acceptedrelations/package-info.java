/**
 * Public, immutable read contract of accepted causal relations for graph and query: relation
 * detail and history by id, authoritative active lookup, a cursor export of the full active set,
 * the read-only causal case file and additive mediated-path snapshots. No internal domain or JDBC
 * types are exposed.
 */
@NamedInterface("accepted-relations")
package dev.vlfors.chainnews.validation.acceptedrelations;

import org.springframework.modulith.NamedInterface;
