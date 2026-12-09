package no.nav.tiltakspenger.libs.jobber

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

internal class RunCheckFactoryTest {
    private class FakeLeaderPodLookup(
        private val svar: (localHostName: String) -> Either<LeaderPodLookupFeil, Boolean> = { true.right() },
    ) : LeaderPodLookup {
        val mottatteVertsnavn = mutableListOf<String>()

        override fun amITheLeader(localHostName: String): Either<LeaderPodLookupFeil, Boolean> {
            mottatteVertsnavn.add(localHostName)
            return svar(localHostName)
        }
    }

    @Test
    fun `leaderpod - ikke leder`() {
        val fake = FakeLeaderPodLookup { false.right() }
        RunCheckFactory(leaderPodLookup = fake, isReady = { true }).let {
            it.leaderPod().shouldRun() shouldBe JobbSkalIkkeKjøre.IkkeLederPod.left()
            fake.mottatteVertsnavn shouldHaveSize 1
        }
    }

    @Test
    fun `leaderpod - er leder`() {
        val fake = FakeLeaderPodLookup { true.right() }
        RunCheckFactory(leaderPodLookup = fake, isReady = { true }).let {
            it.leaderPod().shouldRun() shouldBe Unit.right()
            fake.mottatteVertsnavn shouldHaveSize 1
        }
    }

    @Test
    fun `leaderpod - oppslag feilet`() {
        val fake = FakeLeaderPodLookup { LeaderPodLookupFeil.Ikke2xx(500, "").left() }
        RunCheckFactory(leaderPodLookup = fake, isReady = { true }).let {
            it.leaderPod().shouldRun() shouldBe
                JobbSkalIkkeKjøre.LederpodOppslagFeilet(LeaderPodLookupFeil.Ikke2xx(500, "")).left()
            fake.mottatteVertsnavn shouldHaveSize 1
        }
    }

    @Test
    fun `leaderpod - oppslag kaster exception`() {
        val fake = FakeLeaderPodLookup { throw IllegalStateException("boom") }

        LeaderPod(
            leaderPodLookup = fake,
            localHostNameProvider = { "pod-1" },
        ).shouldRun().leftOrNull().shouldBeInstanceOf<JobbSkalIkkeKjøre.LederpodOppslagKastet>()

        fake.mottatteVertsnavn shouldBe listOf("pod-1")
    }

    @Test
    fun `leaderpod - vertsnavnoppslag kaster exception`() {
        val fake = FakeLeaderPodLookup()
        LeaderPod(
            leaderPodLookup = fake,
            localHostNameProvider = { throw IllegalStateException("boom") },
        ).shouldRun().leftOrNull().shouldBeInstanceOf<JobbSkalIkkeKjøre.VertsnavnOppslagKastet>()

        fake.mottatteVertsnavn shouldBe emptyList()
    }

    @Test
    fun `isready - ikke klar`() {
        RunCheckFactory(leaderPodLookup = FakeLeaderPodLookup(), isReady = { false })
            .isReady().shouldRun() shouldBe JobbSkalIkkeKjøre.IkkeKlar.left()
    }

    @Test
    fun `isready - klar`() {
        RunCheckFactory(leaderPodLookup = FakeLeaderPodLookup(), isReady = { true })
            .isReady().shouldRun() shouldBe Unit.right()
    }
}
