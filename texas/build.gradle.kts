import no.nav.tiltakspenger.byggelogikk.Grendekning

plugins {
    id("no.nav.tiltakspenger.bibliotek")
    id("no.nav.tiltakspenger.dekning")
    // TexasClientFake publiseres som testFixtures-variant slik at appene deler én fake i stedet for hver sin.
    `java-test-fixtures`
}

dependencies {
    // httpklient er api: TexasHttpClient tar HttpTransport i konstruktøren og TexasSystemTokenProvider implementerer AuthTokenProvider.
    api(project(":httpklient:httpklient-infrastruktur"))

    implementation(libs.jackson.annotations)
    implementation(libs.ktor.server.auth)
    implementation(libs.arrow.core)
    implementation(project(":logging"))
    implementation(project(":common"))
    implementation(project(":json"))
    // ktor-common er api: saksbehandlerEllerAvvisning returnerer ErrorJson.
    api(project(":ktor-common"))

    // TexasClientFake leser claimene i et JWT med felles objectMapper.
    testFixturesImplementation(project(":json"))
    // AccessToken og Fnr står i signaturene til faken.
    testFixturesApi(project(":common"))

    testImplementation(testFixtures(project(":texas")))
    testImplementation(project(":test-common"))
    testImplementation(project(":ktor-test-common"))
    testImplementation(project(":auth-test-core"))
    testImplementation(testFixtures(project(":httpklient:httpklient-infrastruktur")))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.server.content.negotiation)
    // Kun for TexasAuthenticationProviderTest sin ktor-testserver; produksjonskoden bruker httpklient/libs-json.
    testImplementation(libs.ktor.serialization.jackson3)
    testImplementation(libs.arrow.core.jackson)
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
                        "no.nav.tiltakspenger.libs.texas.client.TexasHttpClient*",
                        "no.nav.tiltakspenger.libs.texas.client.TexasSystemTokenProvider*",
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
