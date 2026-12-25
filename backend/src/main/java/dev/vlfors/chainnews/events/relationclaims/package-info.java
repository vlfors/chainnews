/**
 * Public, versioned Event-level relation-claim links: an article asserts that one canonical Event
 * caused another. Published as {@code event-relation-claim.changed.v1}; a claim records what an
 * article says, not that the relation holds.
 */
@NamedInterface("relation-claims")
package dev.vlfors.chainnews.events.relationclaims;

import org.springframework.modulith.NamedInterface;
