package dev.vlfors.chainnews.causality.internal.adapter.llm;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchOutput;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.domain.AlternativeCause;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceLink;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * Validates the untrusted response against the closed v2 schema and decodes it. Markdown,
 * prose, unknown properties and invalid enums are rejected as a whole.
 */
public final class CausalResponseDecoder {
    private final ObjectMapper objectMapper;
    private final Schema schema;

    public CausalResponseDecoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        var registry = SchemaRegistry.withDefaultDialect(
                SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaIdResolvers(
                        resolvers -> resolvers.mapPrefix("https://chainnews.dev/schemas", "classpath:schemas")));
        this.schema = registry.getSchema(SchemaLocation.of(CausalPromptResources.SCHEMA_ID));
        this.schema.initializeValidators();
    }

    /** Bounded, safe schema violations; empty means the response is schema-valid. */
    public List<String> violations(String raw) {
        var node = parse(raw);
        if (node == null) return List.of("$ [syntax]: malformed JSON");
        return schema
                .validate(node, context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)))
                .stream()
                .map(error -> error.getInstanceLocation() + " [" + error.getKeyword() + "]")
                .distinct()
                .sorted()
                .limit(20)
                .toList();
    }

    public AnalysisBatchOutput decode(String raw, ProviderCall call) {
        var wire = objectMapper.readValue(raw, WireBatch.class);
        return new AnalysisBatchOutput(
                wire.groups().stream()
                        .map(group -> new AnalysisBatchOutput.OutputGroup(
                                group.groupRef(),
                                group.pairs().stream()
                                        .map(pair -> new AnalysisBatchOutput.OutputPair(
                                                pair.candidateRef(), assessment(pair)))
                                        .toList(),
                                group.comparativeOrder(),
                                group.competingCauses(),
                                group.jointInfluenceSets(),
                                group.uncertainties()))
                        .toList(),
                wire.crossGroupObservations().stream()
                        .map(observation -> new AnalysisBatchOutput.CrossGroupObservation(
                                observation.text(), observation.groupRefs(), observation.candidateRefs()))
                        .toList(),
                call);
    }

    private static CausalAssessment assessment(WirePair pair) {
        return new CausalAssessment(
                pair.recommendedRelationType() == null
                        ? null
                        : CausalAssessment.RelationType.valueOf(pair.recommendedRelationType()),
                CausalAssessment.Conclusion.valueOf(pair.assessmentConclusion()),
                pair.reasonCodes(),
                pair.confidence(),
                pair.mechanismChain().stream()
                        .map(step -> new MechanismStep(
                                step.sequence(),
                                step.causeRef(),
                                step.effectRef(),
                                step.change(),
                                step.evidenceRefs(),
                                MechanismStep.Support.valueOf(step.support()),
                                step.uncertainties()))
                        .toList(),
                pair.evidenceLinks().stream()
                        .map(link -> new EvidenceLink(
                                link.evidenceRef(),
                                EvidenceLink.Role.valueOf(link.evidenceRole()),
                                EvidenceLink.Position.valueOf(link.position()),
                                EvidenceLink.TargetKind.valueOf(link.targetKind()),
                                link.targetRef(),
                                EvidenceLink.AssertionMode.valueOf(link.assertionMode()),
                                EvidenceLink.Strength.valueOf(link.strength()),
                                link.rationale()))
                        .toList(),
                pair.alternativeCauses().stream()
                        .map(alternative -> new AlternativeCause(
                                alternative.description(),
                                alternative.evidenceRefs(),
                                AlternativeCause.RelativePlausibility.valueOf(alternative.relativePlausibility())))
                        .toList(),
                pair.assumptions(),
                pair.uncertaintyCodes(),
                pair.uncertainties(),
                pair.rationale());
    }

    private JsonNode parse(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return objectMapper.readTree(raw);
        } catch (JacksonException malformed) {
            return null;
        }
    }

    record WireBatch(List<WireGroup> groups, List<WireObservation> crossGroupObservations) {}

    record WireGroup(
            String groupRef,
            List<WirePair> pairs,
            List<String> comparativeOrder,
            List<String> competingCauses,
            List<List<String>> jointInfluenceSets,
            List<String> uncertainties) {}

    record WirePair(
            String candidateRef,
            String recommendedRelationType,
            String assessmentConclusion,
            List<String> reasonCodes,
            double confidence,
            List<WireStep> mechanismChain,
            List<WireLink> evidenceLinks,
            List<WireAlternative> alternativeCauses,
            List<String> assumptions,
            List<String> uncertaintyCodes,
            List<String> uncertainties,
            String rationale) {}

    record WireStep(
            int sequence,
            String causeRef,
            String effectRef,
            String change,
            List<String> evidenceRefs,
            String support,
            List<String> uncertainties) {}

    record WireLink(
            String evidenceRef,
            String evidenceRole,
            String position,
            String targetKind,
            String targetRef,
            String assertionMode,
            String strength,
            String rationale) {}

    record WireAlternative(String description, List<String> evidenceRefs, String relativePlausibility) {}

    record WireObservation(String text, List<String> groupRefs, List<String> candidateRefs) {}
}
