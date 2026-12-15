package com.fridge.manager.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Phase 77: 강제 여부를 먼저 판단해, 최신 버전 코드가 비어 있어도 최소 버전 미만이면 강제 업데이트로 안내 */
class AppUpdateDecisionTest {

    private fun decide(current: Int, min: Int, latest: Int?, name: String? = null) =
        FridgeRepository.decideAppUpdate(current, min, latest, name)

    @Test
    fun `forced update is reported even when latest version code is missing`() {
        val decision = decide(current = 5, min = 7, latest = null)!!
        assertEquals(true, decision.isForce)
        assertEquals(7, decision.versionCode)
        assertEquals("0.1.7", decision.versionName)
    }

    @Test
    fun `no update when latest is missing and not forced`() {
        assertNull(decide(current = 7, min = 7, latest = null))
    }

    @Test
    fun `optional update only when latest is newer`() {
        assertNull(decide(current = 7, min = 1, latest = 7))
        val decision = decide(current = 7, min = 1, latest = 8, name = "1.2.0")!!
        assertEquals(false, decision.isForce)
        assertEquals(8, decision.versionCode)
        assertEquals("1.2.0", decision.versionName)
    }

    @Test
    fun `forced update uses latest version when it satisfies minimum`() {
        val decision = decide(current = 5, min = 7, latest = 9, name = "2.0.0")!!
        assertEquals(true, decision.isForce)
        assertEquals(9, decision.versionCode)
        assertEquals("2.0.0", decision.versionName)
    }

    @Test
    fun `forced update falls back to minimum when latest is older than minimum`() {
        val decision = decide(current = 5, min = 7, latest = 6, name = "old")!!
        assertEquals(true, decision.isForce)
        assertEquals(7, decision.versionCode)
        assertEquals("0.1.7", decision.versionName)
    }
}
