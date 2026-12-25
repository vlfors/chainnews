package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Trust boundary for untrusted required-role repair patches.
 *
 * <p>A patch may only add arguments for roles that were requested for that
 * mention, and every added argument must be backed by a quote that occurs
 * verbatim and exactly once in the referenced segment. Type, modality,
 * statement, time and the original arguments are never changed. An invalid
 * patch is rejected as a whole and the original mention is kept.</p>
 */
public final class RequiredRolePatchMerger {

    private final EventTypeRolePolicy rolePolicy;
    private final EventMentionDraftConverter converter;
    private final RequiredIdentityRoleCompletenessChecker checker;

    public RequiredRolePatchMerger(
            EventTypeRolePolicy rolePolicy,
            EventMentionDraftConverter converter,
            RequiredIdentityRoleCompletenessChecker checker) {
        this.rolePolicy = Objects.requireNonNull(rolePolicy, "rolePolicy must not be null");
        this.converter = Objects.requireNonNull(converter, "converter must not be null");
        this.checker = Objects.requireNonNull(checker, "checker must not be null");
    }

    public Merge merge(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> drafts,
            List<RequiredRoleRepairRequest> requests,
            List<RequiredRolePatchDraft> patches) {
        Objects.requireNonNull(article, "article must not be null");
        Objects.requireNonNull(segments, "segments must not be null");
        Objects.requireNonNull(requests, "requests must not be null");
        Objects.requireNonNull(patches, "patches must not be null");
        var merged = new ArrayList<>(Objects.requireNonNull(drafts, "drafts must not be null"));
        var segmentsById = new LinkedHashMap<String, ArticleSegment>();
        segments.forEach(segment -> segmentsById.put(segment.id(), segment));

        var requested = new LinkedHashMap<Integer, RequiredRoleRepairRequest>();
        requests.forEach(request -> requested.put(request.mentionIndex(), request));
        var patchesByIndex = new LinkedHashMap<Integer, List<RequiredRolePatchDraft>>();
        var rejected = 0;
        for (var patch : patches) {
            if (patch == null || !requested.containsKey(patch.mentionIndex())) {
                rejected++;
                continue;
            }
            patchesByIndex
                    .computeIfAbsent(patch.mentionIndex(), ignored -> new ArrayList<>())
                    .add(patch);
        }

        var accepted = 0;
        var results = new ArrayList<RequiredRoleRepairMentionResult>();
        for (var request : requests) {
            var candidates = patchesByIndex.getOrDefault(request.mentionIndex(), List.of());
            if (candidates.isEmpty()) {
                results.add(RequiredRoleRepairMentionResult.unchanged(
                        request, RequiredRoleRepairStatus.NO_EVIDENCE, "no patch returned"));
                continue;
            }
            if (candidates.size() > 1) {
                rejected += candidates.size();
                results.add(RequiredRoleRepairMentionResult.unchanged(
                        request, RequiredRoleRepairStatus.INVALID_RESPONSE, "multiple patches for one mention"));
                continue;
            }
            var original = merged.get(request.mentionIndex());
            try {
                var patched = apply(article, segments, segmentsById, original, request, candidates.getFirst());
                merged.set(request.mentionIndex(), patched);
                accepted++;
                results.add(new RequiredRoleRepairMentionResult(
                        request.mentionIndex(),
                        request.type(),
                        request.gaps(),
                        RequiredRoleRepairStatus.APPLIED,
                        candidates.getFirst().arguments().size(),
                        null,
                        checker.check(patched)));
            } catch (PatchRejectedException exception) {
                rejected++;
                results.add(RequiredRoleRepairMentionResult.unchanged(
                        request, RequiredRoleRepairStatus.INVALID_RESPONSE, exception.getMessage()));
            }
        }
        return new Merge(List.copyOf(merged), results, accepted, rejected);
    }

    private EventMentionDraft apply(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            Map<String, ArticleSegment> segmentsById,
            EventMentionDraft original,
            RequiredRoleRepairRequest request,
            RequiredRolePatchDraft patch) {
        if (original.type() != request.type()) {
            throw new PatchRejectedException("mention type changed");
        }
        if (patch.arguments() == null || patch.arguments().isEmpty()) {
            throw new PatchRejectedException("patch contains no arguments");
        }
        var allowedRoles = request.gaps().requestedRoles();
        var known = new HashSet<String>();
        for (var argument : original.arguments()) {
            known.add(key(argument.role(), argument.value()));
        }
        var arguments = new ArrayList<>(original.arguments());
        var evidence = new ArrayList<>(original.evidence());
        var evidenceIds = new HashSet<String>();
        original.evidence().forEach(item -> evidenceIds.add(item.segmentId()));

        for (var argument : patch.arguments()) {
            validate(argument, request.type(), allowedRoles, segmentsById);
            if (!known.add(key(argument.role(), argument.value()))) {
                throw new PatchRejectedException("argument duplicates an existing " + argument.role());
            }
            arguments.add(new EventArgumentDraft(argument.role(), argument.value(), argument.segmentId()));
            if (evidenceIds.add(argument.segmentId())) {
                evidence.add(new EvidenceReferenceDraft(argument.segmentId()));
            }
        }

        var patched = new EventMentionDraft(
                original.type(),
                original.statement(),
                original.modality(),
                original.trigger(),
                arguments,
                original.time(),
                evidence,
                original.rawTypeLabel());
        try {
            converter.convert(article, segments, patched);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new PatchRejectedException("patched mention failed validation: " + exception.getMessage());
        }
        return patched;
    }

    private void validate(
            RequiredRoleArgumentDraft argument,
            EventType type,
            Set<EventArgumentRole> allowedRoles,
            Map<String, ArticleSegment> segmentsById) {
        if (argument == null || argument.role() == null) {
            throw new PatchRejectedException("argument role is missing");
        }
        if (!rolePolicy.allows(type, argument.role())) {
            throw new PatchRejectedException("role " + argument.role() + " is not allowed for " + type);
        }
        if (!allowedRoles.contains(argument.role())) {
            throw new PatchRejectedException("role " + argument.role() + " was not requested");
        }
        if (argument.value() == null || argument.value().isBlank()) {
            throw new PatchRejectedException("argument value is blank");
        }
        var segment = argument.segmentId() == null ? null : segmentsById.get(argument.segmentId());
        if (segment == null) {
            throw new PatchRejectedException("unknown evidence segment");
        }
        var quote = argument.quote();
        if (quote == null || quote.isBlank()) {
            throw new PatchRejectedException("evidence quote is blank");
        }
        var first = segment.text().indexOf(quote);
        if (first < 0) {
            throw new PatchRejectedException("quote does not occur verbatim in " + segment.id());
        }
        if (segment.text().indexOf(quote, first + 1) >= 0) {
            throw new PatchRejectedException("quote is ambiguous in " + segment.id());
        }
        if (!quote.contains(argument.value())) {
            throw new PatchRejectedException("argument value does not occur in its quote");
        }
    }

    private static String key(EventArgumentRole role, String value) {
        return role + "\u0000" + RequiredIdentityRoleCompletenessChecker.normalize(value);
    }

    /** Result of merging all patches returned by one repair call. */
    public record Merge(
            List<EventMentionDraft> drafts,
            List<RequiredRoleRepairMentionResult> mentions,
            int acceptedPatches,
            int rejectedPatches) {
        public Merge {
            drafts = List.copyOf(drafts);
            mentions = List.copyOf(mentions);
        }
    }

    private static final class PatchRejectedException extends RuntimeException {

        private PatchRejectedException(String message) {
            super(message, null, false, false);
        }
    }
}
