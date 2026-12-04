plugins {
    id("no.nav.tiltakspenger.githooks")
    id("no.nav.tiltakspenger.sbom")
}

subprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("junit.jupiter.execution.parallel.enabled", "true")
        systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
        systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent")
    }
}
