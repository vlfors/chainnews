package dev.vlfors.chainnews.events.internal.application.entity;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

import static dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType.*;

/** Conservative role/type compatibility used before name matching. */
public final class EntityRoleTypePolicy {

    private static final Set<CanonicalEntityType> ACTORS = Set.of(ORGANIZATION, PERSON, OTHER);
    private static final Set<CanonicalEntityType> BROAD =
            Set.of(ORGANIZATION, PERSON, PRODUCT, SERVICE, FACILITY, ASSET, VEHICLE, OTHER);

    public boolean supports(EventArgumentRole role, CanonicalEntityType entityType) {
        return allowedTypes(role).contains(entityType);
    }

    /**
     * Tie-break for an exact name shared by several catalog entries of different types (an issuer and its
     * security: "Strategy" ORGANIZATION and ASSET). Participant roles that accept many types denote an actor, so
     * the actor entry wins; empty when the role has no preference.
     */
    public Set<CanonicalEntityType> preferredTypesOnExactTie(EventArgumentRole role) {
        return allowedTypes(role) == BROAD ? ACTORS : Set.of();
    }

    public CanonicalEntityType provisionalType(EventArgumentRole role) {
        return switch (role) {
            case LOCATION -> LOCATION;
            case FACILITY -> FACILITY;
            case PRODUCT -> PRODUCT;
            case SERVICE -> SERVICE;
            case ASSET -> ASSET;
            case VEHICLE -> VEHICLE;
            case EXECUTIVE -> PERSON;
            case COMPANY, ISSUER, RATING_AGENCY, ORGANIZATION -> ORGANIZATION;
            case AUTHORITY -> ORGANIZATION;
            default -> OTHER;
        };
    }

    /** Roles where a participant may be an organization or a person (actor roles). */
    public boolean actorRole(EventArgumentRole role) {
        var allowed = allowedTypes(role);
        return allowed.contains(ORGANIZATION) && allowed.contains(PERSON);
    }

    static final Set<String> ORGANIZATION_WORDS = Set.of(
            "energy",
            "bank",
            "group",
            "holdings",
            "capital",
            "digital",
            "technologies",
            "technology",
            "tech",
            "labs",
            "systems",
            "electronics",
            "motors",
            "partners",
            "ventures",
            "exchange",
            "association",
            "agency",
            "ministry",
            "department",
            "commission",
            "council",
            "university",
            "institute",
            "foundation",
            "network",
            "networks",
            "solutions",
            "industries",
            "international",
            "petroleum",
            "oil",
            "gas",
            "resources",
            "mining",
            "pharmaceuticals",
            "therapeutics",
            "airlines",
            "media",
            "securities",
            "financial",
            "finance",
            "insurance",
            "trust",
            "management",
            "investments",
            "semiconductor",
            "semiconductors",
            "utilities",
            "logistics",
            "research",
            "markets",
            "platforms",
            "devices",
            "software");

    /**
     * REL-44: the type of a new entity for a role that does not fix it (actor roles used to give OTHER). A name
     * with a legal form or an organization word is an ORGANIZATION; two or three capitalised words a PERSON; one
     * capitalised word (a brand) an ORGANIZATION; anything else stays OTHER.
     */
    public CanonicalEntityType provisionalType(EventArgumentRole role, String value) {
        var type = provisionalType(role);
        if (type != OTHER || !actorRole(role) || value == null) {
            return type;
        }
        var words = value.strip().replaceAll("[,]", " ").split("\\s+");
        for (var word : words) {
            var lower = word.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}]", "");
            if (ORGANIZATION_WORDS.contains(lower) || ProvisionalNameVariants.LEGAL_FORMS.contains(lower)) {
                return ORGANIZATION;
            }
        }
        var capitalised = Arrays.stream(words).allMatch(word -> word.matches("\\p{Lu}[\\p{L}'’.-]*"));
        if (words.length == 1 && words[0].matches("\\p{Lu}[\\p{L}\\p{N}&.-]+")) {
            return ORGANIZATION;
        }
        if (capitalised
                && words.length >= 2
                && words.length <= 3
                && Arrays.stream(words)
                        .allMatch(word -> word.matches("\\p{Lu}(\\p{Ll}+([-'’]\\p{Lu}\\p{Ll}+)?|\\.)"))) {
            return PERSON;
        }
        return OTHER;
    }

    private Set<CanonicalEntityType> allowedTypes(EventArgumentRole role) {
        return switch (role) {
            case LOCATION -> Set.of(LOCATION);
            case FACILITY -> Set.of(FACILITY);
            case PRODUCT -> Set.of(PRODUCT);
            case SERVICE -> Set.of(SERVICE);
            case ASSET -> Set.of(ASSET);
            case VEHICLE -> Set.of(VEHICLE);
            case EXECUTIVE -> Set.of(PERSON);
            case COMPANY, ISSUER, RATING_AGENCY, ORGANIZATION -> Set.of(ORGANIZATION);
            // A public decision can be attributed verbatim either to the
            // institution or to the official who exercised its authority.
            case AUTHORITY -> Set.of(ORGANIZATION, PERSON);
            case RESEARCHER -> ACTORS;
            case WORKFORCE -> Set.of(ORGANIZATION, OTHER);
            case BUYER,
                    SELLER,
                    TARGET,
                    INVESTOR,
                    RECIPIENT,
                    AWARDER,
                    CONTRACTOR,
                    RATED_ENTITY,
                    SUBJECT,
                    OPERATOR,
                    DEVELOPER,
                    ADOPTER,
                    ATTACKER,
                    PLAINTIFF,
                    DEFENDANT,
                    AFFECTED_PARTY -> BROAD;
        };
    }
}
