package dev.vlfors.chainnews.events.internal.application.entity;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Legal-form name variants of a provisional organization (REL-42): «Acme», «Acme Inc.», «Acme Corp» are one
 * company. Only legal forms are stripped; «Holdings» and «Group» stay, because they often name a different
 * legal entity (a parent or a subsidiary).
 */
public final class ProvisionalNameVariants {
    public static final String VERSION = "provisional-name-variants-v1";

    static final List<String> LEGAL_FORMS = List.of(
            "inc",
            "incorporated",
            "corp",
            "corporation",
            "co",
            "company",
            "ltd",
            "limited",
            "llc",
            "plc",
            "lp",
            "llp",
            "sa",
            "ag",
            "nv",
            "gmbh",
            "co ltd",
            "co inc");

    /**
     * Normalized names of the same organization, the name itself first; empty for other types or when nothing
     * but a legal form would remain.
     */
    public List<String> variants(CanonicalEntityType type, String normalizedName) {
        if (type != CanonicalEntityType.ORGANIZATION || normalizedName == null || normalizedName.isBlank()) {
            return List.of();
        }
        var base = base(normalizedName);
        if (base.isEmpty()) {
            return List.of();
        }
        Set<String> result = new LinkedHashSet<>();
        result.add(normalizedName);
        result.add(base);
        LEGAL_FORMS.forEach(form -> result.add(base + " " + form));
        return List.copyOf(result);
    }

    private static String base(String normalizedName) {
        for (var form : LEGAL_FORMS.reversed()) {
            if (normalizedName.endsWith(" " + form)) {
                return normalizedName
                        .substring(0, normalizedName.length() - form.length() - 1)
                        .strip();
            }
        }
        return normalizedName;
    }
}
