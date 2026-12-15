package com.fridge.manager.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Phase 47 — 기기의 기본 네트워크에 인터넷 연결이 있는지 알려 준다.
 * 연결이 돌아왔을 때 밀린 동기화를 다시 시도하는 데 쓴다.
 */
@Singleton
class NetworkAvailabilityMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** 수집을 시작하면 현재 상태를 먼저 내보내고, 이후 바뀔 때마다 내보낸다. */
    val isOnline: Flow<Boolean> = callbackFlow {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            trySend(true)
            awaitClose { }
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            }

            override fun onLost(network: Network) {
                trySend(false)
            }
        }
        trySend(currentlyOnline(cm))
        val registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        awaitClose {
            if (registered) runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }.distinctUntilChanged()

    private fun currentlyOnline(cm: ConnectivityManager): Boolean = runCatching {
        val network = cm.activeNetwork ?: return false
        cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: false
    }.getOrDefault(true)
}

/**
 * Phase 47 — 연결 상태 변화를 받아 `지금 다시 동기화할지`를 정한다.
 * 끊겼다가 돌아온 순간에만, 그리고 밀린 일(보내지 못한 장보기 체크 또는 동기화 실패 표시)이 있을 때만 true.
 */
class ReconnectSyncDecider {
    private var wasOnline: Boolean? = null

    fun onConnectivityChanged(isOnline: Boolean, hasPendingWork: Boolean): Boolean {
        val reconnected = wasOnline == false && isOnline
        wasOnline = isOnline
        return reconnected && hasPendingWork
    }
}

/**
 * Phase 120 — 다시 연결 동기화는 앱이 보일 때(`ON_START`~`ON_STOP`)만 한다.
 * 보이지 않는 동안 다시 연결되면 기억해 두었다가 다음 [onStart] 에서 한 번만 실행한다.
 */
class ReconnectSyncGate {
    private var started = false
    private var deferred = false

    /** 앱이 보이게 됨. 보이지 않는 동안 미뤄 둔 동기화가 있으면 `true`(한 번만). */
    @Synchronized
    fun onStart(): Boolean {
        started = true
        val run = deferred
        deferred = false
        return run
    }

    @Synchronized
    fun onStop() {
        started = false
    }

    /** 다시 연결 동기화가 필요함. 보이는 중이면 `true`(지금 실행), 아니면 미루고 `false`. */
    @Synchronized
    fun onReconnectSyncNeeded(): Boolean {
        if (started) return true
        deferred = true
        return false
    }
}

/**
 * Phase 84 — 연결이 돌아왔을 때 다시 확인할 `밀린 일`이 있는지.
 * 보내지 못한 장보기 체크·동기화 실패 표시뿐 아니라, 연결 화면의 실패 상태와
 * `저장된 목록 보기`(오프라인 진입) 중에도 서버 연결을 다시 확인해야 한다.
 */
object ReconnectPendingWork {
    fun has(
        serverCheckFailed: Boolean,
        offlineEntry: Boolean,
        hasSyncError: Boolean,
        hasPendingPurchases: Boolean,
    ): Boolean = serverCheckFailed || offlineEntry || hasSyncError || hasPendingPurchases
}
