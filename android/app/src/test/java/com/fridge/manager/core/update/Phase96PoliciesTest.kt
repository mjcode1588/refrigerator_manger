package com.fridge.manager.core.update

import com.fridge.manager.data.repository.FridgeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 96: 최소 버전보다 낮은 최신 버전 판단, 받은 APK 버전 확인 */
class Phase96PoliciesTest {

    @Test
    fun `forced update with latest below minimum is preparing and offers no download`() {
        assertTrue(AppUpdateOfferPolicy.isPreparing(currentVersionCode = 5, minVersionCode = 8, latestVersionCode = 7))
        assertFalse(AppUpdateOfferPolicy.canOfferDownload(currentVersionCode = 5, minVersionCode = 8, latestVersionCode = 7))
    }

    @Test
    fun `forced update with unknown latest is preparing`() {
        assertTrue(AppUpdateOfferPolicy.isPreparing(currentVersionCode = 5, minVersionCode = 8, latestVersionCode = null))
        assertFalse(AppUpdateOfferPolicy.canOfferDownload(currentVersionCode = 5, minVersionCode = 8, latestVersionCode = null))
    }

    @Test
    fun `download is offered when latest satisfies minimum or update is optional`() {
        assertFalse(AppUpdateOfferPolicy.isPreparing(currentVersionCode = 5, minVersionCode = 8, latestVersionCode = 8))
        assertTrue(AppUpdateOfferPolicy.canOfferDownload(currentVersionCode = 5, minVersionCode = 8, latestVersionCode = 8))
        // 강제가 아니면 최신 버전이 현재보다 높을 때만
        assertTrue(AppUpdateOfferPolicy.canOfferDownload(currentVersionCode = 5, minVersionCode = 1, latestVersionCode = 6))
        assertFalse(AppUpdateOfferPolicy.canOfferDownload(currentVersionCode = 5, minVersionCode = 1, latestVersionCode = 5))
        assertFalse(AppUpdateOfferPolicy.isPreparing(currentVersionCode = 5, minVersionCode = 1, latestVersionCode = null))
    }

    @Test
    fun `update decision marks preparing only when latest cannot satisfy minimum`() {
        val preparing = FridgeRepository.decideAppUpdate(5, 8, 7, "old")!!
        assertTrue(preparing.isForce)
        assertTrue(preparing.isPreparing)
        assertEquals(8, preparing.versionCode)

        val ok = FridgeRepository.decideAppUpdate(5, 8, 9, "2.0.0")!!
        assertTrue(ok.isForce)
        assertFalse(ok.isPreparing)
        assertEquals(9, ok.versionCode)

        assertFalse(FridgeRepository.decideAppUpdate(5, 1, 6, "1.0.1")!!.isPreparing)
    }

    @Test
    fun `archive version must equal expected version and exceed current`() {
        assertNull(ApkVersionCheck.rejectReason(archiveVersionCode = 9, expectedVersionCode = 9, currentVersionCode = 5))
        // 기대값이 없으면 현재보다 높기만 하면 됨
        assertNull(ApkVersionCheck.rejectReason(archiveVersionCode = 6, expectedVersionCode = null, currentVersionCode = 5))

        val mismatch = ApkVersionCheck.rejectReason(archiveVersionCode = 8, expectedVersionCode = 9, currentVersionCode = 5)
        assertNotNull(mismatch)
        assertTrue(mismatch!!.contains("안내된 버전"))

        val notHigher = ApkVersionCheck.rejectReason(archiveVersionCode = 5, expectedVersionCode = 5, currentVersionCode = 5)
        assertTrue(notHigher!!.contains("높지 않습니다"))

        assertNotNull(ApkVersionCheck.rejectReason(archiveVersionCode = null, expectedVersionCode = 9, currentVersionCode = 5))
    }
}
