package com.fridge.manager.core.network

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkErrorMessagesTest {

    @Test
    fun timeout_mapsToDelayMessage() {
        assertEquals(NetworkErrorMessages.TIMEOUT, NetworkErrorMessages.forConnectivity(SocketTimeoutException("timeout")))
    }

    @Test
    fun offlineErrors_mapToConnectionMessage_notRawEnglishText() {
        listOf(
            UnknownHostException("Unable to resolve host \"myfridges.duckdns.org\""),
            ConnectException("Failed to connect to /10.0.0.1:443"),
            IOException("unexpected end of stream"),
        ).forEach { err ->
            assertEquals(NetworkErrorMessages.OFFLINE, NetworkErrorMessages.forConnectivity(err))
        }
    }

    @Test
    fun nonNetworkErrors_returnNull() {
        assertNull(NetworkErrorMessages.forConnectivity(IllegalStateException("x")))
    }
}
