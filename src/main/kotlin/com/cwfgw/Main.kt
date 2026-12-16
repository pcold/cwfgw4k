@file:OptIn(ExperimentalCoroutinesApi::class)

package com.cwfgw

import com.cwfgw.cache.CacheRepository
import com.cwfgw.cache.RequestCache
import com.cwfgw.config.AppConfig
import com.cwfgw.config.AuthConfig
import com.cwfgw.config.LoginThrottleConfig
import com.cwfgw.config.readBuildId
import com.cwfgw.datahealth.DataHealthRepository
import com.cwfgw.db.Database
import com.cwfgw.db.Transactor
import com.cwfgw.db.poolMetricsOrNull
import com.cwfgw.espn.EspnClient
import com.cwfgw.golfers.GolferRepository
import com.cwfgw.health.DatabaseHealthProbe
import com.cwfgw.health.HealthRepository
import com.cwfgw.leagues.LeagueRepository
import com.cwfgw.scoring.ScoringRepository
import com.cwfgw.seasons.SeasonRepository
import com.cwfgw.teams.TeamRepository
import com.cwfgw.tournamentLinks.TournamentLinkRepository
import com.cwfgw.tournaments.TournamentRepository
import com.cwfgw.users.AuthService
import com.cwfgw.users.AuthSetup
import com.cwfgw.users.LoginThrottle
import com.cwfgw.users.UserRepository
import com.cwfgw.users.seedAdminIfEmpty
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.debug.DebugProbes
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.Security
import java.security.cert.CertificateException
import java.time.Duration
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

private val log = KotlinLogging.logger {}

fun main() {
    val config = AppConfig.load()
    // Install before any coroutines are launched so DebugProbes sees their creation sites.
    // Gated on the same flag that mounts /debug/threads — the probes have non-trivial
    // overhead and prod doesn't need them.
    if (config.debug.enabled) DebugProbes.install()
    val database = Database.start(config.db)
    val httpClient = buildHttpClient()
    val services = buildServices(config, database, httpClient)
    @Suppress("ForbiddenMethodCall") // the server entry point; runBlocking is forbidden outside main and tests
    runBlocking { seedAdminIfEmpty(services.authService, services.userRepository, services.transactor, config.auth) }
    embeddedServer(Netty, port = config.http.port, host = config.http.host) {
        module(services, database.dataSource.poolMetricsOrNull())
    }.start(wait = true)
}

internal fun buildServices(
    config: AppConfig,
    database: Database,
    httpClient: HttpClient,
): AppServices {
    val transactor = Transactor(database.dsl, config.db.maxPoolSize)
    return AppServices.from(
        repositories = postgresRepositories(),
        healthProbe = DatabaseHealthProbe(HealthRepository(), transactor),
        espnClient = EspnClient(httpClient, config.espn),
        transactor = transactor,
        bcryptCost = AuthService.DEFAULT_COST,
        loginThrottle = config.loginThrottle.toLoginThrottle(),
        authSetup = config.auth.toAuthSetup(),
        requestCache =
            RequestCache(
                repository = CacheRepository(),
                tx = transactor,
                revision = config.cache.revision(buildId = readBuildId()),
                defaultTtl = Duration.ofSeconds(config.cache.defaultTtlSeconds),
            ),
        sweepIntervalSeconds = config.cache.sweepIntervalSeconds.value,
        debugEnabled = config.debug.enabled,
    )
}

private fun postgresRepositories(): AppRepositories =
    AppRepositories(
        leagueRepository = LeagueRepository(),
        golferRepository = GolferRepository(),
        seasonRepository = SeasonRepository(),
        teamRepository = TeamRepository(),
        tournamentRepository = TournamentRepository(),
        scoringRepository = ScoringRepository(),
        tournamentLinkRepository = TournamentLinkRepository(),
        dataHealthRepository = DataHealthRepository(),
        userRepository = UserRepository(),
    )

private const val HTTP_CLIENT_CONNECT_TIMEOUT_MS: Long = 10_000
private const val HTTP_CLIENT_REQUEST_TIMEOUT_MS: Long = 30_000

/**
 * Build the outbound HTTP client used for ESPN calls (and any future external
 * service). On macOS we initialize the trust manager from the system Keychain
 * so corporate/MITM proxies (Zscaler, etc.) that have a trusted root in the
 * user's keychain don't fail TLS validation. On other platforms (Linux Cloud
 * Run, etc.) there is no Apple security provider and we fall through to the JDK
 * default trust store, which is what we want there.
 */
internal fun buildHttpClient(): HttpClient {
    val trustManager = systemKeychainTrustManager() ?: defaultJdkTrustManager()
    return HttpClient(CIO) {
        install(HttpTimeout) {
            connectTimeoutMillis = HTTP_CLIENT_CONNECT_TIMEOUT_MS
            requestTimeoutMillis = HTTP_CLIENT_REQUEST_TIMEOUT_MS
        }
        engine {
            https {
                this.trustManager = trustManager
            }
        }
    }
}

@Suppress("CaughtExceptionLogging") // warnUnreadableKeychain logs the throwable at warn and returns null
private fun systemKeychainTrustManager(): X509TrustManager? {
    val apple = Security.getProvider("Apple") ?: return null
    return try {
        val keychain = KeyStore.getInstance("KeychainStore", apple)
        keychain.load(null, null)
        firstX509(TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keychain) })
    } catch (failure: KeyStoreException) {
        warnUnreadableKeychain(failure)
    } catch (failure: NoSuchAlgorithmException) {
        warnUnreadableKeychain(failure)
    } catch (failure: CertificateException) {
        warnUnreadableKeychain(failure)
    } catch (failure: IOException) {
        warnUnreadableKeychain(failure)
    }
}

private fun warnUnreadableKeychain(failure: Exception): X509TrustManager? {
    log.warn(failure) { "System keychain unreadable; using the JDK trust store" }
    return null
}

private fun defaultJdkTrustManager(): X509TrustManager? {
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    val defaultStore: KeyStore? = null
    tmf.init(defaultStore)
    return firstX509(tmf)
}

private fun firstX509(tmf: TrustManagerFactory): X509TrustManager? =
    tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()

private fun LoginThrottleConfig.toLoginThrottle(): LoginThrottle =
    LoginThrottle(maxFailures = maxFailures, window = Duration.ofSeconds(windowSeconds))

// The session secret's one unwrap. Its masked toString() compiles here too, and would sign every cookie with the mask.
internal fun AuthConfig.toAuthSetup(): AuthSetup =
    AuthSetup(
        sessionSecret = sessionSecret.cleartext.toByteArray(),
        sessionMaxAgeSeconds = sessionMaxAgeSeconds,
        cookieSecure = cookieSecure,
    )
