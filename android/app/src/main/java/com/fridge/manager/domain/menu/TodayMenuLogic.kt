package com.fridge.manager.domain.menu

import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.AiQuotaBucket
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.PriceOption
import com.fridge.manager.domain.model.RecommendedMenu
import java.net.URI
import java.text.NumberFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Phase 23 — AI 오늘의 메뉴 추천 고도화 순수 로직 모음.
 *
 * Android 프레임워크 의존 없이 JVM 단위 테스트가 가능하도록 분리합니다.
 * - 식재료 선택(`selected_item_ids`) 정규화 및 바텀시트 필터/정렬
 * - 유튜브 영상 ID 추출·검증, 썸네일/임베드 URL 및 인앱 플레이어 도메인 허용 목록
 * - `NO_FRIDGE_ONLY_MENU_FOUND` 등 Phase 23 오류 코드 판별
 */
object TodayMenuLogic {

    /** 서버 `selected_item_ids` 최대 허용 개수 (API 스펙과 동일). */
    const val MAX_SELECTED_ITEMS = 30

    const val ERROR_NO_FRIDGE_ONLY_MENU_FOUND = "NO_FRIDGE_ONLY_MENU_FOUND"
    const val ERROR_INVALID_SELECTED_ITEMS = "INVALID_SELECTED_ITEMS"
    const val ERROR_EMPTY_FRIDGE_INVENTORY = "EMPTY_FRIDGE_INVENTORY"

    /** 필터 칩 "전체"를 나타내는 카테고리 키. */
    const val ALL_CATEGORY = "__ALL__"

    private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    /** 유튜브 원본 링크로 허용되는 호스트 (서버 허용 목록과 동일). */
    private val YOUTUBE_LINK_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "youtu.be",
    )

    /**
     * 인앱 유튜브 플레이어 WebView에서 로드를 허용하는 도메인 (하위 도메인 포함).
     * 그 외 모든 요청은 차단합니다.
     */
    val YOUTUBE_PLAYER_ALLOWED_DOMAINS: List<String> = listOf(
        "youtube-nocookie.com",
        "youtube.com",
        "youtu.be",
        "googlevideo.com",
        "ytimg.com",
        "ggpht.com",
        "gstatic.com",
        "googleapis.com",
        "google.com",
    )

    // ---------------------------------------------------------------------
    // 식재료 선택 (selected_item_ids)
    // ---------------------------------------------------------------------

    /**
     * 요청 전 선택 ID를 정규화합니다: 양의 정수만, 중복 제거(선택 순서 유지),
     * 현재 `ACTIVE` 보유 품목에 존재하는 ID만, 최대 [MAX_SELECTED_ITEMS]개.
     */
    fun sanitizeSelectedItemIds(
        selectedIds: Collection<Long>,
        activeItems: List<FoodItem>,
    ): List<Long> {
        val activeIds = activeItems
            .asSequence()
            .filter { it.status.equals("ACTIVE", ignoreCase = true) }
            .map { it.id }
            .toHashSet()
        return selectedIds
            .asSequence()
            .filter { it > 0 && it in activeIds }
            .distinct()
            .take(MAX_SELECTED_ITEMS)
            .toList()
    }

    /** 유통기한 D-Day 임박순 정렬 (기한 없음은 맨 뒤, 동률 시 이름순). */
    fun sortByExpiryUrgency(items: List<FoodItem>): List<FoodItem> {
        return items.sortedWith(
            compareBy<FoodItem>({ it.dDay == null }, { it.dDay ?: Int.MAX_VALUE }, { it.name }, { it.id }),
        )
    }

    /** 바텀시트 목록: 이름 검색 + 카테고리 필터 + 임박순 정렬. */
    fun filterPickerItems(
        activeItems: List<FoodItem>,
        query: String,
        categoryCode: String = ALL_CATEGORY,
    ): List<FoodItem> {
        val q = query.trim().lowercase(Locale.ROOT)
        val filtered = activeItems.filter { item ->
            item.status.equals("ACTIVE", ignoreCase = true) &&
                (categoryCode == ALL_CATEGORY || item.category.equals(categoryCode, ignoreCase = true)) &&
                (q.isEmpty() || item.name.lowercase(Locale.ROOT).contains(q))
        }
        return sortByExpiryUrgency(filtered)
    }

    /** 바텀시트 카테고리 칩 항목. */
    data class PickerCategory(val code: String, val label: String, val count: Int)

    /**
     * 가구의 동적 카테고리 중 현재 보유 품목이 1개 이상인 카테고리만 정렬 순서대로 반환합니다.
     * 가구 카테고리 목록에 없는 코드는 코드 문자열을 라벨로 사용해 뒤에 붙입니다.
     */
    fun pickerCategories(
        activeItems: List<FoodItem>,
        categories: List<HouseholdCategory>,
    ): List<PickerCategory> {
        val counts = activeItems
            .filter { it.status.equals("ACTIVE", ignoreCase = true) }
            .groupingBy { it.category.uppercase(Locale.ROOT) }
            .eachCount()
        val known = categories
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))
            .filter { (counts[it.code.uppercase(Locale.ROOT)] ?: 0) > 0 }
            .map { PickerCategory(it.code, it.name, counts.getValue(it.code.uppercase(Locale.ROOT))) }
        val knownCodes = known.map { it.code.uppercase(Locale.ROOT) }.toSet()
        val unknown = counts
            .filterKeys { it !in knownCodes }
            .toSortedMap()
            .map { (code, count) -> PickerCategory(code, code, count) }
        return known + unknown
    }

    /** 선택 ID를 화면 칩 표시용 품목으로 변환합니다 (선택 순서 유지, 사라진 품목 제외). */
    fun resolveSelectedItems(selectedIds: List<Long>, activeItems: List<FoodItem>): List<FoodItem> {
        val byId = activeItems.associateBy { it.id }
        return selectedIds.mapNotNull { byId[it] }
    }

    /** 바텀시트 체크 토글: 최대 개수 초과 시 추가하지 않습니다. */
    fun toggleSelection(current: List<Long>, itemId: Long): List<Long> {
        return when {
            itemId in current -> current - itemId
            current.size >= MAX_SELECTED_ITEMS -> current
            else -> current + itemId
        }
    }

    // ---------------------------------------------------------------------
    // 유튜브 영상
    // ---------------------------------------------------------------------

    fun isValidYoutubeVideoId(videoId: String?): Boolean =
        videoId != null && YOUTUBE_VIDEO_ID_REGEX.matches(videoId)

    /** 허용된 유튜브 호스트의 https/http 링크인지 확인합니다. */
    fun isAllowedYoutubeUrl(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host in YOUTUBE_LINK_HOSTS
    }

    /**
     * `watch?v=`, `youtu.be/`, `shorts/`, `embed/` 형식에서 11자리 영상 ID를 추출합니다.
     * 허용 호스트가 아니거나 형식이 맞지 않으면 null.
     */
    fun extractYoutubeVideoId(url: String?): String? {
        if (!isAllowedYoutubeUrl(url)) return null
        val uri = parseUri(url) ?: return null
        val host = uri.host.lowercase(Locale.ROOT)
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val candidate = if (host == "youtu.be") {
            segments.firstOrNull()
        } else {
            when (segments.firstOrNull()) {
                "watch" -> uri.rawQuery.orEmpty()
                    .split('&')
                    .firstOrNull { it.startsWith("v=") }
                    ?.removePrefix("v=")
                "shorts", "embed", "live" -> segments.getOrNull(1)
                else -> null
            }
        }
        return candidate?.takeIf { isValidYoutubeVideoId(it) }
    }

    /** 서버 응답 우선, 없으면 `youtube_url`에서 결정론적으로 추출한 유효 영상 ID. */
    fun resolveYoutubeVideoId(videoId: String?, youtubeUrl: String?): String? {
        return videoId?.trim()?.takeIf { isValidYoutubeVideoId(it) }
            ?: extractYoutubeVideoId(youtubeUrl)
    }

    fun youtubeThumbnailUrl(videoId: String): String {
        require(isValidYoutubeVideoId(videoId)) { "invalid youtube video id" }
        return "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
    }

    fun youtubeEmbedUrl(videoId: String): String {
        require(isValidYoutubeVideoId(videoId)) { "invalid youtube video id" }
        return "https://www.youtube-nocookie.com/embed/$videoId?autoplay=1&rel=0&playsinline=1"
    }

    fun youtubeWatchUrl(videoId: String): String {
        require(isValidYoutubeVideoId(videoId)) { "invalid youtube video id" }
        return "https://www.youtube.com/watch?v=$videoId"
    }

    /** 인앱 플레이어 WebView 요청 허용 여부 (https + 허용 도메인/하위 도메인). */
    fun isAllowedPlayerUrl(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return YOUTUBE_PLAYER_ALLOWED_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    // ---------------------------------------------------------------------
    // 진행 상태 / 오류
    // ---------------------------------------------------------------------

    fun isNoFridgeOnlyMenuFound(errorCode: String?): Boolean =
        errorCode == ERROR_NO_FRIDGE_ONLY_MENU_FOUND

    /** 경과 시간 표시 (예: `8초 경과`, `1분 5초 경과`). */
    fun formatElapsed(elapsedSeconds: Long): String {
        val safe = elapsedSeconds.coerceAtLeast(0)
        return if (safe < 60) "${safe}초 경과" else "${safe / 60}분 ${safe % 60}초 경과"
    }

    private fun parseUri(url: String?): URI? {
        val trimmed = url?.trim()
        if (trimmed.isNullOrEmpty()) return null
        return runCatching { URI(trimmed) }.getOrNull()?.takeIf { it.host != null }
    }

    // ---------------------------------------------------------------------
    // Phase 41: 화면 단순화용 요약 문구
    // ---------------------------------------------------------------------

    /** 조건 카드 요약 줄: `2인분 · 30분 이내 · 임박 재료 우선 · 주재료 3개 · 냉장고 재료만`. */
    fun conditionSummary(
        servings: Int,
        maxCookMinutes: Int?,
        prioritizeExpiring: Boolean,
        stylePreference: String?,
        selectedCount: Int,
        fridgeOnly: Boolean,
        // Phase 226: 이번만 뺄 재료 개수 — 1개 이상이면 끝에 `N개 빼고`
        excludeCount: Int = 0,
    ): String = listOfNotNull(
        "${servings}인분",
        maxCookMinutes?.let { "${it}분 이내" } ?: "시간 제한 없음",
        "임박 재료 우선".takeIf { prioritizeExpiring },
        "주재료 ${selectedCount}개".takeIf { selectedCount > 0 },
        "냉장고 재료만".takeIf { fridgeOnly },
        stylePreference?.trim()?.takeIf { it.isNotEmpty() },
        "${excludeCount}개 빼고".takeIf { excludeCount > 0 },
    ).joinToString(" · ")

    /**
     * `최근 추천` 칩 글자(KST): 오늘 `오늘 오후 6:20`, 어제 `어제 오후 7:05`, 그 이전 `12월 12일`.
     * 시각을 해석할 수 없으면 null (화면에서 첫 메뉴 이름으로 대체).
     */
    fun recommendationTimeLabel(createdAtIso: String?, now: Instant = Instant.now()): String? {
        val created = AiUsageLogic.parseInstant(createdAtIso)?.atZone(AiUsageLogic.KST) ?: return null
        val today = now.atZone(AiUsageLogic.KST).toLocalDate()
        val time = created.format(DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN))
        return when (ChronoUnit.DAYS.between(created.toLocalDate(), today)) {
            0L -> "오늘 $time"
            1L -> "어제 $time"
            else -> created.format(DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN))
        }
    }

    /** 접힌 메뉴 카드 요약. [noShoppingNeeded]이면 `부족 N개` 대신 `장보기 불필요` 배지를 붙입니다. */
    data class MenuCardSummary(val text: String, val noShoppingNeeded: Boolean)

    /**
     * 접힌 메뉴 카드 요약 줄: `25분 · 보유 재료 6개 · 부족 2개`.
     * Phase 153: [cookTimeText] 로 조리 시간 문구를 바꿀 수 있다(요청 조건보다 길면 `40분(조건보다 김)`).
     */
    fun menuCardSummary(
        menu: RecommendedMenu,
        fridgeOnly: Boolean,
        cookTimeText: String? = menu.cookMinutes?.let { "${it}분" },
        // Phase 253: 실제 요리 목록에서 대신 만든 메뉴는 양념·부재료를 적지 않아 `장보기 불필요`라고 하지 않는다
        catalogFallback: Boolean = false,
    ): MenuCardSummary {
        val noShopping = fridgeOnly || menu.missingIngredients.isEmpty()
        val text = listOfNotNull(
            cookTimeText,
            "보유 재료 ${menu.availableIngredients.size}개",
            "부족 ${menu.missingIngredients.size}개".takeIf { !noShopping },
        ).joinToString(" · ")
        return MenuCardSummary(text, noShopping && !catalogFallback)
    }

    /** 부족 재료의 가장 싼 구매처 (주변 마트 + 인터넷 쇼핑 중 가격이 있는 것, 동률이면 주변 마트 우선). */
    fun cheapestPriceOption(ingredient: MissingIngredient): PriceOption? =
        (ingredient.nearbyMartOptions + ingredient.onlineShoppingOptions)
            .filter { (it.priceKrw ?: 0) > 0 }
            .minByOrNull { it.priceKrw ?: Int.MAX_VALUE }

    /** 부족 재료 행 오른쪽 최저가 문구: `이마트 3,980원`. 가격 정보가 없으면 null. */
    fun cheapestPriceLabel(ingredient: MissingIngredient): String? {
        val option = cheapestPriceOption(ingredient) ?: return null
        val price = formatKrw(option.priceKrw ?: return null)
        return listOf(option.storeName.trim(), price).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** 부족 재료 예상 금액: 주변 마트와 인터넷 쇼핑 예상 중 낮은 쪽. 둘 다 없으면 null. */
    fun estimatedMissingCost(menu: RecommendedMenu): Int? =
        listOfNotNull(menu.estimatedMissingCostNearbyKrw, menu.estimatedMissingCostOnlineKrw)
            .filter { it > 0 }
            .minOrNull()

    fun formatKrw(amount: Int): String =
        "${NumberFormat.getNumberInstance(Locale.KOREA).format(amount)}원"

    /** 잔여 적음(`LOW`) 버킷이 있으면 조건 카드 아래에 한 줄 안내를 보여 줍니다. */
    fun hasLowQuota(quotas: List<AiQuotaBucket>): Boolean =
        quotas.any { AiUsageLogic.resolveStatus(it) == AiQuotaStatus.LOW }

    /** 펼칠 메뉴 전환: 같은 카드를 다시 누르면 접고(null), 다른 카드를 누르면 그것만 펼칩니다. */
    fun toggleExpandedMenu(current: Int?, tapped: Int): Int? = if (current == tapped) null else tapped
}
