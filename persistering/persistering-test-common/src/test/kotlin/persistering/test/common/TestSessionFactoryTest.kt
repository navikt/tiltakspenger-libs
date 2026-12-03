package no.nav.tiltakspenger.libs.persistering.test.common

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

internal class TestSessionFactoryTest {

    @Test
    fun `feiler når en ny sesjon startes inne i en åpen sesjon, men tillater gjenbruk av den åpne`() {
        val sessionFactory = TestSessionFactory()

        sessionFactory.withTransactionContext { tx ->
            shouldThrow<AssertionError> { sessionFactory.withSessionContext { } }
            sessionFactory.withTransactionContext(tx) { 1 } + sessionFactory.use(tx) { 1 }
        } shouldBe 2
    }
}
