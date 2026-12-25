package dev.vlfors.chainnews.candidates.internal.domain;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

public enum CandidateEntityRole {
    BUYER,
    SELLER,
    TARGET,
    ORGANIZATION,
    INVESTOR,
    RECIPIENT,
    COMPANY,
    ISSUER,
    ASSET,
    AWARDER,
    CONTRACTOR,
    RATING_AGENCY,
    RATED_ENTITY,
    EXECUTIVE,
    WORKFORCE,
    AUTHORITY,
    SUBJECT,
    OPERATOR,
    FACILITY,
    LOCATION,
    DEVELOPER,
    PRODUCT,
    SERVICE,
    ADOPTER,
    RESEARCHER,
    ATTACKER,
    PLAINTIFF,
    DEFENDANT,
    AFFECTED_PARTY,
    VEHICLE;

    public static List<String> allowedNames() {
        return Arrays.stream(values()).map(Enum::name).toList();
    }

    public static Optional<CandidateEntityRole> parse(String roleName) {
        if (roleName == null || roleName.isBlank()) return Optional.empty();
        try {
            return Optional.of(valueOf(roleName.strip()));
        } catch (IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }
}
