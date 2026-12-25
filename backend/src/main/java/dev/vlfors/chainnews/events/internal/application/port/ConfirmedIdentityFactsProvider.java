package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;

import java.util.UUID;

/** Supplies only identities confirmed by an upstream entity resolver. */
@FunctionalInterface
public interface ConfirmedIdentityFactsProvider {

    ConfirmedIdentityFacts findForMention(UUID mentionId);
}
