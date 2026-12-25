package dev.vlfors.chainnews.events.internal.application.entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Argument values that describe something instead of naming it (REL-44): «a branch», «the stock», «Those funds»,
 * «broad crypto rally». They get no provisional entity, so they can neither join unrelated events nor anchor
 * candidate search. Only applied after the catalog found nothing («the S&P 500» still resolves).
 */
public final class GenericDescriptionPolicy {
    public static final String VERSION = "generic-description-v4";

    private static final Set<String> INDEFINITE = Set.of("a", "an", "another", "some", "several", "many");
    /** Referential arguments are evidence text, not globally reusable entity names. */
    private static final Set<String> REFERENTIAL_PRONOUNS = Set.of(
            "he",
            "she",
            "him",
            "her",
            "it",
            "they",
            "them",
            "his",
            "hers",
            "its",
            "their",
            "theirs",
            "himself",
            "herself",
            "itself",
            "themselves");

    private static final Set<String> DETERMINERS = Set.of(
            "the",
            "this",
            "that",
            "these",
            "those",
            "its",
            "their",
            "his",
            "her",
            "our",
            "such",
            "other",
            "both",
            "each",
            "all",
            "most",
            "existing",
            "former");
    static final Set<String> GENERIC_HEADS = Set.of(
            "stock",
            "stocks",
            "share",
            "shares",
            "sector",
            "sectors",
            "fund",
            "funds",
            "facility",
            "facilities",
            "branch",
            "branches",
            "office",
            "offices",
            "rally",
            "market",
            "markets",
            "company",
            "companies",
            "firm",
            "firms",
            "price",
            "prices",
            "investor",
            "investors",
            "trader",
            "traders",
            "official",
            "officials",
            "analyst",
            "analysts",
            "plant",
            "plants",
            "factory",
            "factories",
            "project",
            "projects",
            "deal",
            "deals",
            "unit",
            "units",
            "subsidiary",
            "subsidiaries",
            "business",
            "businesses",
            "executive",
            "executives",
            "employee",
            "employees",
            "worker",
            "workers",
            "customer",
            "customers",
            "user",
            "users",
            "holder",
            "holders",
            "token",
            "tokens",
            "coin",
            "coins",
            "asset",
            "assets",
            "equities",
            "bonds",
            "lawmakers",
            "regulators",
            "authorities",
            "exchange",
            "platform",
            "industry",
            "economy",
            "index",
            "indices");

    public boolean generic(String value) {
        var tokens = new ArrayList<>(List.of(value.strip().split("\\s+")));
        if (tokens.isEmpty() || tokens.getFirst().isEmpty()) {
            return true;
        }
        if (tokens.size() == 1 && REFERENTIAL_PRONOUNS.contains(lower(tokens.getFirst()))) {
            return true;
        }
        if (INDEFINITE.contains(lower(tokens.getFirst()))) {
            return true;
        }
        while (!tokens.isEmpty() && DETERMINERS.contains(lower(tokens.getFirst()))) {
            tokens.removeFirst();
        }
        if (tokens.isEmpty()) {
            return true;
        }
        if (!GENERIC_HEADS.contains(lower(tokens.getLast()))) {
            return false;
        }
        // A capitalised word or a number after the determiners names something: «Bitcoin spot funds».
        return tokens.stream()
                .noneMatch(token -> Character.isUpperCase(token.codePointAt(0))
                        || token.chars().anyMatch(Character::isDigit));
    }

    /** Lower-case words that still belong to a name: «Bank of America», «committee of the British Parliament». */
    private static final Set<String> NAME_CONNECTORS =
            Set.of("of", "and", "&", "for", "the", "de", "du", "la", "le", "von", "van", "der", "on", "in", "at", "to");
    /** Head words that refer to an actor even in a descriptive phrase: «Ireland's central bank», «Tennessee lawmakers». */
    private static final Set<String> ACTOR_HEADS = Set.of(
            "government",
            "administration",
            "parliament",
            "senate",
            "congress",
            "court",
            "police",
            "army",
            "military",
            "ministry",
            "regulator",
            "regulators",
            "cabinet",
            "committee",
            "committees",
            "chair",
            "chairs",
            "envoy",
            "minister",
            "lawmakers",
            "legislators",
            "president",
            "judge",
            "council",
            "authority",
            "authorities",
            "officials",
            "board",
            "bank",
            "agency",
            "spokesperson",
            "leader",
            "leaders",
            "ceo",
            "founder",
            "union",
            "party");

    /**
     * REL-51: for an actor role (organization or person), a phrase that is not an actor — «145 new oil wells»,
     * «additional oil production», «Azerbaijan's 2027 oil output forecast», «Canada's west coast ban on oil
     * tankers». It starts with a number, or contains lower-case content words and its head (last word) is neither
     * capitalised, nor a code, nor an actor or organization word. Single words are left to the type rules.
     */
    public boolean describesActor(String value) {
        var tokens = new ArrayList<>(List.of(value.strip().split("\\s+")));
        while (!tokens.isEmpty() && DETERMINERS.contains(lower(tokens.getFirst()))) {
            tokens.removeFirst();
        }
        if (tokens.size() < 2) {
            return false;
        }
        if (tokens.getFirst().matches("[\\d.,%$]+")) {
            return true;
        }
        var plain = tokens.stream()
                .filter(token -> {
                    var word = lower(token);
                    return !word.isEmpty() && !NAME_CONNECTORS.contains(word) && !nameLike(token);
                })
                .count();
        if (plain == 0) {
            return false;
        }
        // A proper name or code anywhere (not just a possessive owner) makes it a named thing:
        // «EPYC Embedded 9006 processors», «export rules for advanced AI accelerators».
        if (tokens.stream().anyMatch(token -> nameLike(token) && !possessive(token))) {
            return false;
        }
        var head = tokens.getLast();
        var headWord = lower(head);
        return !nameLike(head)
                && !ACTOR_HEADS.contains(headWord)
                && !EntityRoleTypePolicy.ORGANIZATION_WORDS.contains(headWord);
    }

    private static boolean possessive(String token) {
        var word = token.replaceAll("[^\\p{L}\\p{N}'’]+$", "");
        return word.endsWith("'s") || word.endsWith("’s") || word.endsWith("s'") || word.endsWith("s’");
    }

    /** Capitalised, or a code/brand with an upper-case letter or a digit next to letters («iShares», «Web3»). */
    private static boolean nameLike(String token) {
        return token.chars().anyMatch(Character::isUpperCase)
                || token.chars().anyMatch(Character::isDigit) && token.chars().anyMatch(Character::isLetter);
    }

    private static String lower(String token) {
        var word = token.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+$", "");
        return word.endsWith("'s") || word.endsWith("’s") ? word.substring(0, word.length() - 2) : word;
    }
}
