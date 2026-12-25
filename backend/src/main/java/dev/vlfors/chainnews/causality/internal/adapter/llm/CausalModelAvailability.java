package dev.vlfors.chainnews.causality.internal.adapter.llm;

/** Whether a chat model is configured; without one ready work waits instead of failing. */
public interface CausalModelAvailability {
    boolean available();
}
