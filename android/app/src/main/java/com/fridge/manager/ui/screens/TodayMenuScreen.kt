package com.fridge.manager.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AddShoppingCart
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.RestaurantMenu
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.core.network.isSafeExternalWebUrl
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.PriceOption
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.ui.components.DiagnosticErrorBannerCard
import com.fridge.manager.ui.components.FreshSheetDragHandle
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import java.text.NumberFormat
import java.util.Locale

/** AI 메뉴 추천 기능 임시 비활성화 플래그 (재오픈 시 false로 변경) */
private const val AI_MENU_TEMPORARILY_DISABLED = true

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TodayMenuScreen(
    household: HouseholdInfo?,
    activeItemCount: Int,
    recommendations: List<MenuRecommendation>,
    isGenerating: Boolean,
    aiMenuStatus: AiMenuStatus? = null,
    menuGenerationStage: String? = null,
    lastMenuError: DiagnosticEvent? = null,
    onRefresh: () -> Unit = {},
    onDismissError: () -> Unit = {},
    onCopiedMessage: (String) -> Unit = {},
    onGenerate: (
        servings: Int,
        maxCookMinutes: Int?,
        stylePreference: String?,
        prioritizeExpiring: Boolean,
        latitude: Double?,
        longitude: Double?,
        regionOverride: String?,
    ) -> Unit,
    onAddMissingToShopping: (Long, List<MissingIngredient>) -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    var servings by remember { mutableIntStateOf(2) }
    var maxCookMinutes by remember { mutableStateOf<Int?>(30) }
    var stylePreference by remember { mutableStateOf("") }
    var regionInput by remember(household?.regionName) {
        mutableStateOf(household?.regionName.orEmpty())
    }
    var prioritizeExpiring by remember { mutableStateOf(true) }
    var useGps by remember { mutableStateOf(false) }
    var showConditionSheet by remember { mutableStateOf(false) }
    var gpsCoords by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var selectedRecommendationId by remember { mutableStateOf<Long?>(null) }

    // 탭 진입 시 다른 가족 구성원이 받은 오늘 추천 결과 및 일일 잔여 횟수 최신화
    LaunchedEffect(household?.id) {
        if (household?.id != null) {
            onRefresh()
        }
    }

    LaunchedEffect(recommendations.firstOrNull()?.id) {
        val latestId = recommendations.firstOrNull()?.id
        if (latestId != null && (selectedRecommendationId == null || recommendations.none { it.id == selectedRecommendationId })) {
            selectedRecommendationId = latestId
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            useGps = true
            gpsCoords = readLastKnownCoarseLocation(context)
        } else {
            useGps = false
            gpsCoords = null
        }
    }

    val isDailyLimitReached = aiMenuStatus?.isDailyLimitReached == true
    val validRecommendations = remember(recommendations) {
        recommendations.filter { it.status == "SUCCEEDED" && it.menus.isNotEmpty() }
    }
    val currentRecommendation = remember(validRecommendations, selectedRecommendationId) {
        validRecommendations.find { it.id == selectedRecommendationId }
            ?: validRecommendations.firstOrNull()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.CanvasBackground),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Minimal Modern Top Header
        item {
            Column(modifier = Modifier.background(FreshKitchenColors.CanvasBackground)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "오늘 메뉴",
                            style = MaterialTheme.typography.titleLarge,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = "${household?.name ?: "우리집"} · 보유 식재료 ${activeItemCount}개",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }

                    if (AI_MENU_TEMPORARILY_DISABLED) {
                        Surface(
                            shape = FreshKitchenShapes.Pill,
                            color = FreshKitchenColors.SurfaceSubtle,
                        ) {
                            Text(
                                text = "일시 중단",
                                style = MaterialTheme.typography.labelSmall,
                                color = FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    } else {
                        aiMenuStatus?.let { st ->
                            val (chipText, chipBg, chipColor) = when {
                                st.aiMenuMode.equals("stub", ignoreCase = true) -> Triple(
                                    "테스트 모드",
                                    FreshKitchenColors.ExpiringBg,
                                    FreshKitchenColors.ExpiringText,
                                )
                                !st.apiKeyConfigured -> Triple(
                                    "API 키 미설정",
                                    FreshKitchenColors.ExpiredBg,
                                    FreshKitchenColors.ExpiredText,
                                )
                                st.isDailyLimitReached -> Triple(
                                    "오늘 추천 완료",
                                    FreshKitchenColors.SurfaceSubtle,
                                    FreshKitchenColors.TextSecondary,
                                )
                                st.dailyLimit > 0 -> Triple(
                                    "오늘 ${st.remainingToday}/${st.dailyLimit}회",
                                    FreshKitchenColors.SafeBg,
                                    FreshKitchenColors.SafeText,
                                )
                                else -> Triple(
                                    "AI 준비됨",
                                    FreshKitchenColors.SafeBg,
                                    FreshKitchenColors.SafeText,
                                )
                            }
                            Surface(
                                shape = FreshKitchenShapes.Pill,
                                color = chipBg,
                            ) {
                                Text(
                                    text = chipText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = chipColor,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Compact 1-Line Condition Summary + Primary CTA (Form hidden in BottomSheet!)
        item {
            val timeSummary = maxCookMinutes?.let { "${it}분 이내" } ?: "시간 제한 없음"
            val expiringSummary = if (prioritizeExpiring) "임박 우선" else "전체 재료"
            val styleSummary = stylePreference.trim().takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceWhite,
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${servings}인분 · $timeSummary · $expiringSummary$styleSummary",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { showConditionSheet = true },
                            enabled = !AI_MENU_TEMPORARILY_DISABLED && !isDailyLimitReached && !isGenerating,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text(
                                text = "조건 변경",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (AI_MENU_TEMPORARILY_DISABLED || isDailyLimitReached) {
                                    FreshKitchenColors.TextMuted
                                } else {
                                    FreshKitchenColors.PrimaryTealDeep
                                },
                            )
                        }
                    }

                    Button(
                        onClick = {
                            onGenerate(
                                servings,
                                maxCookMinutes,
                                stylePreference,
                                prioritizeExpiring,
                                if (useGps) gpsCoords?.first else null,
                                if (useGps) gpsCoords?.second else null,
                                regionInput,
                            )
                        },
                        enabled = !AI_MENU_TEMPORARILY_DISABLED && !isGenerating && !isDailyLimitReached,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.PrimaryTealDeep,
                            contentColor = FreshKitchenColors.SurfaceWhite,
                            disabledContainerColor = FreshKitchenColors.SurfaceSubtle,
                            disabledContentColor = FreshKitchenColors.TextSecondary,
                        ),
                    ) {
                        if (AI_MENU_TEMPORARILY_DISABLED) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "AI 메뉴 추천 일시 중단",
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else if (isGenerating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = FreshKitchenColors.SurfaceWhite,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(menuGenerationStage ?: "AI가 메뉴와 가격을 조사하는 중...")
                        } else if (isDailyLimitReached) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "오늘 추천 완료 · 내일 0시 초기화",
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "지금 냉장고로 메뉴 추천받기",
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    if (AI_MENU_TEMPORARILY_DISABLED) {
                        Text(
                            text = "AI 메뉴 추천 기능은 현재 점검 중으로 일시 비활성화되어 있습니다.",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    } else if (isDailyLimitReached) {
                        Text(
                            text = "하루 1회 추천 결과는 가족과 함께 공유됩니다.",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                }
            }
        }

        if (lastMenuError != null) {
            item(key = "menu_error_banner") {
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    DiagnosticErrorBannerCard(
                        event = lastMenuError,
                        onRetry = if (!AI_MENU_TEMPORARILY_DISABLED && !isGenerating && !isDailyLimitReached) {
                            {
                                onGenerate(
                                    servings,
                                    maxCookMinutes,
                                    stylePreference,
                                    prioritizeExpiring,
                                    if (useGps) gpsCoords?.first else null,
                                    if (useGps) gpsCoords?.second else null,
                                    regionInput,
                                )
                            }
                        } else {
                            null
                        },
                        onDismiss = onDismissError,
                        onCopied = { onCopiedMessage("AI 오류 진단 정보를 클립보드에 복사했습니다.") },
                    )
                }
            }
        }

        // History selector strip if multiple records exist
        if (validRecommendations.size > 1) {
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "최근 추천 히스토리",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(validRecommendations, key = { it.id }) { rec ->
                            val firstTitle = rec.menus.firstOrNull()?.title ?: "추천 #${rec.id}"
                            FilterChip(
                                selected = rec.id == currentRecommendation?.id,
                                onClick = { selectedRecommendationId = rec.id },
                                label = {
                                    Text(
                                        text = firstTitle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = FreshKitchenColors.PrimarySoft,
                                    selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // Empty state
        if (currentRecommendation == null && !isGenerating) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = FreshKitchenShapes.Card,
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestaurantMenu,
                            contentDescription = null,
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "아직 추천받은 메뉴가 없어요",
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = if (AI_MENU_TEMPORARILY_DISABLED) {
                                "현재 AI 메뉴 추천 기능이 일시 중단되어 있습니다. 준비가 완료되면 다시 이용하실 수 있어요."
                            } else {
                                "위 버튼을 누르면 냉장고 재료를 분석해 레시피 링크와 주변 마트·인터넷 쇼핑 가격을 비교해 드립니다."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
            }
        }

        // Recommendation Metadata Banner
        if (currentRecommendation != null) {
            item {
                val requesterPrefix = currentRecommendation.requestedByNickname
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "${it}님이 받은 추천 · " }
                    ?: ""
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${requesterPrefix}기준 위치: ${currentRecommendation.resolvedRegion}",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = currentRecommendation.modelName,
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }

            items(currentRecommendation.menus, key = { "${currentRecommendation.id}_${it.title}" }) { menu ->
                RecommendedMenuCard(
                    recommendationId = currentRecommendation.id,
                    menu = menu,
                    onOpenUrl = { url ->
                        if (isSafeExternalWebUrl(url)) {
                            runCatching { uriHandler.openUri(url.trim()) }
                        }
                    },
                    onAddMissingToShopping = onAddMissingToShopping,
                )
            }
        }
    }

    if (showConditionSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showConditionSheet = false },
            sheetState = sheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = { FreshSheetDragHandle() },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "추천 조건 설정",
                        style = MaterialTheme.typography.titleMedium,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    FilterChip(
                        selected = useGps,
                        onClick = {
                            if (useGps) {
                                useGps = false
                                gpsCoords = null
                            } else {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) {
                                    useGps = true
                                    gpsCoords = readLastKnownCoarseLocation(context)
                                } else {
                                    permissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                                }
                            }
                        },
                        label = {
                            Text(
                                text = if (useGps) "GPS 사용 중" else "현재 GPS",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.LocationOn,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                            selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
                            selectedLeadingIconColor = FreshKitchenColors.PrimaryTealDeep,
                        ),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "인원수",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 2, 3, 4).forEach { count ->
                            FilterChip(
                                selected = servings == count,
                                onClick = { servings = count },
                                label = { Text("${count}인") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = FreshKitchenColors.TextPrimary,
                                    selectedLabelColor = FreshKitchenColors.SurfaceWhite,
                                    containerColor = FreshKitchenColors.SurfaceMuted,
                                    labelColor = FreshKitchenColors.TextSecondary,
                                ),
                                border = null,
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "조리 시간",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(null to "제한 없음", 15 to "15분", 30 to "30분", 60 to "60분").forEach { (mins, label) ->
                            FilterChip(
                                selected = maxCookMinutes == mins,
                                onClick = { maxCookMinutes = mins },
                                label = { Text(label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = FreshKitchenColors.TextPrimary,
                                    selectedLabelColor = FreshKitchenColors.SurfaceWhite,
                                    containerColor = FreshKitchenColors.SurfaceMuted,
                                    labelColor = FreshKitchenColors.TextSecondary,
                                ),
                                border = null,
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = stylePreference,
                    onValueChange = { stylePreference = it },
                    label = { Text("원하는 스타일 (선택)") },
                    placeholder = { Text("예: 얼큰한 국물, 아이 반찬") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = regionInput,
                    onValueChange = { regionInput = it },
                    label = { Text("주변 마트 기준 동네") },
                    placeholder = { Text("예: 서울 강남구 역삼동") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "임박 재료 우선 활용",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = "유통기한이 가까운 식재료를 먼저 소진해요",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                    Switch(
                        checked = prioritizeExpiring,
                        onCheckedChange = { prioritizeExpiring = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = FreshKitchenColors.SurfaceWhite,
                            checkedTrackColor = FreshKitchenColors.PrimaryTealDeep,
                        ),
                    )
                }

                Button(
                    onClick = { showConditionSheet = false },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.PrimaryTealDeep,
                        contentColor = FreshKitchenColors.SurfaceWhite,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Text("조건 적용하기", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommendedMenuCard(
    recommendationId: Long,
    menu: RecommendedMenu,
    onOpenUrl: (String) -> Unit,
    onAddMissingToShopping: (Long, List<MissingIngredient>) -> Unit,
) {
    val selectedMap = remember(recommendationId, menu.title, menu.missingIngredients) {
        mutableStateMapOf<String, Boolean>().apply {
            menu.missingIngredients.forEach { put(it.name, true) }
        }
    }
    val selectedMissing = menu.missingIngredients.filter { selectedMap[it.name] == true }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Title & meta
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = menu.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
                Text(
                    text = menu.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextSecondary,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (menu.cookMinutes != null) {
                    MetaPill(
                        icon = Icons.Outlined.Schedule,
                        text = "${menu.cookMinutes}분",
                    )
                }
                MetaPill(
                    icon = Icons.Outlined.RestaurantMenu,
                    text = menu.difficulty,
                )
                if (!menu.recipeUrl.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { onOpenUrl(menu.recipeUrl) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        shape = FreshKitchenShapes.Pill,
                        border = BorderStroke(1.dp, FreshKitchenColors.PrimaryTealDeep),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = null,
                            tint = FreshKitchenColors.PrimaryTealDeep,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "${menu.recipeSource} 보기",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.PrimaryTealDeep,
                        )
                    }
                }
            }

            HorizontalDivider(color = FreshKitchenColors.BorderSubtle)

            // Available Fridge Ingredients
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = FreshKitchenColors.PrimaryTealDeep,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "내 냉장고 보유 재료 (${menu.availableIngredients.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = FreshKitchenColors.TextPrimary,
                    )
                }
                if (menu.availableIngredients.isEmpty()) {
                    Text(
                        text = "매칭된 보유 재료가 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        menu.availableIngredients.forEach { ing ->
                            AvailableIngredientChip(ing)
                        }
                    }
                }
            }

            // Missing Ingredients & Price Comparison
            if (menu.missingIngredients.isNotEmpty()) {
                HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "부족한 재료 & 가격 비교 (${menu.missingIngredients.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = FreshKitchenColors.TextPrimary,
                    )

                    // Cost summary banner
                    if (menu.estimatedMissingCostNearbyKrw != null || menu.estimatedMissingCostOnlineKrw != null) {
                        Surface(
                            shape = FreshKitchenShapes.Control,
                            color = FreshKitchenColors.SurfaceSubtle,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "주변 마트 예상: ${formatKrw(menu.estimatedMissingCostNearbyKrw)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                                Text(
                                    text = "인터넷 쇼핑 예상: ${formatKrw(menu.estimatedMissingCostOnlineKrw)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = FreshKitchenColors.PrimaryTealDeep,
                                )
                            }
                        }
                    }

                    menu.missingIngredients.forEach { miss ->
                        MissingIngredientBlock(
                            ingredient = miss,
                            checked = selectedMap[miss.name] == true,
                            onCheckedChange = { checked -> selectedMap[miss.name] = checked },
                            onOpenUrl = onOpenUrl,
                        )
                    }

                    Button(
                        onClick = { onAddMissingToShopping(recommendationId, selectedMissing) },
                        enabled = selectedMissing.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.PrimarySoft,
                            contentColor = FreshKitchenColors.PrimaryTealDeep,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AddShoppingCart,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("선택한 부족 재료 장보기 리스트에 추가 (${selectedMissing.size}개)")
                    }
                }
            }
        }
    }
}

@Composable
private fun MetaPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
) {
    Surface(
        shape = FreshKitchenShapes.Pill,
        color = FreshKitchenColors.SurfaceSubtle,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = FreshKitchenColors.TextSecondary,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun AvailableIngredientChip(ing: AvailableIngredient) {
    val qtyText = if (ing.fridgeQuantity != null && !ing.fridgeUnit.isNullOrBlank()) {
        val formatted = if (ing.fridgeQuantity % 1.0 == 0.0) {
            ing.fridgeQuantity.toInt().toString()
        } else {
            ing.fridgeQuantity.toString()
        }
        "보유 $formatted${ing.fridgeUnit}"
    } else {
        ing.requiredAmount
    }
    val dDayText = ing.daysUntilExpiry?.let { d ->
        when {
            d < 0 -> "만료"
            d == 0 -> "D-Day"
            else -> "D-$d"
        }
    }
    val isUrgent = ing.daysUntilExpiry != null && ing.daysUntilExpiry <= 3

    Surface(
        shape = FreshKitchenShapes.Control,
        color = if (isUrgent) FreshKitchenColors.ExpiringBg else FreshKitchenColors.PrimarySoft,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = ing.name,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (isUrgent) FreshKitchenColors.ExpiringText else FreshKitchenColors.PrimaryTealDeep,
            )
            Text(
                text = qtyText,
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextSecondary,
            )
            if (dDayText != null) {
                Text(
                    text = dDayText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isUrgent) FreshKitchenColors.ExpiringText else FreshKitchenColors.PrimaryTealDeep,
                )
            }
        }
    }
}

@Composable
private fun MissingIngredientBlock(
    ingredient: MissingIngredient,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    Surface(
        shape = FreshKitchenShapes.Control,
        color = FreshKitchenColors.CanvasBackground,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onCheckedChange(!checked) },
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    colors = CheckboxDefaults.colors(
                        checkedColor = FreshKitchenColors.PrimaryTealDeep,
                    ),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ingredient.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    Text(
                        text = "필요량: ${ingredient.requiredAmount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )
                }
            }

            if (ingredient.nearbyMartOptions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Storefront,
                            contentDescription = null,
                            tint = FreshKitchenColors.TextSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "주변 마트 · 편의점",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                    ingredient.nearbyMartOptions.forEach { opt ->
                        PriceOptionRow(option = opt, onOpenUrl = onOpenUrl)
                    }
                }
            }

            if (ingredient.onlineShoppingOptions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.ShoppingBag,
                            contentDescription = null,
                            tint = FreshKitchenColors.PrimaryTealDeep,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "인터넷 쇼핑",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.PrimaryTealDeep,
                        )
                    }
                    ingredient.onlineShoppingOptions.forEach { opt ->
                        PriceOptionRow(option = opt, onOpenUrl = onOpenUrl)
                    }
                }
            }
        }
    }
}

@Composable
private fun PriceOptionRow(
    option: PriceOption,
    onOpenUrl: (String) -> Unit,
) {
    Surface(
        shape = FreshKitchenShapes.Control,
        color = FreshKitchenColors.SurfaceWhite,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (!option.url.isNullOrBlank()) {
                    Modifier.clickable { onOpenUrl(option.url) }
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${option.storeName} · ${option.productName}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = FreshKitchenColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = listOfNotNull(option.distanceOrDelivery, option.note).joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = option.priceDisplay,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.PrimaryTealDeep,
                )
                if (!option.url.isNullOrBlank()) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = "링크 열기",
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

private fun formatKrw(amount: Int?): String {
    if (amount == null) return "-"
    return "${NumberFormat.getNumberInstance(Locale.KOREA).format(amount)}원"
}

@SuppressLint("MissingPermission")
private fun readLastKnownCoarseLocation(context: Context): Pair<Double, Double>? {
    return runCatching {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        for (provider in providers) {
            val loc = manager.getLastKnownLocation(provider)
            if (loc != null) {
                return loc.latitude to loc.longitude
            }
        }
        null
    }.getOrNull()
}
