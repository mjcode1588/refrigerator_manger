package com.fridge.manager.core.update

/**
 * Phase 96: 최소 버전(min)이 배포된 최신 버전(latest)보다 높을 때의 업데이트 안내 판단.
 *
 * 최소 버전보다 낮은 앱에서 최신 버전이 없거나 최소 버전보다 낮으면, 그 APK 를 받아 설치해도 여전히 최소 버전 미만이라
 * 강제 업데이트 창이 같은 파일을 계속 내려받게 된다. 이 경우 내려받기 주소를 주지 않고 "준비 중" 안내만 보여 준다
 * (사용은 계속 막는다).
 */
object AppUpdateOfferPolicy {

    /** 새 버전을 준비 중이라 안내만 할 때 문구 */
    const val PREPARING_MESSAGE =
        "필요한 새 버전을 준비하고 있어요. 잠시 뒤 다시 확인하거나, 계속되면 관리자에게 문의해 주세요."

    /**
     * 강제 업데이트인데 받을 수 있는 최신 버전이 최소 버전을 채우지 못하면 true.
     * 강제가 아니면(현재 버전이 최소 버전 이상) 항상 false.
     */
    fun isPreparing(currentVersionCode: Int, minVersionCode: Int, latestVersionCode: Int?): Boolean {
        val isForce = currentVersionCode < minVersionCode
        if (!isForce) return false
        return latestVersionCode == null || latestVersionCode < minVersionCode
    }

    /** 내려받기 주소를 앱에 넘겨도 되는지(준비 중이 아니고 최신 버전이 현재보다 높을 때만). */
    fun canOfferDownload(currentVersionCode: Int, minVersionCode: Int, latestVersionCode: Int?): Boolean {
        if (latestVersionCode == null || latestVersionCode <= currentVersionCode) return false
        return !isPreparing(currentVersionCode, minVersionCode, latestVersionCode)
    }
}

/**
 * Phase 96: 받은 APK 의 versionCode 확인. 정보에 적힌 버전(있으면)과 같고 지금 설치된 버전보다 높아야 설치로 넘어간다.
 */
object ApkVersionCheck {

    /** 문제가 없으면 null, 있으면 사용자에게 보여 줄 사유 */
    fun rejectReason(archiveVersionCode: Long?, expectedVersionCode: Int?, currentVersionCode: Int): String? {
        if (archiveVersionCode == null) return "다운로드된 APK의 버전 정보를 읽을 수 없습니다."
        if (expectedVersionCode != null && archiveVersionCode != expectedVersionCode.toLong()) {
            return "다운로드된 APK 버전(Build $archiveVersionCode)이 안내된 버전(Build $expectedVersionCode)과 다릅니다. " +
                "잠시 뒤 다시 시도해 주세요."
        }
        if (archiveVersionCode <= currentVersionCode.toLong()) {
            return "다운로드된 APK 버전(Build $archiveVersionCode)이 현재 앱(Build $currentVersionCode)보다 높지 않습니다."
        }
        return null
    }
}
