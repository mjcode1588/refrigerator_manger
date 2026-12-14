package com.fridge.manager.core.network

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** Phase 47 — 연결 복구 시 자동 동기화 판단과 연결 상태 감지. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReconnectSyncTest {

    /** 끊겼다가 돌아왔고 밀린 일이 있으면 동기화한다 */
    @Test
    fun syncsWhenReconnectedWithPendingWork() {
        val decider = ReconnectSyncDecider()
        assertFalse(decider.onConnectivityChanged(isOnline = true, hasPendingWork = true))
        assertFalse(decider.onConnectivityChanged(isOnline = false, hasPendingWork = true))
        assertTrue(decider.onConnectivityChanged(isOnline = true, hasPendingWork = true))
    }

    /** 앱을 켰을 때 이미 연결돼 있던 것은 복구가 아니다 */
    @Test
    fun firstOnlineStateIsNotAReconnect() {
        assertFalse(ReconnectSyncDecider().onConnectivityChanged(isOnline = true, hasPendingWork = true))
    }

    /** 밀린 일이 없으면 연결이 돌아와도 동기화하지 않는다 */
    @Test
    fun doesNotSyncWithoutPendingWork() {
        val decider = ReconnectSyncDecider()
        decider.onConnectivityChanged(isOnline = false, hasPendingWork = false)
        assertFalse(decider.onConnectivityChanged(isOnline = true, hasPendingWork = false))
    }

    /** 연결된 상태가 이어지는 동안에는 한 번만 동기화한다 */
    @Test
    fun syncsOnlyOncePerReconnect() {
        val decider = ReconnectSyncDecider()
        decider.onConnectivityChanged(isOnline = false, hasPendingWork = true)
        assertTrue(decider.onConnectivityChanged(isOnline = true, hasPendingWork = true))
        assertFalse(decider.onConnectivityChanged(isOnline = true, hasPendingWork = true))
        decider.onConnectivityChanged(isOnline = false, hasPendingWork = true)
        assertTrue(decider.onConnectivityChanged(isOnline = true, hasPendingWork = true))
    }

    /** 수집을 시작하면 현재 연결 상태를 먼저 알려 준다 */
    @Test
    fun monitorEmitsCurrentStateFirst(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val monitor = NetworkAvailabilityMonitor(context)

        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, capabilities)
        assertEquals(true, monitor.isOnline.first())

        shadowOf(cm).setDefaultNetworkActive(false)
        shadowOf(cm).setActiveNetworkInfo(null)
        assertEquals(false, monitor.isOnline.first())
    }
}
