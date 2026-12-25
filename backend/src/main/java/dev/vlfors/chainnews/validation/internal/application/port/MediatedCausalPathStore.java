package dev.vlfors.chainnews.validation.internal.application.port;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;

import java.util.List;

public interface MediatedCausalPathStore {
    Outcome save(MediatedCausalPath path);

    default Outcome saveWorkflowPath(MediatedCausalPath path, List<CausalPathCompleted.Step> steps) {
        return save(path);
    }

    enum Outcome {
        APPLIED,
        UNCHANGED,
        STALE
    }
}
