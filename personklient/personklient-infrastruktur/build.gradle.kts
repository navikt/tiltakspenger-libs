import no.nav.tiltakspenger.byggelogikk.Grendekning

plugins {
    id("no.nav.tiltakspenger.bibliotek")
    id("no.nav.tiltakspenger.dekning")
}

dependencies {
    implementation(project(":logging"))
    implementation(project(":json"))
    implementation(project(":common"))
    implementation(project(":httpklient:httpklient-infrastruktur"))
    implementation(project(":personklient:personklient-domene"))

    implementation(libs.arrow.core)

    implementation(libs.kotlinx.coroutines.core)

    implementation(libs.caffeine)

    testImplementation(project(":test-common"))
    testImplementation(testFixtures(project(":httpklient:httpklient-infrastruktur")))
}

tasks.withType<Jar> {
    archiveBaseName.set("personklient-infrastruktur")
}

dekning {
    grener = Grendekning.KREVES
}

kover {
    currentProject {
        createVariant("httpklientKlienter") {
            add("jvm")
        }
    }

    reports {
        // Klientene på felles HttpKlient holdes på 100 % via en filtrert rapportvariant (per-regel-filter finnes ikke i kover-DSL-en).
        variant("httpklientKlienter") {
            filters {
                includes {
                    classes(
                        "no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesHttpPersonklient*",
                        "no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklient",
                        "no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklient.Companion",
                        "no.nav.tiltakspenger.libs.personklient.infra.pdl.HentPersonResponse*",
                        "no.nav.tiltakspenger.libs.personklient.infra.skjerming.FellesHttpSkjermingsklient*",
                        "no.nav.tiltakspenger.libs.personklient.infra.skjerming.FellesSkjermingsklient",
                        "no.nav.tiltakspenger.libs.personklient.infra.skjerming.FellesSkjermingsklient.Companion",
                    )
                }
            }
            verify {
                rule {
                    minBound(100)
                }
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.named("koverVerifyHttpklientKlienter"))
}
