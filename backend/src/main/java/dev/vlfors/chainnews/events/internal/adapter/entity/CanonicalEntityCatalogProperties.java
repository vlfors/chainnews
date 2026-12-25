package dev.vlfors.chainnews.events.internal.adapter.entity;

import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Curated canonical entities registered at startup, with typed issuer and underlying-asset relations.
 */
@ConfigurationProperties("chainnews.events.canonical-entities")
record CanonicalEntityCatalogProperties(Boolean enabled, List<Entry> entries) {

    CanonicalEntityCatalogProperties {
        enabled = enabled == null || enabled;
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    /**
     * One catalog entry. {@code issuer} (ASSET only) names the ORGANIZATION entry that issues the security;
     * {@code underlying} names the ASSET entry a fund or product tracks (PRODUCT), or the commodity a price
     * benchmark measures (ASSET, e.g. Brent → crude oil; REL-51). Both become typed
     * relations ({@code ISSUER_OF}, {@code UNDERLYING_ASSET_OF}) and generate the usual surface aliases; they never
     * merge the entities (REL-31, RFC Adaptive Entity ENT-07/08).
     */
    record Entry(
            CanonicalEntityType type,
            String name,
            List<String> aliases,
            String issuer,
            String underlying,
            String parent,
            List<String> identifiers) {
        @ConstructorBinding
        Entry {
            Objects.requireNonNull(type, "canonical entity type must not be null");
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("canonical entity name must not be blank");
            }
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            issuer = blankToNull(issuer);
            underlying = blankToNull(underlying);
            parent = blankToNull(parent);
            identifiers = identifiers == null ? List.of() : List.copyOf(identifiers);
            if (parent != null && type != CanonicalEntityType.ORGANIZATION) {
                throw new IllegalArgumentException("only an ORGANIZATION entry has a parent: " + name);
            }
            identifiers.forEach(Entry::parseIdentifier);
            if (issuer != null && type != CanonicalEntityType.ASSET) {
                throw new IllegalArgumentException("only an ASSET entry has an issuer: " + name);
            }
            if (underlying != null && type != CanonicalEntityType.PRODUCT && type != CanonicalEntityType.ASSET) {
                throw new IllegalArgumentException("only a PRODUCT or ASSET entry has an underlying asset: " + name);
            }
        }

        Entry(CanonicalEntityType type, String name, List<String> aliases) {
            this(type, name, aliases, null, null, null, null);
        }

        Entry(CanonicalEntityType type, String name, List<String> aliases, String issuer, String underlying) {
            this(type, name, aliases, issuer, underlying, null, null);
        }

        /** {@code SCHEME:VENUE:VALUE}, e.g. {@code TICKER:NASDAQ:NVDA} (REL-38). */
        static String[] parseIdentifier(String identifier) {
            var parts = identifier == null ? new String[0] : identifier.strip().split(":", 3);
            if (parts.length != 3 || parts[0].isBlank() || parts[2].isBlank()) {
                throw new IllegalArgumentException("identifier must be SCHEME:VENUE:VALUE: " + identifier);
            }
            return new String[] {parts[0].strip(), parts[1].strip(), parts[2].strip()};
        }

        /** Configured aliases plus the generated security or fund surface forms, without duplicates. */
        List<String> allAliases() {
            var result = new LinkedHashSet<String>(aliases);
            if (issuer != null) {
                for (var subject : List.of(issuer, name.strip())) {
                    result.add(subject + " stock");
                    result.add(subject + " shares");
                    result.add("shares of " + subject);
                }
            }
            // Fund surface forms only for funds; an ASSET benchmark (Brent → crude oil, REL-51) gets none.
            if (underlying != null && type == CanonicalEntityType.PRODUCT) {
                for (var form : List.of("ETF", "ETFs", "exchange-traded fund", "exchange-traded funds")) {
                    result.add(underlying + " " + form);
                    result.add("spot " + underlying + " " + form);
                }
            }
            result.removeIf(alias -> alias.strip().equalsIgnoreCase(name.strip()));
            return List.copyOf(result);
        }

        private static String blankToNull(String value) {
            return value == null || value.isBlank() ? null : value.strip();
        }
    }
}
