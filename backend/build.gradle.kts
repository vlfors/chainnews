import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    alias(libs.plugins.spring.boot)
}

group = "dev.vlfors.chainnews"
version = "0.1.0-SNAPSHOT"
description = "Causal News Graph backend — modular monolith"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(libs.versions.java.get().toInt()))
    }
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation(platform(libs.spring.modulith.bom))
    implementation(platform(libs.spring.ai.bom))
    annotationProcessor(platform(SpringBootPlugin.BOM_COORDINATES))
    testAnnotationProcessor(platform(SpringBootPlugin.BOM_COORDINATES))

    implementation(libs.spring.modulith.starter.core)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.kafka)
    implementation(libs.spring.boot.starter.neo4j)
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.web)
    runtimeOnly(libs.postgresql)
    implementation(libs.rome)
    implementation(libs.jsoup)
    implementation(libs.networknt.json.schema.validator)
    implementation(libs.spring.ai.model)
    implementation(libs.spring.ai.ollama)
    implementation(libs.spring.ai.openai)
    runtimeOnly(libs.micrometer.registry.prometheus)
    implementation(libs.spring.boot.starter.flyway)
    runtimeOnly(libs.flyway.database.postgresql)

    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(platform(libs.spring.modulith.bom))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.modulith.starter.test)
    testImplementation(libs.archunit)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.jdbc.test)
    testImplementation(libs.spring.boot.starter.kafka.test)
    testImplementation(libs.spring.boot.starter.neo4j.test)
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation(libs.spring.boot.starter.actuator.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.junit)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.neo4j)
    testImplementation(libs.testcontainers.kafka)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

springBoot {
    mainClass.set("dev.vlfors.chainnews.ChainNewsApplication")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

val integrationTestSourceSet = sourceSets.create("integrationTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

configurations[integrationTestSourceSet.implementationConfigurationName]
    .extendsFrom(configurations.testImplementation.get())
configurations[integrationTestSourceSet.runtimeOnlyConfigurationName]
    .extendsFrom(configurations.testRuntimeOnly.get())

tasks.register<Test>("integrationTest") {
    description = "Runs integration tests that require external infrastructure."
    group = "verification"
    testClassesDirs = integrationTestSourceSet.output.classesDirs
    classpath = integrationTestSourceSet.runtimeClasspath
    shouldRunAfter(tasks.test)
}

tasks.register<JavaExec>("pairHistoryPreflight") {
    description = "Classifies explicitly scoped open pairs against persisted decision history without dispatch."
    group = "verification"
    classpath = integrationTestSourceSet.runtimeClasspath
    mainClass = "dev.vlfors.chainnews.CausalBenchmarkPairHistoryPreflight"
}
