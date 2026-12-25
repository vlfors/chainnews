package dev.vlfors.chainnews;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class InternalDependencyRulesTest {

    private static final JavaClasses APPLICATION_CLASSES =
            new ClassFileImporter().importPackages("dev.vlfors.chainnews");

    @Test
    void domainCodeDoesNotDependOnFrameworks() {
        noClasses()
                .that()
                .resideInAPackage("..internal.domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..", "org.apache.kafka..", "org.neo4j..", "jakarta.persistence..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void domainAndApplicationCodeDoNotDependOnAdapters() {
        noClasses()
                .that()
                .resideInAnyPackage("..internal.domain..", "..internal.application..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..internal.adapter..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void businessModulesDoNotDependOnStackDiagnostics() {
        noClasses()
                .that()
                .resideInAnyPackage(
                        "..ingestion..",
                        "..events..",
                        "..candidates..",
                        "..causality..",
                        "..validation..",
                        "..graph..",
                        "..query..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..stack..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void eventExtractionDoesNotDependOnDownstreamProcessing() {
        noClasses()
                .that()
                .resideInAPackage("..events.internal.application.extraction..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..candidates..", "..causality..", "..graph..", "..query..", "..validation..")
                .allowEmptyShould(true)
                .check(APPLICATION_CLASSES);
    }

    @Test
    void springAiIsConfinedToAiProviderAdapters() {
        noClasses()
                .that()
                .resideOutsideOfPackages(
                        "..events.internal.adapter.llm..",
                        "..events.internal.adapter.embedding..",
                        "..causality.internal.adapter.llm..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.ai..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void eventApplicationLayerDoesNotDependOnAiProviderSdks() {
        noClasses()
                .that()
                .resideInAPackage("..events.internal.application..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.ai..", "com.openai..", "dev.langchain4j..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void causalityDoesNotReachIntoUpstreamInternalsOrTheGraph() {
        noClasses()
                .that()
                .resideInAPackage("..causality..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "..candidates.internal..",
                        "..events.internal..",
                        "..graph..",
                        "org.neo4j..",
                        "org.springframework.data.neo4j..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void causalityApplicationLayerStaysProviderAndFrameworkNeutral() {
        noClasses()
                .that()
                .resideInAnyPackage("..causality.internal.application..", "..causality.internal.domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "org.apache.kafka..",
                        "tools.jackson..",
                        "com.fasterxml.jackson.databind..",
                        "java.sql..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void validationUsesOnlyPublicUpstreamContractsAndNeverTheGraph() {
        noClasses()
                .that()
                .resideInAPackage("..validation..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "..causality.internal..",
                        "..candidates.internal..",
                        "..events..",
                        "..graph..",
                        "..query..",
                        "org.neo4j..",
                        "org.springframework.data.neo4j..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void validationApplicationLayerStaysFrameworkNeutral() {
        noClasses()
                .that()
                .resideInAnyPackage("..validation.internal.application..", "..validation.internal.domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "org.apache.kafka..",
                        "tools.jackson..",
                        "com.fasterxml.jackson.databind..",
                        "java.sql..",
                        "..candidates..",
                        "..causality.internal..")
                .check(APPLICATION_CLASSES);
    }

    @Test
    void publicRelationContractDoesNotExposeInternalTypes() {
        noClasses()
                .that()
                .resideInAPackage("..validation.acceptedrelations..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..validation.internal..")
                .check(APPLICATION_CLASSES);
    }
}
