// Cyclonedx-pluginen i plugins-blokka under drar inn jackson 2 på build-logics EGEN buildscript-classpath.
// Det er en egen konfigurasjon som jackson2-bom-løftet i dependencies-blokka lenger ned ikke når - det løftet
// gjelder artefaktet konsumentene henter, mens dette gjelder bygget av build-logic selv (inkludert som del av
// rotbygget, og dermed med i avhengighetsgrafen repoet sender inn).
// Jackson 2 styres med BOM-en på én linje, så Dependabot kan oppdatere den sammen med `jackson2` i katalogen.
// Versjonen er skrevet ut fordi buildscript-blokka evalueres før katalog-accessorene finnes; hold den i takt med `jackson2` i katalogen.
buildscript {
    dependencies {
        // Lukker sårbarheter i jackson-databind og jackson-core fra cyclonedx-pluginen.
        add("classpath", platform("com.fasterxml.jackson:jackson-bom:2.22.4"))
        constraints {
            // `kotlin-dsl` (versjonen følger Gradle-distribusjonen) drar kotlin-gradle-plugin 2.4.0 med CVE-2026-53914
            // (usikker deserialisering i build cache). Hold i sync med `kotlin` i katalogen; kan fjernes når Gradle
            // selv leverer en kotlin-dsl som bygger på Kotlin >= 2.4.20 (sjekk med `./gradlew -p build-logic buildEnvironment`).
            add("classpath", "org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
        }
    }
}

plugins {
    `kotlin-dsl`
    `maven-publish`
    // Egen SBOM: build-logic er et eget bygg, og fanges derfor ikke av aggregatet i hovedbygget.
    alias(libs.plugins.cyclonedx)
}

// Kan ikke bruke `no.nav.tiltakspenger.publisering` — den er definert her inne, og et bygg kan ikke applisere sine egne plugins.
// `kotlin-dsl` drar inn `java-gradle-plugin`, som sammen med `maven-publish` lager både hovedpublikasjonen
// og en markør per prekompilert skript-plugin, slik at app-repoene kan skrive `id("no.nav.tiltakspenger.kotlin")`.
group = "no.nav.tiltakspenger.libs"
version = providers.gradleProperty("version").getOrElse("0.0.0-lokal")

// Nekter å publisere en lokal utviklingsversjon: GitHub Packages er immutable, og et feilaktig
// versjonsnummer kan verken overskrives eller trekkes tilbake.
val publisertVersjon = version.toString()
tasks.withType<PublishToMavenRepository>().configureEach {
    doFirst {
        require(!publisertVersjon.endsWith("-lokal")) {
            "build-logic må publiseres med -Pversion=<versjon>. Nekter å publisere $publisertVersjon."
        }
    }
}

// Samme reproduserbarhet som `no.nav.tiltakspenger.kotlin` gir modulene; build-logic bruker ikke sin egen konvensjon.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Samme SBOM-konvensjoner som `no.nav.tiltakspenger.sbom` gir modulene; build-logic kan ikke bruke sin egen plugin.
// Uten componentGroup får rotnoden en uoppslåelig `pkg:maven/unspecified/...`-purl, og uten avgrensningen
// beskriver SBOM-en også avhengigheter som aldri havner på konsumentens buildscript-classpath.
tasks.named<org.cyclonedx.gradle.BaseCyclonedxTask>("cyclonedxBom") {
    componentGroup = "no.nav.tiltakspenger.libs"
    projectType = org.cyclonedx.model.Component.Type.LIBRARY
}
tasks.withType<org.cyclonedx.gradle.CyclonedxDirectTask>().configureEach {
    includeConfigs = listOf("runtimeClasspath")
}

publishing {
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/navikt/tiltakspenger-libs")
            credentials {
                username = "x-access-token"
                password = providers.environmentVariable("GITHUB_TOKEN").orNull
            }
        }
    }
}

dependencies {
    // Runtime-classpathen her blir konsumentenes buildscript-classpath, og cyclonedx-pluginen drar inn
    // Jackson 2 med åpne advisories (databind/core 2.20.1, bl.a. GHSA-j3rv-43j4-c7qm). Bom-en løfter dem
    // over de patchede versjonene — samme grep som `plattform` gjør for app-classpathene.
    implementation(platform(libs.jackson2.bom))
    constraints {
        implementation(libs.freemarker) {
            because("Kover drar freemarker 2.3.32 med GHSA-27j2-h3m2-8237; låsen fjernes når Kover drar freemarker >= 2.3.35.")
        }
    }
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.spotless.gradle.plugin)
    implementation(libs.kover.gradle.plugin)
    implementation(libs.cyclonedx.gradle.plugin)
    // Gjør versjonskatalogens type-sikre accessors (`libs.*`) tilgjengelige i de prekompilerte skript-pluginene.
    // NB: klassen genereres av *konsumentens* katalog. Et app-repo som tar i bruk disse pluginene må derfor
    // importere `versjonskatalog` under navnet `libs` — pluginene slår opp bl.a. `junit-bom`, `junit-jupiter`,
    // `junit-jupiter-params`, `junit-platform-launcher` og `versions.ktlint`.
    implementation(files(libs.javaClass.superclass.protectionDomain.codeSource.location))
}
