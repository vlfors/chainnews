package dev.vlfors.chainnews.events.internal.adapter.entity;

import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameNormalizer;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntity;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEntityRegistry;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CanonicalEntityCatalogSeederTest {

    private final List<Registration> registrations = new ArrayList<>();
    private final CanonicalEntityRegistry registry = (id, type, name, normalized, aliases) -> {
        registrations.add(new Registration(id, type, name, aliases));
        return id;
    };

    @Test
    void registersEveryEntryWithAStableIdAndItsAliases() {
        var entry = new CanonicalEntityCatalogProperties.Entry(CanonicalEntityType.ASSET, "Bitcoin", List.of("BTC"));
        var seeder = seeder(new CanonicalEntityCatalogProperties(true, List.of(entry)));

        seeder.run(null);
        seeder.run(null);

        assertThat(registrations).hasSize(2).allSatisfy(registration -> {
            assertThat(registration.id()).isEqualTo(CanonicalEntityCatalogSeeder.requestedId(entry));
            assertThat(registration.type()).isEqualTo(CanonicalEntityType.ASSET);
            assertThat(registration.name()).isEqualTo("Bitcoin");
            assertThat(registration.aliases()).containsOnlyKeys("BTC");
        });
    }

    @Test
    void catalogRunsBeforeTheCandidateFactsBootstrap() throws Exception {
        var seeder = CanonicalEntityCatalogSeeder.class.getAnnotation(Order.class);
        var bootstrap = Class.forName(
                        "dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateFactsBootstrap")
                .getAnnotation(Order.class);

        assertThat(seeder).isNotNull();
        assertThat(seeder.value())
                .as("REL-40: catalog changes reach existing facts in the same start")
                .isLessThan(bootstrap.value());
    }

    @Test
    void disabledCatalogRegistersNothing() {
        seeder(new CanonicalEntityCatalogProperties(
                        false,
                        List.of(new CanonicalEntityCatalogProperties.Entry(
                                CanonicalEntityType.ASSET, "Bitcoin", null))))
                .run(null);

        assertThat(registrations).isEmpty();
    }

    @Test
    void shippedCatalogBindsWithUniqueEntries() throws Exception {
        var environment = new StandardEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yaml"))
                .forEach(environment.getPropertySources()::addLast);

        var catalog = Binder.get(environment)
                .bind("chainnews.events.canonical-entities", CanonicalEntityCatalogProperties.class)
                .get();

        assertThat(catalog.enabled()).isTrue();
        assertThat(catalog.entries()).hasSizeGreaterThan(40);
        assertThat(catalog.entries().stream().map(entry -> entry.type() + ":" + entry.name()))
                .doesNotHaveDuplicates();
        assertThat(catalog.entries()).anySatisfy(entry -> {
            assertThat(entry.name()).isEqualTo("Hyperliquid");
            assertThat(entry.aliases()).contains("Hyperliquid (HYPE)");
        });
        assertThat(catalog.entries())
                .filteredOn(entry -> entry.name().equals("NVIDIA"))
                .extracting(CanonicalEntityCatalogProperties.Entry::type)
                .containsExactlyInAnyOrder(CanonicalEntityType.ASSET, CanonicalEntityType.ORGANIZATION);
        assertThat(CanonicalEntityCatalogSeeder.diagnostics(catalog, new EntityNameNormalizer()))
                .isEmpty();
    }

    @Test
    void reportsANameOwnedByTwoEntitiesOfTheSameType() {
        var first = new CanonicalEntityCatalogProperties.Entry(
                CanonicalEntityType.ORGANIZATION, "Acme", List.of("ACME Inc."));
        var second =
                new CanonicalEntityCatalogProperties.Entry(CanonicalEntityType.ORGANIZATION, "ACME Inc", List.of());

        assertThat(CanonicalEntityCatalogSeeder.diagnostics(
                        new CanonicalEntityCatalogProperties(true, List.of(first, second)), new EntityNameNormalizer()))
                .singleElement()
                .asString()
                .contains("ORGANIZATION:acme inc", "ORGANIZATION:Acme", "ORGANIZATION:ACME Inc");
    }

    private final List<String> relations = new ArrayList<>();

    private CanonicalEntityCatalogSeeder seeder(CanonicalEntityCatalogProperties properties) {
        return new CanonicalEntityCatalogSeeder(
                new RegisterCanonicalEntity(registry, new EntityNameNormalizer()),
                properties,
                (from, to, type) -> relations.add(type + ":" + from + "->" + to));
    }

    @Test
    void issuerAndUnderlyingBecomeTypedRelationsWithGeneratedAliases() {
        var company = new CanonicalEntityCatalogProperties.Entry(CanonicalEntityType.ORGANIZATION, "Microsoft", null);
        var stock = new CanonicalEntityCatalogProperties.Entry(
                CanonicalEntityType.ASSET, "Microsoft stock", List.of("MSFT"), "Microsoft", null);
        var ether = new CanonicalEntityCatalogProperties.Entry(CanonicalEntityType.ASSET, "Ethereum", null);
        var fund = new CanonicalEntityCatalogProperties.Entry(
                CanonicalEntityType.PRODUCT, "Ethereum ETF", null, null, "Ethereum");

        seeder(new CanonicalEntityCatalogProperties(true, List.of(company, stock, ether, fund)))
                .run(null);

        assertThat(relations)
                .containsExactly(
                        "ISSUER_OF:" + CanonicalEntityCatalogSeeder.requestedId(company) + "->"
                                + CanonicalEntityCatalogSeeder.requestedId(stock),
                        "UNDERLYING_ASSET_OF:" + CanonicalEntityCatalogSeeder.requestedId(ether) + "->"
                                + CanonicalEntityCatalogSeeder.requestedId(fund));
        assertThat(stock.allAliases())
                .contains("MSFT", "Microsoft shares", "shares of Microsoft")
                .doesNotContain("Microsoft stock");
        assertThat(fund.allAliases())
                .contains("spot Ethereum ETFs", "Ethereum exchange-traded fund")
                .doesNotContain("Ethereum ETF");
    }

    @Test
    void issuerOnlyOnAnAssetAndUnderlyingOnlyOnAProduct() {
        Assertions.assertThatIllegalArgumentException()
                .isThrownBy(() -> new CanonicalEntityCatalogProperties.Entry(
                        CanonicalEntityType.ORGANIZATION, "Acme", null, "X", null));
        Assertions.assertThatIllegalArgumentException()
                .isThrownBy(() -> new CanonicalEntityCatalogProperties.Entry(
                        CanonicalEntityType.ORGANIZATION, "Acme", null, null, "X"));
        // REL-51: a price benchmark relates to its commodity, without fund aliases.
        var brent = new CanonicalEntityCatalogProperties.Entry(
                CanonicalEntityType.ASSET, "Brent crude", List.of("Brent"), null, "Crude oil");
        Assertions.assertThat(brent.allAliases()).containsExactly("Brent");
    }

    private record Registration(UUID id, CanonicalEntityType type, String name, Map<String, String> aliases) {}
}
