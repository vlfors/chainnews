package dev.vlfors.chainnews.candidates.internal.domain;

import java.util.Objects;

public record CandidateSearchVersion(String value) {
    public CandidateSearchVersion {
        Objects.requireNonNull(value, "value must not be null");
        value = value.strip();
        if (value.isEmpty()) throw new IllegalArgumentException("value must not be blank");
    }

    @Override
    public String toString() {
        return value;
    }
}
