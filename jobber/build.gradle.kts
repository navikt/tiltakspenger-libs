import no.nav.tiltakspenger.byggelogikk.Grendekning

plugins {
    id("no.nav.tiltakspenger.bibliotek")
    id("no.nav.tiltakspenger.dekning")
}

dependencies {
    implementation(project(":common"))
    implementation(project(":logging"))
    implementation(project(":json"))
    // httpklient er api fordi HttpTransport og HttpKlientError er del av LeaderPodLookupClient sitt public API.
    api(project(":httpklient:httpklient-infrastruktur"))

    implementation(libs.kotlinx.coroutines.core.jvm)
    implementation(libs.arrow.core)
    implementation(libs.atomicfu)
    api(libs.micrometer.core)

    testImplementation(project(":test-common"))
    testImplementation(testFixtures(project(":httpklient:httpklient-infrastruktur")))
    testImplementation(libs.micrometer.registry.prometheus)
}

dekning {
    grener = Grendekning.KREVES
}
