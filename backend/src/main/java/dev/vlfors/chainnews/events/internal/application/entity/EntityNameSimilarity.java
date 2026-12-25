package dev.vlfors.chainnews.events.internal.application.entity;

import java.util.Objects;

/** Normalized Levenshtein similarity; fuzzy results always require review. */
public final class EntityNameSimilarity {

    public double score(String left, String right) {
        Objects.requireNonNull(left, "left must not be null");
        Objects.requireNonNull(right, "right must not be null");
        if (left.equals(right)) {
            return 1.0;
        }
        var maximumLength = Math.max(left.length(), right.length());
        if (maximumLength == 0) {
            return 1.0;
        }
        return 1.0 - ((double) distance(left, right) / maximumLength);
    }

    private static int distance(String left, String right) {
        var previous = new int[right.length() + 1];
        var current = new int[right.length() + 1];
        for (int column = 0; column <= right.length(); column++) {
            previous[column] = column;
        }
        for (int row = 1; row <= left.length(); row++) {
            current[0] = row;
            for (int column = 1; column <= right.length(); column++) {
                var substitution = left.charAt(row - 1) == right.charAt(column - 1) ? 0 : 1;
                current[column] = Math.min(
                        Math.min(current[column - 1] + 1, previous[column] + 1), previous[column - 1] + substitution);
            }
            var swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }
}
