package dev.vlfors.chainnews.causality.runtimemanifest;

/** Provides the one effective configuration snapshot shared by runtime audits and benchmark reports. */
@FunctionalInterface
public interface EffectiveRuntimeManifestReader {
    EffectiveRuntimeManifest current();
}
