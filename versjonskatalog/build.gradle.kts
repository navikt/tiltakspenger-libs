/**
 * Publiserer `gradle/libs.versions.toml` som en versjonskatalog app-repoene kan importere.
 *
 * Katalogen er ett av fire lag i det delte byggoppsettet, og det svakeste: den kan kun deklarere koordinater og versjoner.
 * Constraints som skal virke transitivt hører hjemme i `plattform`, og alt som krever `exclude` eller resolusjonsregler hører hjemme i convention-pluginene.
 *
 * Konsumeres i app-repoets `settings.gradle.kts`:
 * ```
 * dependencyResolutionManagement {
 *     versionCatalogs {
 *         create("libs") { from("no.nav.tiltakspenger.libs:versjonskatalog:<versjon>") }
 *     }
 * }
 * ```
 */

plugins {
    `version-catalog`
    id("no.nav.tiltakspenger.publisering")
}

// Gradle genererer den publiserte TOML-fila på nytt og fjerner alle kommentarer.
// Begrunnelsene for låste versjoner står derfor bare i kilden, https://github.com/navikt/tiltakspenger-libs/blob/main/gradle/libs.versions.toml.
catalog {
    versionCatalog {
        from(files("../gradle/libs.versions.toml"))
    }
}

publishing {
    publications {
        create<MavenPublication>("versjonskatalog") {
            artifactId = project.name
            from(components["versionCatalog"])
        }
    }
}
