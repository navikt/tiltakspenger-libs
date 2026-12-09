import no.nav.tiltakspenger.byggelogikk.Grendekning

plugins {
    id("no.nav.tiltakspenger.bibliotek")
    id("no.nav.tiltakspenger.dekning")
}

dependencies {
    // Either (tilDomene) og CircuitBreaker.ExecutionRejected (CircuitBreakerOpen) er del av modulens public API.
    api(project(":common"))
    api(libs.arrow.core)
    api(libs.arrow.resilience)
    // kotlin-logging er del av public API: HttpKlientError.loggFeil tar imot KLogger.
    api(libs.kotlin.logging.jvm)

    // Sikkerlogg brukes kun i loggFeil/loggTilSikkerlogg-kroppene og regnes foreløpig som domene-akseptabel; splittes i interface (domene) og impl (infra) på sikt.
    implementation(project(":logging"))

    testImplementation(project(":test-common"))
}

tasks.withType<Jar> {
    archiveBaseName.set("httpklient-domene")
}

dekning {
    grener = Grendekning.KREVES
}
