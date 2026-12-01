package no.nav.toi

import com.zaxxer.hikari.HikariDataSource
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * Shutdown hooken kaller App.close(). Da skal ingenting opprettes, for RapidApplication registrerer en ny
 * shutdown hook og kaster IllegalStateException("Shutdown in progress") når JVM-en avslutter.
 */
class AppAvslutningTest {

    /** Datasource uten tilkoblinger. HikariDataSource() kobler seg ikke til før getConnection kalles. */
    private val dataSource = HikariDataSource()

    @Test
    fun `close på app som aldri er startet oppretter verken rapid eller schedulere og lukker datasource`() {
        val infra = object : TestInfrastructureContext(dataSource = dataSource) {
            override val rapidsConnection: TestRapid
                get() = error("Rapiden skal ikke opprettes ved avslutning")
            override val leaderElection: LeaderElectionMock
                get() = error("Schedulere skal ikke opprettes ved avslutning")
        }

        App(ctx = ApplicationContext(infra)).close()

        assertThat(dataSource.isClosed).isTrue()
    }

    @Test
    fun `close stopper rapid som er tatt i bruk`() {
        val rapid = mockk<TestRapid>(relaxed = true)
        val ctx = ApplicationContext(testInfraMedRapid(rapid))
        ctx.rapidsConnection

        App(ctx = ctx).close()

        verify(exactly = 1) { rapid.stop() }
    }

    @Test
    fun `close lukker datasource selv om stopp av rapid feiler`() {
        val feil = RuntimeException("Stopp feilet")
        val rapid = mockk<TestRapid>(relaxed = true) { every { stop() } throws feil }
        val ctx = ApplicationContext(testInfraMedRapid(rapid))
        ctx.rapidsConnection

        assertThatThrownBy { App(ctx = ctx).close() }.isSameAs(feil)
        assertThat(dataSource.isClosed).isTrue()
    }

    private fun testInfraMedRapid(rapid: TestRapid) = object : TestInfrastructureContext(dataSource = dataSource) {
        override val rapidsConnection: TestRapid = rapid
    }
}
