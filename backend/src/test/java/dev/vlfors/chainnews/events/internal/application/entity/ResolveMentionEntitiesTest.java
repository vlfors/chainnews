package dev.vlfors.chainnews.events.internal.application.entity;

import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.port.EntityResolutionStore;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ResolveMentionEntitiesTest {

    private static final UUID MENTION_ID = new UUID(0, 1);
    private static final UUID RUN_ID = new UUID(0, 2);
    private static final UUID ACME_ID = new UUID(0, 3);
    private static final UUID IBM_ID = new UUID(0, 4);
    private static final UUID CHAT_GPT_ID = new UUID(0, 5);
    private static final UUID PROVISIONAL_ID = new UUID(0, 6);
    private static final UUID NEWSOM_ID = new UUID(0, 7);
    private static final UUID SEC_ID = new UUID(0, 8);
    private static final UUID STRATEGY_ORG_ID = new UUID(0, 11);
    private static final UUID STRATEGY_ASSET_ID = new UUID(0, 12);
    private static final UUID BITCOIN_ID = new UUID(0, 13);

    @Test
    void resolvesExactNamesAndAliasesButKeepsFuzzyAndNewNamesUnconfirmed() {
        var mention = mention();
        var store = new InMemoryStore(List.of(
                variant(ACME_ID, CanonicalEntityType.ORGANIZATION, "Acme", "acme", EntityNameMatchKind.CANONICAL_NAME),
                variant(
                        IBM_ID,
                        CanonicalEntityType.ORGANIZATION,
                        "International Business Machines",
                        "ibm",
                        EntityNameMatchKind.CONFIRMED_ALIAS),
                variant(
                        CHAT_GPT_ID,
                        CanonicalEntityType.PRODUCT,
                        "ChatGPT",
                        "chatgpt",
                        EntityNameMatchKind.CANONICAL_NAME)));
        var resolver = new ResolveMentionEntities(
                mentionId -> Optional.of(new PersistedEventMention(mentionId, RUN_ID, mention)),
                store,
                new EntityNameNormalizer(),
                new EntityNameSimilarity(),
                new EntityRoleTypePolicy(),
                "entity-resolution-test-v1",
                0.72,
                10,
                100);

        var facts = resolver.execute(MENTION_ID);

        assertThat(facts.participantIds(EventArgumentRole.COMPANY)).containsExactly(ACME_ID);
        assertThat(facts.participantIds(EventArgumentRole.BUYER)).containsExactly(IBM_ID);
        assertThat(facts.participantIds(EventArgumentRole.PRODUCT)).isEmpty();
        assertThat(facts.locationIds()).containsExactly(PROVISIONAL_ID);
        assertThat(facts.provisionalEntityIds()).containsExactly(PROVISIONAL_ID);
        assertThat(store.saved.resolutions())
                .extracting(MentionEntityResolution::status)
                .containsExactly(
                        EntityResolutionStatus.RESOLVED,
                        EntityResolutionStatus.RESOLVED,
                        EntityResolutionStatus.AMBIGUOUS,
                        EntityResolutionStatus.PROVISIONAL);
        assertThat(store.saved.resolutions().get(2).candidates())
                .extracting(EntityResolutionCandidate::entityId)
                .containsExactly(CHAT_GPT_ID);
        assertThat(store.saved.resolutions().get(3).selectedEntityId()).contains(PROVISIONAL_ID);
    }

    @Test
    void legalFormVariantOfAProvisionalOrganizationReusesItButAPersonOrHoldingsDoesNot() {
        var acme = new UUID(0, 777);
        var text = "Acme Inc. hired; Acme Holdings sold; Acme Ltd spokesperson";
        var evidence = evidence(text);
        var mention = mention(
                EventType.ACQUISITION,
                text,
                List.of(
                        new EventArgument(EventArgumentRole.COMPANY, "Acme Inc.", evidence),
                        new EventArgument(EventArgumentRole.ORGANIZATION, "Acme Holdings", evidence),
                        new EventArgument(EventArgumentRole.EXECUTIVE, "Acme Ltd", evidence)),
                evidence);
        var store = new InMemoryStore(List.of());
        store.provisional.put("ORGANIZATION:acme", acme);

        resolver(mention, store).execute(MENTION_ID);

        var resolutions = store.saved.resolutions();
        assertThat(resolutions.get(0).selectedEntityId()).contains(acme);
        assertThat(resolutions.get(0).reasonCodes()).containsExactly(EntityResolutionReason.PROVISIONAL_NAME_VARIANT);
        assertThat(resolutions.get(0).method()).isEqualTo(EntityResolutionMethod.PROVISIONAL_VARIANT);
        assertThat(resolutions.get(1).selectedEntityId())
                .as("Holdings is not a legal form")
                .contains(PROVISIONAL_ID);
        assertThat(resolutions.get(2).selectedEntityId())
                .as("a person is never a legal-form variant")
                .contains(PROVISIONAL_ID);
    }

    @Test
    void anExistingProvisionalWithTheSameNameIsPlainReuseNotAVariant() {
        var text = "Lydian expanded";
        var evidence = evidence(text);
        var mention = mention(
                EventType.ACQUISITION,
                text,
                List.of(new EventArgument(EventArgumentRole.COMPANY, "Lydian", evidence)),
                evidence);
        var store = new InMemoryStore(List.of());
        store.provisional.put("ORGANIZATION:lydian", PROVISIONAL_ID);

        resolver(mention, store).execute(MENTION_ID);

        var resolution = store.saved.resolutions().getFirst();
        assertThat(resolution.selectedEntityId()).contains(PROVISIONAL_ID);
        assertThat(resolution.reasonCodes()).containsExactly(EntityResolutionReason.NO_CANDIDATES_PROVISIONAL);
        assertThat(resolution.method()).isEqualTo(EntityResolutionMethod.PROVISIONAL_NEW);
    }

    @Test
    void parentheticalTickerResolvesByNameOrSymbolAndDescriptionsGetNoEntity() {
        var ethereum = new UUID(0, 801);
        var zcash = new UUID(0, 802);
        var text = "Ethereum (CRYPTO: ETH) and Zcash (ZEC-USD) rose; Unknown Coin (CRYPTO: ETH); the stock; "
                + "Those funds; Samsung Electronics (SSNLF) shares";
        var evidence = evidence(text);
        var mention = mention(
                EventType.MARKET_MOVEMENT,
                text,
                List.of(
                        new EventArgument(EventArgumentRole.ASSET, "Ethereum (CRYPTO: ETH)", evidence),
                        new EventArgument(EventArgumentRole.ASSET, "Zcash (ZEC-USD)", evidence),
                        new EventArgument(EventArgumentRole.ASSET, "Unknown Coin (CRYPTO: ETH)", evidence),
                        new EventArgument(EventArgumentRole.ASSET, "the stock", evidence),
                        new EventArgument(EventArgumentRole.SUBJECT, "Those funds", evidence),
                        new EventArgument(EventArgumentRole.ASSET, "Samsung Electronics (SSNLF) shares", evidence)),
                evidence);
        var store = new InMemoryStore(List.of(
                variant(
                        ethereum,
                        CanonicalEntityType.ASSET,
                        "Ethereum",
                        "ethereum",
                        EntityNameMatchKind.CANONICAL_NAME),
                variant(ethereum, CanonicalEntityType.ASSET, "Ethereum", "eth", EntityNameMatchKind.CONFIRMED_ALIAS),
                variant(zcash, CanonicalEntityType.ASSET, "Zcash", "zcash", EntityNameMatchKind.CANONICAL_NAME)));

        resolver(mention, store).execute(MENTION_ID);

        var resolutions = store.saved.resolutions();
        assertThat(resolutions.get(0).selectedEntityId()).contains(ethereum);
        assertThat(resolutions.get(1).selectedEntityId()).contains(zcash);
        assertThat(resolutions.get(2).selectedEntityId())
                .as("the symbol of a trailing ticker")
                .contains(ethereum);
        assertThat(resolutions.get(3).status()).isEqualTo(EntityResolutionStatus.AMBIGUOUS);
        assertThat(resolutions.get(3).method()).isEqualTo(EntityResolutionMethod.GENERIC_DESCRIPTION);
        assertThat(resolutions.get(4).reasonCodes()).containsExactly(EntityResolutionReason.GENERIC_DESCRIPTION);
        assertThat(resolutions.get(5).sourceName())
                .as("the stored argument stays verbatim")
                .isEqualTo("Samsung Electronics (SSNLF) shares");
        assertThat(resolutions.get(5).normalizedName()).isEqualTo("samsung electronics shares");
    }

    @Test
    void genericDescriptionsAreDescriptionsAndNamesAreNot() {
        var policy = new GenericDescriptionPolicy();

        assertThat(List.of(
                        "the stock",
                        "The stock",
                        "Those funds",
                        "a branch",
                        "a 250-ton pilot plant",
                        "another office",
                        "existing facilities",
                        "broad crypto rally",
                        "the company's shares",
                        "the sector",
                        "The national average gasoline price",
                        "He",
                        "she",
                        "him",
                        "Her",
                        "it",
                        "They",
                        "them",
                        "himself",
                        "herself",
                        "itself",
                        "themselves"))
                .allMatch(policy::generic);
        assertThat(List.of(
                        "The KOSPI",
                        "U.S. spot Bitcoin ETFs",
                        "Arena Energy",
                        "PayMore",
                        "22 offshore platforms",
                        "Bitcoin spot funds",
                        "oil",
                        "Dangote refinery",
                        "Alberta’s oilpatch"))
                .noneMatch(policy::generic);
    }

    @Test
    void unresolvedPronounsRemainEvidenceAndNeverCreateProvisionalEntities() {
        var text = "He warned that it could fail";
        var evidence = evidence(text);
        var mention = mention(
                EventType.LEADERSHIP_CHANGE,
                text,
                List.of(
                        new EventArgument(EventArgumentRole.EXECUTIVE, "He", evidence),
                        new EventArgument(EventArgumentRole.SUBJECT, "it", evidence)),
                evidence);
        var store = new InMemoryStore(List.of());

        resolver(mention, store).execute(MENTION_ID);

        assertThat(store.saved.resolutions()).allSatisfy(resolution -> {
            assertThat(resolution.status()).isEqualTo(EntityResolutionStatus.AMBIGUOUS);
            assertThat(resolution.reasonCodes()).containsExactly(EntityResolutionReason.GENERIC_DESCRIPTION);
            assertThat(resolution.selectedEntityId()).isEmpty();
        });
        assertThat(store.createdTypes).isEmpty();
    }

    /** REL-51: phrases in an actor role that are not names get no entity, names keep theirs. */
    @Test
    void actorPhrasesThatAreNotNamesAreDescriptions() {
        var policy = new GenericDescriptionPolicy();

        assertThat(List.of(
                        "145 new oil wells",
                        "additional oil production",
                        "Azerbaijan's 2027 oil output forecast",
                        "Canada’s west coast ban on oil tankers",
                        "Alberta’s oilpatch",
                        "the recent reforms in the oil industry"))
                .allMatch(policy::describesActor);
        assertThat(List.of(
                        "Arena Energy",
                        "Bank of America",
                        "Alberta government",
                        "Bermuda's Department of Health",
                        "iShares Ethereum Trust",
                        "Web3 Foundation",
                        "Robert Barr",
                        "Sandisk",
                        "the Senate Banking Committee",
                        "LG Electronics",
                        "Ireland’s central bank",
                        "Iran's envoy to Pakistan",
                        "Tennessee lawmakers",
                        "committee of the British Parliament",
                        "Democratic congressional committee chairs",
                        "arena energy",
                        "EPYC Embedded 9006 processors",
                        "export rules for advanced AI accelerators"))
                .noneMatch(policy::describesActor);
    }

    /** REL-51 fix: a descriptive SUBJECT («industrial power tariffs») keeps an OTHER entity, an actor role drops it. */
    @Test
    void descriptiveSubjectKeepsAnOtherEntityButADescriptiveActorGetsNone() {
        var text = "Taiwan raised industrial power tariffs";
        var evidence = evidence(text);
        var subject = mention(
                EventType.ACQUISITION,
                text,
                List.of(new EventArgument(EventArgumentRole.SUBJECT, "industrial power tariffs", evidence)),
                evidence);
        var subjectStore = new InMemoryStore(List.of());
        resolver(subject, subjectStore).execute(MENTION_ID);
        assertThat(subjectStore.saved.resolutions().getFirst().status()).isEqualTo(EntityResolutionStatus.PROVISIONAL);
        assertThat(subjectStore.createdTypes).containsExactly(CanonicalEntityType.OTHER);

        var actorText = "additional oil production said";
        var actorEvidence = evidence(actorText);
        var actor = mention(
                EventType.ACQUISITION,
                actorText,
                List.of(new EventArgument(EventArgumentRole.BUYER, "additional oil production", actorEvidence)),
                actorEvidence);
        var actorStore = new InMemoryStore(List.of());
        resolver(actor, actorStore).execute(MENTION_ID);
        assertThat(actorStore.saved.resolutions().getFirst().status()).isEqualTo(EntityResolutionStatus.AMBIGUOUS);
    }

    @Test
    void actorRoleTypesANewEntityByItsNameAndReusesItAcrossActorTypes() {
        var policy = new EntityRoleTypePolicy();

        assertThat(policy.provisionalType(EventArgumentRole.SUBJECT, "Arena Energy"))
                .isEqualTo(CanonicalEntityType.ORGANIZATION);
        assertThat(policy.provisionalType(EventArgumentRole.SUBJECT, "Sandisk"))
                .isEqualTo(CanonicalEntityType.ORGANIZATION);
        assertThat(policy.provisionalType(EventArgumentRole.PLAINTIFF, "Robert Barr"))
                .isEqualTo(CanonicalEntityType.PERSON);
        assertThat(policy.provisionalType(EventArgumentRole.SUBJECT, "regional power grid"))
                .isEqualTo(CanonicalEntityType.OTHER);
        assertThat(policy.provisionalType(EventArgumentRole.COMPANY, "Robert Barr"))
                .as("a role with a fixed type keeps it")
                .isEqualTo(CanonicalEntityType.ORGANIZATION);

        var arena = new UUID(0, 901);
        var text = "arena energy said";
        var evidence = evidence(text);
        var mention = mention(
                EventType.ACQUISITION,
                text,
                List.of(new EventArgument(EventArgumentRole.SUBJECT, "arena energy", evidence)),
                evidence);
        var store = new InMemoryStore(List.of());
        store.provisional.put("OTHER:arena energy", arena);

        resolver(mention, store).execute(MENTION_ID);

        assertThat(store.saved.resolutions().getFirst().selectedEntityId())
                .as("lower-case typed OTHER now, found under OTHER from an earlier run")
                .contains(arena);
    }

    @Test
    void provisionalNameVariantsStripOnlyOneLegalFormOfAnOrganization() {
        var variants = new ProvisionalNameVariants();

        assertThat(variants.variants(CanonicalEntityType.ORGANIZATION, "acme robotics inc"))
                .startsWith("acme robotics inc", "acme robotics")
                .contains("acme robotics corp", "acme robotics ltd");
        assertThat(variants.variants(CanonicalEntityType.ORGANIZATION, "acme co ltd"))
                .contains("acme", "acme inc");
        assertThat(variants.variants(CanonicalEntityType.ORGANIZATION, "acme holdings"))
                .doesNotContain("acme")
                .contains("acme holdings inc");
        assertThat(variants.variants(CanonicalEntityType.ORGANIZATION, "inc"))
                .as("nothing but a legal form")
                .containsExactly(
                        "inc",
                        "inc inc",
                        "inc incorporated",
                        "inc corp",
                        "inc corporation",
                        "inc co",
                        "inc company",
                        "inc ltd",
                        "inc limited",
                        "inc llc",
                        "inc plc",
                        "inc lp",
                        "inc llp",
                        "inc sa",
                        "inc ag",
                        "inc nv",
                        "inc gmbh",
                        "inc co ltd",
                        "inc co inc");
        assertThat(variants.variants(CanonicalEntityType.PERSON, "john smith ltd"))
                .isEmpty();
    }

    @Test
    void normalizesUnicodePunctuationAndScoresSimilarNamesDeterministically() {
        var normalizer = new EntityNameNormalizer();
        var similarity = new EntityNameSimilarity();

        assertThat(normalizer.normalize("  ACME—Labs, Inc. ")).isEqualTo("acme labs inc");
        assertThat(similarity.score("chatgp", "chatgpt")).isCloseTo(6.0 / 7.0, within(1.0e-12));
    }

    @Test
    void resolvesAnAuthorityToEitherAPersonOrAnOrganizationWithoutCrossTypeOrganizationMatch() {
        var text = "Gavin Newsom SEC";
        var evidence = evidence(text);
        var mention = mention(
                EventType.REGULATORY_DECISION,
                text,
                List.of(
                        new EventArgument(EventArgumentRole.AUTHORITY, "Gavin Newsom", evidence),
                        new EventArgument(EventArgumentRole.AUTHORITY, "SEC", evidence),
                        new EventArgument(EventArgumentRole.ORGANIZATION, "Gavin Newsom", evidence)),
                evidence);
        var store = new InMemoryStore(List.of(
                variant(
                        NEWSOM_ID,
                        CanonicalEntityType.PERSON,
                        "Gavin Newsom",
                        "gavin newsom",
                        EntityNameMatchKind.CANONICAL_NAME),
                variant(SEC_ID, CanonicalEntityType.ORGANIZATION, "SEC", "sec", EntityNameMatchKind.CANONICAL_NAME)));
        var resolver = resolver(mention, store);

        var facts = resolver.execute(MENTION_ID);

        assertThat(facts.participantIds(EventArgumentRole.AUTHORITY)).containsExactlyInAnyOrder(NEWSOM_ID, SEC_ID);
        assertThat(facts.participantIds(EventArgumentRole.ORGANIZATION)).containsExactly(PROVISIONAL_ID);
        assertThat(store.saved.resolutions())
                .extracting(MentionEntityResolution::status)
                .containsExactly(
                        EntityResolutionStatus.RESOLVED,
                        EntityResolutionStatus.RESOLVED,
                        EntityResolutionStatus.PROVISIONAL);
    }

    @Test
    void issuerAndSecurityWithTheSameNameResolveToTheIssuerForAnActorRoleAndToTheSecurityForAnAssetRole() {
        var text = "Strategy bought 12,000 Bitcoin; Strategy shares rose";
        var evidence = evidence(text);
        var mention = mention(
                EventType.ACQUISITION,
                text,
                List.of(
                        new EventArgument(EventArgumentRole.BUYER, "Strategy", evidence),
                        new EventArgument(EventArgumentRole.TARGET, "Bitcoin", evidence),
                        new EventArgument(EventArgumentRole.ASSET, "Strategy", evidence)),
                evidence);
        var store = new InMemoryStore(List.of(
                variant(
                        STRATEGY_ORG_ID,
                        CanonicalEntityType.ORGANIZATION,
                        "Strategy",
                        "strategy",
                        EntityNameMatchKind.CANONICAL_NAME),
                variant(
                        STRATEGY_ASSET_ID,
                        CanonicalEntityType.ASSET,
                        "Strategy",
                        "strategy",
                        EntityNameMatchKind.CANONICAL_NAME),
                variant(
                        BITCOIN_ID,
                        CanonicalEntityType.ASSET,
                        "Bitcoin",
                        "bitcoin",
                        EntityNameMatchKind.CANONICAL_NAME)));

        var facts = resolver(mention, store).execute(MENTION_ID);

        assertThat(facts.participantIds(EventArgumentRole.BUYER)).containsExactly(STRATEGY_ORG_ID);
        assertThat(facts.participantIds(EventArgumentRole.TARGET)).containsExactly(BITCOIN_ID);
        assertThat(facts.participantIds(EventArgumentRole.ASSET)).containsExactly(STRATEGY_ASSET_ID);
        var buyer = store.saved.resolutions().getFirst();
        assertThat(buyer.status()).isEqualTo(EntityResolutionStatus.RESOLVED);
        assertThat(buyer.reasonCodes()).containsExactly(EntityResolutionReason.EXACT_NAME_ROLE_PREFERENCE);
        assertThat(buyer.method()).isEqualTo(EntityResolutionMethod.CATALOG_ROLE_PREFERENCE);
        assertThat(buyer.evidence())
                .as("the fragment the argument was read from (REL-35)")
                .isNotNull()
                .extracting(it -> it.text())
                .isEqualTo(text);
        assertThat(buyer.candidates()).hasSize(2);
    }

    @Test
    void exactTieBetweenTwoActorsStaysAmbiguous() {
        var text = "Mercury acquired a startup";
        var evidence = evidence(text);
        var mention = mention(
                EventType.ACQUISITION,
                text,
                List.of(new EventArgument(EventArgumentRole.BUYER, "Mercury", evidence)),
                evidence);
        var store = new InMemoryStore(List.of(
                variant(
                        new UUID(0, 101),
                        CanonicalEntityType.ORGANIZATION,
                        "Mercury",
                        "mercury",
                        EntityNameMatchKind.CANONICAL_NAME),
                variant(
                        new UUID(0, 102),
                        CanonicalEntityType.PERSON,
                        "Mercury",
                        "mercury",
                        EntityNameMatchKind.CANONICAL_NAME)));

        resolver(mention, store).execute(MENTION_ID);

        assertThat(store.saved.resolutions().getFirst().status()).isEqualTo(EntityResolutionStatus.AMBIGUOUS);
        assertThat(store.saved.resolutions().getFirst().reasonCodes())
                .containsExactly(EntityResolutionReason.MULTIPLE_EXACT_MATCHES);
    }

    private static EntityNameVariant variant(
            UUID id,
            CanonicalEntityType type,
            String canonicalName,
            String normalizedName,
            EntityNameMatchKind matchKind) {
        return new EntityNameVariant(id, type, canonicalName, normalizedName, matchKind);
    }

    private static EventMention mention() {
        var articleId = new UUID(0, 10);
        var hash = "a".repeat(64);
        var text = "Acme IBM ChatGP Atlantis";
        var evidence = new EvidenceReference(articleId, hash, 0, text.length(), text);
        return new EventMention(
                articleId,
                hash,
                EventType.ACQUISITION,
                "Entity resolution test",
                EventModality.OCCURRED,
                null,
                List.of(
                        new EventArgument(EventArgumentRole.COMPANY, "Acme", evidence),
                        new EventArgument(EventArgumentRole.BUYER, "IBM", evidence),
                        new EventArgument(EventArgumentRole.PRODUCT, "ChatGP", evidence),
                        new EventArgument(EventArgumentRole.LOCATION, "Atlantis", evidence)),
                MentionedTime.unknown(),
                List.of(evidence));
    }

    private static ResolveMentionEntities resolver(EventMention mention, InMemoryStore store) {
        return new ResolveMentionEntities(
                mentionId -> Optional.of(new PersistedEventMention(mentionId, RUN_ID, mention)),
                store,
                new EntityNameNormalizer(),
                new EntityNameSimilarity(),
                new EntityRoleTypePolicy(),
                "entity-resolution-test-v2",
                0.72,
                10,
                100);
    }

    private static EventMention mention(
            EventType type, String statement, List<EventArgument> arguments, EvidenceReference evidence) {
        return new EventMention(
                evidence.articleId(),
                "a".repeat(64),
                type,
                statement,
                EventModality.OCCURRED,
                null,
                arguments,
                MentionedTime.unknown(),
                List.of(evidence));
    }

    private static EvidenceReference evidence(String text) {
        return new EvidenceReference(new UUID(0, 10), "a".repeat(64), 0, text.length(), text);
    }

    private static final class InMemoryStore implements EntityResolutionStore {

        private final List<EntityNameVariant> variants;
        private final Map<String, UUID> provisional = new LinkedHashMap<>();
        private final List<CanonicalEntityType> createdTypes = new ArrayList<>();
        private MentionEntityResolutionBatch saved;

        @Override
        public Optional<UUID> findProvisionalByNames(CanonicalEntityType type, List<String> normalizedNames) {
            return normalizedNames.stream()
                    .map(name -> type.name() + ":" + name)
                    .filter(provisional::containsKey)
                    .findFirst()
                    .map(provisional::get);
        }

        private InMemoryStore(List<EntityNameVariant> variants) {
            this.variants = variants;
        }

        @Override
        public Optional<MentionEntityResolutionBatch> findCompleted(UUID mentionId, String algorithmVersion) {
            return Optional.ofNullable(saved);
        }

        @Override
        public List<EntityNameVariant> findExactNameVariants(String normalizedName) {
            return variants.stream()
                    .filter(variant -> variant.normalizedName().equals(normalizedName))
                    .toList();
        }

        @Override
        public List<EntityNameVariant> findConfirmedNameVariants(int limit) {
            return variants;
        }

        @Override
        public UUID getOrCreateProvisional(
                UUID requestedId, CanonicalEntityType entityType, String sourceName, String normalizedName) {
            createdTypes.add(entityType);
            return PROVISIONAL_ID;
        }

        @Override
        public void save(MentionEntityResolutionBatch batch) {
            saved = batch;
        }
    }
}
