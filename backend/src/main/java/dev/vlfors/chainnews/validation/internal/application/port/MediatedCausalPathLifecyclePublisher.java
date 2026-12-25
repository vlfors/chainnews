package dev.vlfors.chainnews.validation.internal.application.port;

import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;

/** Transactional notification header for the authoritative mediated-path ledger. */
public interface MediatedCausalPathLifecyclePublisher {
    void pathChanged(MediatedCausalPath path);
}
