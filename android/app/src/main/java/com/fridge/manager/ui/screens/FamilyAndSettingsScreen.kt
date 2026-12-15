package com.fridge.manager.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.datastore.NotificationSettings
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.domain.model.ActivityLogItem
import com.fridge.manager.domain.model.FeatureRequestItem
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.MonthlyItemStats
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.domain.notification.NotificationPermissionState
import com.fridge.manager.domain.shopping.LogoutPendingDecision
import com.fridge.manager.ui.components.CategoryManagementBottomSheet
import com.fridge.manager.ui.components.DiagnosticLogBottomSheet
import com.fridge.manager.ui.components.FeatureRequestBottomSheet
import com.fridge.manager.ui.components.NotificationPermissionNotice
import com.fridge.manager.ui.components.rememberNotificationPermissionController
import com.fridge.manager.ui.components.FreshSheetDragHandle
import com.fridge.manager.ui.components.StorageLocationManagementBottomSheet
import com.fridge.manager.ui.components.effectiveCategories
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FamilyAndSettingsScreen(
    nickname: String?,
    householdName: String,
    householdRole: String? = null,
    memberCount: Int? = null,
    monthlyStats: MonthlyItemStats? = null,
    regionName: String?,
    preferredMarts: String?,
    inviteCode: String?,
    activities: List<ActivityLogItem>,
    categories: List<HouseholdCategory>,
    flatLocations: List<StorageLocationNode>,
    activeItems: List<FoodItem>,
    diagnosticLogs: List<DiagnosticEvent>,
    isSendingDiagnosticReport: Boolean = false,
    featureRequests: List<FeatureRequestItem> = emptyList(),
    isSubmittingFeatureRequest: Boolean = false,
    notificationSettings: NotificationSettings,
    onGenerateInvite: () -> Unit,
    onUpdateNotificationSettings: (NotificationSettings) -> Unit,
    onUpdateLocationSettings: (String?, String?) -> Unit,
    onUpdateNickname: (String) -> Unit,
    onUpdateHouseholdName: (String) -> Unit,
    onCreateCategory: (name: String, icon: String?, colorHex: String?) -> Unit,
    onUpdateCategory: (categoryId: Long, name: String?, icon: String?, colorHex: String?) -> Unit,
    onSwapCategoryOrder: (HouseholdCategory, HouseholdCategory) -> Unit,
    onDeleteCategory: (categoryId: Long, moveToCode: String?) -> Unit,
    onCreateLocation: (parentId: Long?, name: String, storageType: String, icon: String?) -> Unit,
    onUpdateLocation: (
        locationId: Long,
        parentId: Long?,
        changeParent: Boolean,
        name: String?,
        storageType: String?,
        icon: String?,
    ) -> Unit,
    onSwapLocationOrder: (StorageLocationNode, StorageLocationNode) -> Unit,
    // Phase 88: 마지막 인자는 `409 LOCATION_NOT_EMPTY` 때 삭제 방식을 다시 고르게 하는 콜백
    onDeleteLocation: (locationId: Long, strategy: String, moveToLocationId: Long?, onNotEmpty: () -> Unit) -> Unit,
    isReorderingLocations: Boolean = false,
    onClearDiagnosticLogs: () -> Unit,
    onSendDiagnosticReport: () -> Unit = {},
    onRefreshFeatureRequests: () -> Unit = {},
    onSubmitFeatureRequest: (category: String, title: String, content: String, onSuccess: () -> Unit) -> Unit =
        { _, _, _, _ -> },
    onDeleteFeatureRequest: (Long) -> Unit = {},
    onCopiedMessage: (String) -> Unit,
    onLogout: () -> Unit,
    // Phase 55: 로그아웃 전 전송하지 못한 장보기 체크 건수 (null 이면 대화상자 없음)
    logoutUnsentPurchaseCount: Int? = null,
    isLoggingOut: Boolean = false,
    onConfirmLogoutDiscardingPending: () -> Unit = {},
    onCancelLogoutWithPending: () -> Unit = {},
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val displayName = nickname?.takeIf { it.isNotBlank() } ?: "사용자"
    val roleLabel = if (householdRole.equals("OWNER", ignoreCase = true)) "방장" else "구성원"

    var showLogoutConfirm by remember { mutableStateOf(false) }
    var showProfileSheet by remember { mutableStateOf(false) }
    var showLocationSheet by remember { mutableStateOf(false) }
    var showCategorySheet by remember { mutableStateOf(false) }
    var showRegionSheet by remember { mutableStateOf(false) }
    var showInviteSheet by remember { mutableStateOf(false) }
    var showNotificationSheet by remember { mutableStateOf(false) }
    var showActivitySheet by remember { mutableStateOf(false) }
    var showDiagnosticSheet by remember { mutableStateOf(false) }
    var showFeatureRequestSheet by remember { mutableStateOf(false) }
    // Phase 52: 알림 권한 상태 (화면 복귀 시 다시 확인)
    val notificationPermission = rememberNotificationPermissionController()
    val notificationPermissionState = notificationPermission.state

    val otherMembers = remember(activities, displayName) {
        activities.map { it.actorNickname }
            .filter { it.isNotBlank() && it != displayName }
            .distinct()
            .take(4)
    }
    val resolvedMemberCount = memberCount ?: (1 + otherMembers.size)
    val effectiveCatCount = remember(categories) { effectiveCategories(categories).size }
    val notificationMeta = remember(notificationSettings, notificationPermissionState) {
        if (!notificationSettings.enabled) {
            "꺼짐"
        } else if (notificationPermissionState != NotificationPermissionState.GRANTED) {
            "권한 필요"
        } else {
            val h = notificationSettings.hour
            val ampm = if (h < 12) "오전" else "오후"
            val hour12 = when {
                h == 0 -> 12
                h > 12 -> h - 12
                else -> h
            }
            "$ampm ${hour12}시 · D-${notificationSettings.alertDays}"
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.CanvasBackground),
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Minimal Header
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "전체",
                    style = MaterialTheme.typography.titleLarge,
                    color = FreshKitchenColors.TextPrimary,
                )
                TextButton(onClick = { showLogoutConfirm = true }, enabled = !isLoggingOut) {
                    if (isLoggingOut) {
                        // 로그아웃 전 보내지 못한 장보기 체크를 전송하는 중
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = FreshKitchenColors.TextMuted,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = if (isLoggingOut) "정리 중" else "로그아웃",
                        style = MaterialTheme.typography.labelLarge,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }
        }

        // 2. Compact Profile & Household Card
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(FreshKitchenShapes.Card)
                    .clickable { showProfileSheet = true },
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceWhite,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(FreshKitchenColors.PrimarySoft),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = displayName.take(1),
                                style = MaterialTheme.typography.titleMedium,
                                color = FreshKitchenColors.Primary,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                                Surface(
                                    shape = FreshKitchenShapes.Pill,
                                    color = FreshKitchenColors.PrimarySoft,
                                ) {
                                    Text(
                                        text = roleLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = FreshKitchenColors.Primary,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Text(
                                text = "$householdName · 가족 ${resolvedMemberCount}명",
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = "프로필 및 냉장고 이름 수정",
                        tint = FreshKitchenColors.NeutralTrack,
                    )
                }
            }
        }

        // 2.5 Monthly Consumption Insight Card (Phase 16)
        monthlyStats?.let { stats ->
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
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${stats.month} 소비 리포트",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                            Surface(
                                shape = FreshKitchenShapes.Pill,
                                color = if (stats.consumptionRatePercent != null && stats.consumptionRatePercent >= 80) {
                                    FreshKitchenColors.SafeBg
                                } else {
                                    FreshKitchenColors.PrimarySoft
                                },
                            ) {
                                Text(
                                    text = stats.consumptionRatePercent?.let { "소비율 ${it}%" } ?: "집계 전",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (stats.consumptionRatePercent != null && stats.consumptionRatePercent >= 80) {
                                        FreshKitchenColors.SafeText
                                    } else {
                                        FreshKitchenColors.Primary
                                    },
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "소비 완료",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FreshKitchenColors.TextMuted,
                                )
                                Text(
                                    text = "${stats.consumedCount}건",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "폐기",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FreshKitchenColors.TextMuted,
                                )
                                Text(
                                    text = "${stats.discardedCount}건",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (stats.discardedCount > 0) {
                                        FreshKitchenColors.ExpiredText
                                    } else {
                                        FreshKitchenColors.TextPrimary
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Group 1: Fridge Management
        item {
            SettingsMenuGroupCard(
                title = "냉장고 및 장보기 관리",
                modifier = Modifier.padding(horizontal = 16.dp),
                rows = listOf(
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Folder,
                        title = "보관 장소 설정",
                        meta = "${flatLocations.size}개 구역",
                        onClick = { showLocationSheet = true },
                    ),
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Category,
                        title = "카테고리 관리",
                        meta = "${effectiveCatCount}개",
                        onClick = { showCategorySheet = true },
                    ),
                    SettingsMenuRowData(
                        icon = Icons.Outlined.LocationOn,
                        title = "동네 · 단골 마트",
                        meta = regionName?.takeIf { it.isNotBlank() } ?: "미설정",
                        onClick = { showRegionSheet = true },
                    ),
                ),
            )
        }

        // 4. Group 2: Family & Notifications
        item {
            SettingsMenuGroupCard(
                title = "가족 및 알림",
                modifier = Modifier.padding(horizontal = 16.dp),
                rows = listOf(
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Key,
                        title = "가족 초대 코드",
                        meta = inviteCode ?: "발급 · 복사",
                        onClick = { showInviteSheet = true },
                    ),
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Notifications,
                        title = "유통기한 알림",
                        meta = notificationMeta,
                        onClick = { showNotificationSheet = true },
                    ),
                    SettingsMenuRowData(
                        icon = Icons.Outlined.History,
                        title = "최근 활동 이력",
                        meta = "${activities.size}건",
                        onClick = { showActivitySheet = true },
                    ),
                ),
            )
        }

        // 5. Group 3: Feedback & Diagnostics
        item {
            SettingsMenuGroupCard(
                title = "지원 및 진단",
                modifier = Modifier.padding(horizontal = 16.dp),
                rows = listOf(
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Lightbulb,
                        title = "기능 제안 · 개발 메모",
                        meta = featureRequests.count { it.status == "OPEN" }.let { openCount ->
                            if (openCount > 0) "접수 ${openCount}건" else "메모 쓰기"
                        },
                        onClick = { showFeatureRequestSheet = true },
                    ),
                    SettingsMenuRowData(
                        icon = Icons.Outlined.BugReport,
                        title = "진단 · 오류 로그",
                        meta = if (diagnosticLogs.isEmpty()) "정상" else "${diagnosticLogs.size}건",
                        onClick = { showDiagnosticSheet = true },
                    ),
                ),
            )
        }
    }

    // --- Sub-Sheets ---

    if (showProfileSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var nicknameInput by remember(displayName) { mutableStateOf(displayName) }
        var householdInput by remember(householdName) { mutableStateOf(householdName) }

        ModalBottomSheet(
            onDismissRequest = { showProfileSheet = false },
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
                Text(
                    text = "내 정보 · 냉장고 이름",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
                OutlinedTextField(
                    value = nicknameInput,
                    onValueChange = { nicknameInput = it },
                    label = { Text("내 닉네임") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = householdInput,
                    onValueChange = { householdInput = it },
                    label = { Text("냉장고(가구) 이름") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        val trimmedNick = nicknameInput.trim()
                        val trimmedHh = householdInput.trim()
                        if (trimmedNick.isNotEmpty() && trimmedNick != displayName) {
                            onUpdateNickname(trimmedNick)
                        }
                        if (trimmedHh.isNotEmpty() && trimmedHh != householdName) {
                            onUpdateHouseholdName(trimmedHh)
                        }
                        showProfileSheet = false
                    },
                    enabled = nicknameInput.trim().isNotEmpty() && householdInput.trim().isNotEmpty(),
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Text("저장하기", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showRegionSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var regionInput by remember(regionName) { mutableStateOf(regionName.orEmpty()) }
        var martsInput by remember(preferredMarts) { mutableStateOf(preferredMarts.orEmpty()) }

        ModalBottomSheet(
            onDismissRequest = { showRegionSheet = false },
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
                Text(
                    text = "동네 · 단골 마트 설정",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
                Text(
                    text = "오늘 메뉴 추천 시 주변 마트·편의점 가격 비교 기준으로 사용됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
                OutlinedTextField(
                    value = regionInput,
                    onValueChange = { regionInput = it },
                    label = { Text("기본 동네") },
                    placeholder = { Text("예: 서울 마포구 망원동") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = martsInput,
                    onValueChange = { martsInput = it },
                    label = { Text("선호 마트 (선택)") },
                    placeholder = { Text("예: 이마트, 쿠팡, 다이소") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onUpdateLocationSettings(
                            regionInput.trim().takeIf { it.isNotEmpty() },
                            martsInput.trim().takeIf { it.isNotEmpty() },
                        )
                        showRegionSheet = false
                    },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Text("저장하기", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showInviteSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showInviteSheet = false },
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
                Text(
                    text = "가족 초대 코드",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
                Text(
                    text = "코드를 가족에게 공유하면 같은 냉장고 재고와 장보기 리스트를 함께 관리할 수 있어요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
                Surface(
                    shape = FreshKitchenShapes.Control,
                    color = FreshKitchenColors.SurfaceMuted,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = inviteCode ?: "발급된 코드 없음",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (inviteCode != null) FreshKitchenColors.TextPrimary else FreshKitchenColors.TextMuted,
                        )
                        if (inviteCode != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(inviteCode))
                                        onCopiedMessage("초대 코드를 복사했습니다.")
                                    },
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("복사")
                                }
                                TextButton(
                                    onClick = {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, "우리집 냉장고 초대 코드: $inviteCode")
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "초대 코드 공유"))
                                    },
                                ) {
                                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("공유")
                                }
                            }
                        }
                    }
                }
                Button(
                    onClick = onGenerateInvite,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (inviteCode == null) "초대 코드 발급하기" else "새 코드 재발급", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showNotificationSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showNotificationSheet = false },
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
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "유통기한 임박 알림",
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = "임박한 식재료를 매일 지정한 시각에 알려드려요",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                    Switch(
                        checked = notificationSettings.enabled,
                        onCheckedChange = {
                            onUpdateNotificationSettings(notificationSettings.copy(enabled = it))
                            // Phase 52: 켤 때 권한이 없으면 바로 요청
                            if (it) notificationPermission.requestIfRequestable()
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = FreshKitchenColors.Primary,
                        ),
                    )
                }

                if (notificationSettings.enabled) {
                    NotificationPermissionNotice(
                        state = notificationPermissionState,
                        onAction = notificationPermission::resolve,
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "알림 기준일",
                            style = MaterialTheme.typography.labelMedium,
                            color = FreshKitchenColors.TextMuted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1, 3, 5, 7).forEach { days ->
                                FilterChip(
                                    selected = notificationSettings.alertDays == days,
                                    onClick = {
                                        onUpdateNotificationSettings(notificationSettings.copy(alertDays = days))
                                    },
                                    label = { Text("D-$days") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = FreshKitchenColors.TextPrimary,
                                        selectedLabelColor = Color.White,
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
                            text = "알림 시각",
                            style = MaterialTheme.typography.labelMedium,
                            color = FreshKitchenColors.TextMuted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(8 to "오전 8시", 9 to "오전 9시", 12 to "정오", 18 to "오후 6시").forEach { (hour, label) ->
                                FilterChip(
                                    selected = notificationSettings.hour == hour,
                                    onClick = {
                                        onUpdateNotificationSettings(
                                            notificationSettings.copy(hour = hour, minute = 0),
                                        )
                                    },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = FreshKitchenColors.TextPrimary,
                                        selectedLabelColor = Color.White,
                                        containerColor = FreshKitchenColors.SurfaceMuted,
                                        labelColor = FreshKitchenColors.TextSecondary,
                                    ),
                                    border = null,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "만료된 품목도 알림에 포함",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                            Text(
                                text = "이미 기한이 지난 식재료도 함께 안내해요",
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                        }
                        Switch(
                            checked = notificationSettings.includeExpired,
                            onCheckedChange = {
                                onUpdateNotificationSettings(notificationSettings.copy(includeExpired = it))
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = FreshKitchenColors.Primary,
                            ),
                        )
                    }
                }

                OutlinedButton(
                    onClick = { showNotificationSheet = false },
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("닫기", color = FreshKitchenColors.TextSecondary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showActivitySheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showActivitySheet = false },
            sheetState = sheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = { FreshSheetDragHandle() },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "최근 활동 이력",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
                if (activities.isEmpty()) {
                    Text(
                        text = "아직 기록된 활동 이력이 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(activities.take(30)) { _, log ->
                            ActivityCompactRow(log = log)
                        }
                    }
                }
            }
        }
    }

    if (showCategorySheet) {
        CategoryManagementBottomSheet(
            categories = categories,
            onDismiss = { showCategorySheet = false },
            onCreateCategory = onCreateCategory,
            onUpdateCategory = onUpdateCategory,
            onSwapOrder = onSwapCategoryOrder,
            onDeleteCategory = onDeleteCategory,
        )
    }

    if (showLocationSheet) {
        StorageLocationManagementBottomSheet(
            flatLocations = flatLocations,
            activeItems = activeItems,
            onDismiss = { showLocationSheet = false },
            onCreateLocation = onCreateLocation,
            onUpdateLocation = onUpdateLocation,
            onSwapLocationOrder = onSwapLocationOrder,
            onDeleteLocation = onDeleteLocation,
            isReordering = isReorderingLocations,
        )
    }

    if (showFeatureRequestSheet) {
        FeatureRequestBottomSheet(
            items = featureRequests,
            isSubmitting = isSubmittingFeatureRequest,
            onRefresh = onRefreshFeatureRequests,
            onSubmit = onSubmitFeatureRequest,
            onDelete = onDeleteFeatureRequest,
            onDismiss = { showFeatureRequestSheet = false },
        )
    }

    if (showDiagnosticSheet) {
        DiagnosticLogBottomSheet(
            events = diagnosticLogs,
            isSending = isSendingDiagnosticReport,
            onSendToServer = onSendDiagnosticReport,
            onClear = onClearDiagnosticLogs,
            onCopied = { onCopiedMessage("진단 로그를 클립보드에 복사했습니다.") },
            onDismiss = { showDiagnosticSheet = false },
        )
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = {
                Text(
                    text = "로그아웃",
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
            },
            text = {
                Text(
                    text = "현재 기기에서 로그아웃하고 로컬 캐시를 초기화할까요?",
                    color = FreshKitchenColors.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutConfirm = false
                        onLogout()
                    },
                ) {
                    Text("로그아웃", color = FreshKitchenColors.ExpiredText, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirm = false }) {
                    Text("취소", color = FreshKitchenColors.TextMuted)
                }
            },
        )
    }

    LogoutPendingDialogHost(
        unsentCount = logoutUnsentPurchaseCount,
        onConfirm = onConfirmLogoutDiscardingPending,
        onCancel = onCancelLogoutWithPending,
    )
}

@Composable
private fun LogoutPendingDialogHost(
    unsentCount: Int?,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    if (unsentCount == null) return
    // Phase 55: 기존 로그아웃 확인 대화상자와 같은 모양(AlertDialog + FreshKitchenColors)
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = FreshKitchenColors.SurfaceWhite,
        title = {
            Text(
                text = "로그아웃",
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
            )
        },
        text = {
            Text(
                text = LogoutPendingDecision.discardMessage(unsentCount),
                color = FreshKitchenColors.TextSecondary,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("로그아웃", color = FreshKitchenColors.ExpiredText, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("취소", color = FreshKitchenColors.TextMuted)
            }
        },
    )
}

private data class SettingsMenuRowData(
    val icon: ImageVector,
    val title: String,
    val meta: String? = null,
    val onClick: () -> Unit,
)

@Composable
private fun SettingsMenuGroupCard(
    title: String,
    rows: List<SettingsMenuRowData>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        // Phase 42: 묶음 의미를 알 수 있도록 카드 위에 작은 제목 표시
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = FreshKitchenColors.TextMuted,
            modifier = Modifier
                .padding(start = 4.dp, bottom = 8.dp)
                .semantics { heading() },
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = FreshKitchenShapes.Card,
            color = FreshKitchenColors.SurfaceWhite,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                rows.forEachIndexed { index, row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = row.onClick)
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = row.icon,
                                contentDescription = null,
                                tint = FreshKitchenColors.TextSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = row.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = FreshKitchenColors.TextPrimary,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (!row.meta.isNullOrBlank()) {
                                Text(
                                    text = row.meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FreshKitchenColors.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.Outlined.ChevronRight,
                                contentDescription = null,
                                tint = FreshKitchenColors.NeutralTrack,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (index < rows.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            thickness = 0.5.dp,
                            color = FreshKitchenColors.CanvasBackground,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityCompactRow(log: ActivityLogItem) {
    val (badgeLabel, badgeBg, badgeText) = when (log.actionType.uppercase()) {
        "CREATED" -> Triple("등록", FreshKitchenColors.PrimarySoft, FreshKitchenColors.Primary)
        "UPDATED" -> Triple("수정", FreshKitchenColors.PrimarySoft, FreshKitchenColors.Primary)
        "CONSUMED" -> Triple("소비", FreshKitchenColors.SafeBg, FreshKitchenColors.SafeText)
        "PURCHASED" -> Triple("구매", FreshKitchenColors.SafeBg, FreshKitchenColors.SafeText)
        "UNPURCHASED" -> Triple("구매취소", FreshKitchenColors.NoneBg, FreshKitchenColors.NoneText)
        "CLEARED" -> Triple("정리", FreshKitchenColors.NoneBg, FreshKitchenColors.NoneText)
        "DISCARDED", "DELETED" -> Triple("삭제", FreshKitchenColors.ExpiredBg, FreshKitchenColors.ExpiredText)
        "MOVED" -> Triple("이동", FreshKitchenColors.ExpiringBg, FreshKitchenColors.ExpiringText)
        "JOINED" -> Triple("참여", FreshKitchenColors.PrimarySoft, FreshKitchenColors.Primary)
        // Phase 59: 서버가 기록하는 탈퇴·소유자 넘기기 이력 (원문 코드가 그대로 보이지 않게)
        "LEFT" -> Triple("나감", FreshKitchenColors.NoneBg, FreshKitchenColors.NoneText)
        "OWNER_TRANSFERRED" -> Triple("소유자 변경", FreshKitchenColors.ExpiringBg, FreshKitchenColors.ExpiringText)
        // Phase 36: 품목 묶음 이력
        "LOT_ADDED" -> Triple("묶음 추가", FreshKitchenColors.PrimarySoft, FreshKitchenColors.Primary)
        "LOT_UPDATED" -> Triple("묶음 수정", FreshKitchenColors.PrimarySoft, FreshKitchenColors.Primary)
        "LOT_OPENED" -> Triple("개봉", FreshKitchenColors.ExpiringBg, FreshKitchenColors.ExpiringText)
        "LOT_DISCARDED" -> Triple("묶음 폐기", FreshKitchenColors.ExpiredBg, FreshKitchenColors.ExpiredText)
        else -> Triple(log.actionType, FreshKitchenColors.NoneBg, FreshKitchenColors.NoneText)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = FreshKitchenColors.SurfaceSubtle,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = FreshKitchenShapes.Pill,
                color = badgeBg,
            ) {
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeText,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Text(
                text = "${log.actorNickname} · ${log.summaryName ?: "${log.entityType} ${log.actionType}"}",
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = log.createdAt.take(10),
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextMuted,
            )
        }
    }
}
