package mica.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlin.random.Random

internal data class RouteState(val available: Boolean, val route: Network? = null)

internal fun defaultRoutes(context: Context): Flow<RouteState> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    if (manager == null) {
        trySend(RouteState(true))
        close()
        return@callbackFlow
    }
    fun publish(network: Network? = manager.activeNetwork) {
        val capabilities = network?.let(manager::getNetworkCapabilities)
        val available = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        trySend(RouteState(available, if (available) network else null))
    }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = publish(network)
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            trySend(RouteState(online, if (online) network else null))
        }
        override fun onLost(network: Network) {
            publish(manager.activeNetwork?.takeUnless { it == network })
        }
    }
    try {
        manager.registerDefaultNetworkCallback(callback)
    } catch (_: SecurityException) {
        trySend(RouteState(true))
        awaitClose()
        return@callbackFlow
    }
    publish()
    awaitClose { manager.unregisterNetworkCallback(callback) }
}

internal enum class ConnectionAttempt { Retry, RetryAfterReady, Stop }

internal class ReconnectSupervisor(
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val jitter: () -> Long = { Random.nextLong(0, 251) }
) {
    private val owner = Mutex()

    suspend fun run(
        routes: Flow<RouteState>,
        withoutNetwork: () -> Unit,
        attempt: suspend (retry: Boolean) -> ConnectionAttempt,
        retryInitially: Boolean = false
    ) {
        if (!owner.tryLock()) return
        try {
            var attempted = retryInitially
            var terminal = false
            routes.distinctUntilChanged().collectLatest { route ->
                if (terminal) return@collectLatest
                if (!route.available) {
                    withoutNetwork()
                    return@collectLatest
                }
                var failures = 0
                while (true) {
                    val retry = attempted
                    attempted = true
                    when (attempt(retry)) {
                        ConnectionAttempt.Stop -> {
                            terminal = true
                            return@collectLatest
                        }
                        ConnectionAttempt.RetryAfterReady -> failures = 0
                        ConnectionAttempt.Retry -> Unit
                    }
                    wait(reconnectDelay(failures, jitter()))
                    failures = (failures + 1).coerceAtMost(6)
                }
            }
        } finally {
            owner.unlock()
        }
    }
}

internal fun reconnectDelay(attempt: Int, jitter: Long): Long =
    (1_000L shl attempt.coerceIn(0, 5)).coerceAtMost(30_000) + jitter.coerceIn(0, 250)

internal fun invalidSavedSession(code: String?): Boolean =
    code in setOf("token.invalid", "token.expired", "session.invalid", "session.expired",
        "auth.token.invalid", "auth.token.expired", "auth.session.invalid", "auth.session.expired")
