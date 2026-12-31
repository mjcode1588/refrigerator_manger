package com.fridge.manager.ui.screens

import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import com.fridge.manager.ui.main.ActivityHistory
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.NoMeals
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.clipboard.copySensitiveText
import com.fridge.manager.ui.main.LocationSettingsChanges
import com.fridge.manager.ui.main.NotificationHourOptions
import com.fridge.manager.ui.main.SensitiveClipPolicy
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
import com.fridge.manager.ui.main.RegisterInputRules
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.main.ActivityActionLabel
import com.fridge.manager.ui.main.ActivityRowText
import com.fridge.manager.ui.main.ActivityBadgeTone
import com.fridge.manager.ui.main.ActivityLogDate
import com.fridge.manager.ui.main.ActivityUndoEligibility
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.HouseholdRolePolicy
import com.fridge.manager.ui.main.HouseholdMemberRules
import com.fridge.manager.ui.main.PasswordChangeRules
import com.fridge.manager.ui.main.PasswordChangeState
import com.fridge.manager.ui.components.PasswordChangeBottomSheet
import com.fridge.manager.ui.main.InviteCodeDisplay
import com.fridge.manager.ui.main.InviteCodeInfo
import com.fridge.manager.ui.main.ProfileSaveRequest
import com.fridge.manager.ui.main.SettingsCountLabels
import com.fridge.manager.ui.theme.FreshKitchenShapes
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.YearMonth
import com.fridge.manager.ui.main.PastMonthStatsState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FamilyAndSettingsScreen(
    nickname: String?,
    householdName: String,
    householdRole: String? = null,
    memberCount: Int? = null,
    monthlyStats: MonthlyItemStats? = null,
    // Phase 155: 지난 달 리포트(고른 달 바꾸면 [onLoadPastMonthStats] 로 받음). 가구가 바뀌면 이번 달로 돌아간다
    householdId: Long? = null,
    pastMonthStats: PastMonthStatsState = PastMonthStatsState.Idle,
    onLoadPastMonthStats: (month: YearMonth, force: Boolean) -> Unit = { _, _ -> },
    regionName: String?,
    preferredMarts: String?,
    // Phase 93: 만료 시각·사용 횟수 포함. 만료되었으면 화면에서 지운다
    inviteCode: InviteCodeInfo?,
    activities: List<ActivityLogItem>,
    // Phase 209: 활동 이력 `더 보기` — 지금까지 본 기록(비어 있으면 [activities]), 더 있는지, 불러오는 중인지
    activityHistory: List<ActivityLogItem> = emptyList(),
    canLoadMoreActivities: Boolean = false,
    isLoadingMoreActivities: Boolean = false,
    onLoadMoreActivities: () -> Unit = {},
    activityLoadMoreError: String? = null,
    categories: List<HouseholdCategory>,
    flatLocations: List<StorageLocationNode>,
    activeItems: List<FoodItem>,
    diagnosticLogs: List<DiagnosticEvent>,
    isSendingDiagnosticReport: Boolean = false,
    featureRequests: List<FeatureRequestItem> = emptyList(),
    isSubmittingFeatureRequest: Boolean = false,
    // Phase 114: 삭제 요청 중인 의견 메모 id
    deletingFeatureRequestIds: Set<Long> = emptySet(),
    notificationSettings: NotificationSettings,
    onGenerateInvite: () -> Unit,
    // Phase 93: 발급 중(버튼 비활성·연타 방지)
    isGeneratingInvite: Boolean = false,
    // Phase 93: 지금 저장된 값을 바꾸는 변환(연속 변경이 서로 덮어쓰지 않게)
    onUpdateNotificationSettings: ((NotificationSettings) -> NotificationSettings) -> Unit,
    // Phase 93: 마지막 인자는 결과 콜백(성공 `null`, 실패 문구) — 성공했을 때만 시트를 닫는다
    // Phase 136: 지역·마트는 `null` = 그대로, `""` = 지움(바뀐 칸만 보냄)
    onUpdateLocationSettings: (String?, String?, (String?) -> Unit) -> Unit,
    // Phase 93: 바꾸지 않는 값은 `null`. 결과 콜백(성공 `null`, 실패 문구)으로 성공했을 때만 시트를 닫는다
    onUpdateProfile: (nickname: String?, householdName: String?, onResult: (String?) -> Unit) -> Unit,
    // Phase 114: 성공했을 때만 창을 닫는다. Phase 116: 결과는 콜백 대신 뷰모델의 저장 상태([saveState])로 받는다
    onCreateCategory: (name: String, icon: String?, colorHex: String?) -> Unit,
    onUpdateCategory: (
        categoryId: Long,
        name: String?,
        icon: String?,
        colorHex: String?,
    ) -> Unit,
    onSwapCategoryOrder: (HouseholdCategory, HouseholdCategory) -> Unit,
    onDeleteCategory: (categoryId: Long, moveToCode: String?) -> Unit,
    onCreateLocation: (
        parentId: Long?,
        name: String,
        storageType: String,
        icon: String?,
    ) -> Unit,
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
    // Phase 116: 저장 진행 중 표시·결과(회전 뒤에도 저장 버튼을 막고 결과로 창을 닫음)
    saveState: SaveRequestUiState = SaveRequestUiState.Empty,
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
    // Phase 149: `못 먹는 재료` 하위 화면 열기와 지금 저장된 개수(모르면 null)
    avoidIngredientCount: Int? = null,
    onOpenAvoidIngredients: () -> Unit = {},
    // Phase 156: `가족 구성원` 하위 화면 열기, 그 화면의 `초대 코드 만들기`가 요청한 초대 시트 열기
    onOpenMembers: () -> Unit = {},
    inviteSheetRequested: Boolean = false,
    onInviteSheetRequestConsumed: () -> Unit = {},
    // Phase 156: 비밀번호 바꾸기 시트(입력은 뷰모델 메모리 — 저장 상태에 넣지 않음)
    passwordChange: PasswordChangeState = PasswordChangeState(),
    onOpenPasswordChange: () -> Unit = {},
    onPasswordDraftChange: (current: String?, newPassword: String?, confirm: String?) -> Unit = { _, _, _ -> },
    onSubmitPasswordChange: () -> Unit = {},
    onClosePasswordChange: () -> Unit = {},
    // Phase 158: 활동 기록 줄 `되돌리기`(409 로 숨긴 기록 id)
    hiddenUndoActivityIds: Set<Long> = emptySet(),
    onUndoActivity: (ActivityLogItem) -> Unit = {},
) {
    val context = LocalContext.current
    val displayName = nickname?.takeIf { it.isNotBlank() } ?: "사용자"
    val isOwner = HouseholdRolePolicy.isOwner(householdRole)
    val roleLabel = if (isOwner) "방장" else "구성원"

    // Phase 93: 회전·다크 모드 전환·다른 앱 다녀오기에도 열린 시트를 유지한다
    var showLogoutConfirm by rememberSaveable { mutableStateOf(false) }
    // Phase 155: 월간 리포트에서 고른 달(`YYYY-MM`, null = 이번 달). 회전에도 남고 가구가 바뀌면 이번 달로
    var selectedStatsMonth by rememberSaveable(householdId) { mutableStateOf<String?>(null) }
    var showProfileSheet by rememberSaveable { mutableStateOf(false) }
    var showLocationSheet by rememberSaveable { mutableStateOf(false) }
    var showCategorySheet by rememberSaveable { mutableStateOf(false) }
    var showRegionSheet by rememberSaveable { mutableStateOf(false) }
    var showInviteSheet by rememberSaveable { mutableStateOf(false) }
    var showNotificationSheet by rememberSaveable { mutableStateOf(false) }
    var showActivitySheet by rememberSaveable { mutableStateOf(false) }
    var showDiagnosticSheet by rememberSaveable { mutableStateOf(false) }
    var showFeatureRequestSheet by rememberSaveable { mutableStateOf(false) }
    // Phase 156: 구성원 화면의 `초대 코드 만들기` → 기존 초대 시트
    LaunchedEffect(inviteSheetRequested) {
        if (inviteSheetRequested) {
            showInviteSheet = true
            onInviteSheetRequestConsumed()
        }
    }

    // Phase 93: 초대 코드 만료 확인용 현재 시각(30초마다 갱신). 만료된 코드는 보여 주지 않는다
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(inviteCode) {
        while (inviteCode != null) {
            nowMs = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    val visibleInvite = InviteCodeDisplay.visible(inviteCode, Instant.ofEpochMilli(nowMs))
    // Phase 52: 알림 권한 상태 (화면 복귀 시 다시 확인)
    val notificationPermission = rememberNotificationPermissionController()
    val notificationPermissionState = notificationPermission.state

    // Phase 114: 구성원 수를 모르면 최근 활동 작성자 수로 짐작하지 않는다(나간 구성원까지 셈) — `가족 –명`
    val memberCountLabel = SettingsCountLabels.memberCount(memberCount)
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
                                text = "$householdName · $memberCountLabel",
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

        // 2.5 Monthly Consumption Insight Card (Phase 16). Phase 155: `◀ 지난 달 · 다음 달 ▶`
        monthlyStats?.let { stats ->
            item {
                MonthlyReportCard(
                    currentStats = stats,
                    selectedMonthText = selectedStatsMonth,
                    onSelectMonth = { selectedStatsMonth = it },
                    householdId = householdId,
                    pastMonthStats = pastMonthStats,
                    onLoadPastMonthStats = onLoadPastMonthStats,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                )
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

        // Phase 149: AI 메뉴 추천 — 못 먹는 재료(하위 화면)
        item {
            SettingsMenuGroupCard(
                title = "AI 메뉴 추천",
                modifier = Modifier.padding(horizontal = 16.dp),
                rows = listOf(
                    SettingsMenuRowData(
                        icon = Icons.Outlined.NoMeals,
                        title = "못 먹는 재료",
                        meta = when {
                            avoidIngredientCount == null -> null
                            avoidIngredientCount > 0 -> "${avoidIngredientCount}개"
                            else -> "미설정"
                        },
                        onClick = onOpenAvoidIngredients,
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
                    // Phase 156: 구성원 목록·나가기·내보내기·방장 넘기기
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Groups,
                        title = HouseholdMemberRules.TITLE,
                        meta = memberCount?.let { "${it}명" },
                        onClick = onOpenMembers,
                    ),
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Key,
                        title = "가족 초대 코드",
                        meta = visibleInvite?.code
                            ?: if (HouseholdRolePolicy.canIssueInvite(householdRole)) {
                                "발급 · 복사"
                            } else {
                                HouseholdRolePolicy.INVITE_OWNER_ONLY_META
                            },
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
                        title = "최근 활동 기록",
                        // Phase 114: 활동은 최근 20건만 받는다 — 전체처럼 보이지 않게
                        meta = SettingsCountLabels.recentActivities(activities.size),
                        onClick = { showActivitySheet = true },
                    ),
                ),
            )
        }

        // Phase 156: 계정 — 비밀번호 바꾸기
        item {
            SettingsMenuGroupCard(
                title = "계정",
                modifier = Modifier.padding(horizontal = 16.dp),
                rows = listOf(
                    SettingsMenuRowData(
                        icon = Icons.Outlined.Lock,
                        title = PasswordChangeRules.TITLE,
                        meta = null,
                        onClick = onOpenPasswordChange,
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

    if (passwordChange.isOpen) {
        PasswordChangeBottomSheet(
            state = passwordChange,
            onChange = onPasswordDraftChange,
            onSubmit = onSubmitPasswordChange,
            onDismiss = onClosePasswordChange,
        )
    }

    if (showProfileSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        // Phase 93: 입력은 시트를 연 동안 보존한다(저장 실패·회전에도 유지). 시트를 닫으면 다음에 다시 지금 값으로 시작
        var nicknameInput by rememberSaveable { mutableStateOf(displayName) }
        var householdInput by rememberSaveable { mutableStateOf(householdName) }
        var isSavingProfile by remember { mutableStateOf(false) }
        var profileError by rememberSaveable { mutableStateOf<String?>(null) }
        val canRename = HouseholdRolePolicy.canRenameHousehold(householdRole)
        val nicknameHint = RegisterInputRules.lineTextHint(nicknameInput, "닉네임")
        val householdHint = RegisterInputRules.lineTextHint(householdInput, "냉장고 이름")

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
                // Phase 253: 입력칸만 스크롤하고 오류 문구와 저장 버튼은 아래에 고정한다
                // (큰 글씨·키보드로 시트가 화면보다 길어지면 저장 버튼에 닿을 수 없었다)
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                Text(
                    text = "내 정보 · 냉장고 이름",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
                OutlinedTextField(
                    value = nicknameInput,
                    // Phase 111: 서버 한도(100자)까지만 받고, 제어 문자는 안내
                    onValueChange = { nicknameInput = RegisterInputRules.limitCodePoints(it) },
                    label = { Text("내 닉네임") },
                    singleLine = true,
                    isError = nicknameHint != null,
                    supportingText = nicknameHint?.let { hint -> { Text(hint) } },
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
                // Phase 93: 방장이 아니면 냉장고 이름은 읽기 전용(서버가 `403`으로 거절)
                OutlinedTextField(
                    value = if (canRename) householdInput else householdName,
                    onValueChange = { householdInput = RegisterInputRules.limitCodePoints(it) },
                    label = { Text("냉장고(가구) 이름") },
                    singleLine = true,
                    readOnly = !canRename,
                    enabled = canRename,
                    isError = canRename && householdHint != null,
                    supportingText = when {
                        !canRename -> {
                            { Text(HouseholdRolePolicy.OWNER_ONLY_HINT) }
                        }
                        householdHint != null -> {
                            { Text(householdHint) }
                        }
                        else -> null
                    },
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
                }
                profileError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = {
                        if (isSavingProfile) return@Button
                        val request = ProfileSaveRequest.plan(
                            nicknameInput = nicknameInput,
                            householdInput = householdInput,
                            currentNickname = displayName,
                            currentHouseholdName = householdName,
                            canRenameHousehold = canRename,
                        )
                        if (request.isEmpty) {
                            showProfileSheet = false
                            return@Button
                        }
                        isSavingProfile = true
                        profileError = null
                        onUpdateProfile(request.nickname, request.householdName) { error ->
                            isSavingProfile = false
                            if (error == null) showProfileSheet = false else profileError = error
                        }
                    },
                    enabled = !isSavingProfile &&
                        RegisterInputRules.isValidLineText(nicknameInput) &&
                        (!canRename || RegisterInputRules.isValidLineText(householdInput)),
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                ) {
                    if (isSavingProfile) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("저장하는 중...", fontWeight = FontWeight.Bold)
                    } else {
                        Text("저장하기", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showRegionSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        // Phase 93: 시트를 연 동안 입력 보존, 성공했을 때만 닫기
        var regionInput by rememberSaveable { mutableStateOf(regionName.orEmpty()) }
        var martsInput by rememberSaveable { mutableStateOf(preferredMarts.orEmpty()) }
        // Phase 136: 시트를 처음 열었을 때의 값 — 바뀐 칸만 보낸다(다른 가족이 바꾼 칸을 덮지 않음)
        val initialRegion by rememberSaveable { mutableStateOf(regionName.orEmpty()) }
        val initialMarts by rememberSaveable { mutableStateOf(preferredMarts.orEmpty()) }
        var isSavingRegion by remember { mutableStateOf(false) }
        var regionError by rememberSaveable { mutableStateOf<String?>(null) }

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
                // Phase 253: 입력칸만 스크롤하고 오류 문구와 저장 버튼은 아래에 고정한다
                // (큰 글씨·키보드로 시트가 화면보다 길어지면 저장 버튼에 닿을 수 없었다)
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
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
                }
                regionError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = {
                        if (isSavingRegion) return@Button
                        isSavingRegion = true
                        regionError = null
                        val changes = LocationSettingsChanges.of(initialRegion, initialMarts, regionInput, martsInput)
                        onUpdateLocationSettings(changes.regionName, changes.preferredMarts) { error ->
                            isSavingRegion = false
                            if (error == null) showRegionSheet = false else regionError = error
                        }
                    },
                    enabled = !isSavingRegion,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                ) {
                    if (isSavingRegion) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("저장하는 중...", fontWeight = FontWeight.Bold)
                    } else {
                        Text("저장하기", fontWeight = FontWeight.Bold)
                    }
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
                    // Phase 253: 큰 글씨에서 발급 버튼까지 닿도록 시트 세로 스크롤(입력칸이 없어 통째로 스크롤)
                    .verticalScroll(rememberScrollState())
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
                    text = "코드를 가족에게 공유하면 같은 냉장고 재고와 장보기 목록을 함께 관리할 수 있어요.",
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = visibleInvite?.code ?: "발급된 코드 없음",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (visibleInvite != null) FreshKitchenColors.TextPrimary else FreshKitchenColors.TextMuted,
                            )
                            // Phase 93: 만료 시각(KST)·남은 횟수
                            if (visibleInvite != null) {
                                Text(
                                    text = InviteCodeDisplay.summary(visibleInvite),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FreshKitchenColors.TextMuted,
                                )
                            }
                        }
                        if (visibleInvite != null) {
                            val code = visibleInvite.code
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = {
                                        // Phase 121: 민감 클립으로 복사(Android 13+ 복사 미리보기에서 가림)
                                        if (copySensitiveText(context, SensitiveClipPolicy.INVITE_CODE_LABEL, code)) {
                                            onCopiedMessage("초대 코드를 복사했습니다.")
                                        }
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
                                            putExtra(Intent.EXTRA_TEXT, "우리집 냉장고 초대 코드: $code")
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
                // Phase 93: 방장만 발급(구성원은 서버가 `403`). 발급 중에는 비활성
                if (HouseholdRolePolicy.canIssueInvite(householdRole)) {
                    Button(
                        onClick = onGenerateInvite,
                        enabled = !isGeneratingInvite,
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.Primary,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                    ) {
                        if (isGeneratingInvite) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("발급하는 중...", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (visibleInvite == null) "초대 코드 발급하기" else "새 코드 재발급",
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                } else {
                    Text(
                        text = HouseholdRolePolicy.INVITE_OWNER_ONLY_HINT,
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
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
                    // Phase 222: 큰 글씨에서 마지막 스위치·닫기 버튼까지 닿도록 시트 세로 스크롤
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Phase 114: 행 전체를 스위치로 읽고 누르게 한다(스위치 이름 = 행 제목)
                val onToggleEnabled: (Boolean) -> Unit = {
                    onUpdateNotificationSettings { current -> current.copy(enabled = it) }
                    // Phase 52: 켤 때 권한이 없으면 바로 요청
                    if (it) notificationPermission.requestIfRequestable()
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = notificationSettings.enabled,
                            role = Role.Switch,
                            onValueChange = onToggleEnabled,
                        ),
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
                        onCheckedChange = null,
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
                        // Phase 93: 큰 글씨에서도 잘리지 않게 줄바꿈 배치
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf(1, 3, 5, 7).forEach { days ->
                                FilterChip(
                                    selected = notificationSettings.alertDays == days,
                                    onClick = {
                                        onUpdateNotificationSettings { it.copy(alertDays = days) }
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
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // Phase 236: 오전 7시·오후 8시를 더했다(칩이 늘어도 FlowRow 가 다음 줄로 넘긴다)
                            NotificationHourOptions.ALL.forEach { (hour, label) ->
                                FilterChip(
                                    selected = notificationSettings.hour == hour,
                                    onClick = {
                                        onUpdateNotificationSettings { it.copy(hour = hour, minute = 0) }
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = notificationSettings.includeExpired,
                                role = Role.Switch,
                                onValueChange = { checked ->
                                    onUpdateNotificationSettings { current -> current.copy(includeExpired = checked) }
                                },
                            ),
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
                            onCheckedChange = null,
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
                        .heightIn(min = 48.dp),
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
            // Phase 158: 안쪽 높이 제한 스크롤(겹친 스크롤) 대신 시트 하나의 세로 스크롤에 기록 줄을 그대로 놓는다(최대 20건)
            val undoNow = remember(activities) { Instant.now() }
            val activeItemIds = remember(activeItems) { activeItems.map { it.id }.toSet() }
            val undoEligibleIds = remember(activities, undoNow, householdId, activeItemIds, hiddenUndoActivityIds) {
                ActivityUndoEligibility.eligibleIds(
                    logs = activities,
                    now = undoNow,
                    currentHouseholdId = householdId,
                    activeItemIds = activeItemIds,
                    hiddenActivityIds = hiddenUndoActivityIds,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "최근 활동 기록",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 222: 시트 제목을 머리글로 알린다
                    modifier = Modifier.semantics { heading() },
                )
                if (activities.isEmpty()) {
                    Text(
                        text = "아직 활동 기록이 없어요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Phase 209: 최근 20건 아래로 `더 보기`로 불러온 이전 기록을 이어 보여 준다
                        val shownActivities = activityHistory.ifEmpty { activities }
                        shownActivities.forEach { log ->
                            key(log.id) {
                                ActivityCompactRow(
                                    log = log,
                                    showUndo = log.id in undoEligibleIds,
                                    onUndo = { onUndoActivity(log) },
                                )
                            }
                        }
                        if (activityLoadMoreError != null) {
                            Text(
                                text = activityLoadMoreError,
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.ExpiredText,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        if (canLoadMoreActivities) {
                            TextButton(
                                onClick = onLoadMoreActivities,
                                enabled = !isLoadingMoreActivities,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = if (isLoadingMoreActivities) ActivityHistory.LOADING else ActivityHistory.LOAD_MORE,
                                    color = FreshKitchenColors.Primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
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
            // Phase 101: 카테고리·장소 순서 바꾸기는 같은 진행 표시를 쓴다
            isReordering = isReorderingLocations,
            saveState = saveState,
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
            saveState = saveState,
        )
    }

    if (showFeatureRequestSheet) {
        FeatureRequestBottomSheet(
            items = featureRequests,
            isSubmitting = isSubmittingFeatureRequest,
            deletingIds = deletingFeatureRequestIds,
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
internal fun ActivityCompactRow(
    log: ActivityLogItem,
    showUndo: Boolean = false,
    onUndo: () -> Unit = {},
    // Phase 235: 품목 기록 창에서는 줄마다 같은 품목 이름 대신 바뀐 내용을 보인다
    itemHistory: Boolean = false,
) {
    // Phase 158: `RESTORED`→`되돌림`, 폐기·삭제 구분, 모르는 값은 `변경`(서버 코드를 그대로 보이지 않음)
    val label = ActivityActionLabel.of(log.actionType)
    val (badgeBg, badgeText) = when (label.tone) {
        ActivityBadgeTone.PRIMARY -> FreshKitchenColors.PrimarySoft to FreshKitchenColors.Primary
        ActivityBadgeTone.SAFE -> FreshKitchenColors.SafeBg to FreshKitchenColors.SafeText
        ActivityBadgeTone.NEUTRAL -> FreshKitchenColors.NoneBg to FreshKitchenColors.NoneText
        ActivityBadgeTone.DANGER -> FreshKitchenColors.ExpiredBg to FreshKitchenColors.ExpiredText
        ActivityBadgeTone.WARNING -> FreshKitchenColors.ExpiringBg to FreshKitchenColors.ExpiringText
    }
    // Phase 158: 큰 글씨(1.3배~)에서는 날짜를 다음 줄로 내려 품목 이름 자리를 남긴다
    val stackedRow = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
    val dateLabel = ActivityLogDate.labelWithTime(log.createdAt) // Phase 104: KST 날짜

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = FreshKitchenColors.SurfaceSubtle,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = FreshKitchenShapes.Pill,
                    color = badgeBg,
                ) {
                    Text(
                        text = label.text,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeText,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(
                    // Phase 235: `닉네임 · 이름 · 바뀐 내용`(품목 기록 창은 `닉네임 · 바뀐 내용`). 내용이 붙으면 두 줄까지
                    text = if (itemHistory) ActivityRowText.itemHistory(log) else ActivityRowText.general(log),
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextPrimary,
                    maxLines = if (stackedRow || ActivityRowText.hasDetail(log)) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!stackedRow) {
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }
            if (stackedRow || showUndo) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (stackedRow) {
                        Text(
                            text = dateLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextMuted,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    if (showUndo) {
                        // Phase 158: 24시간 안 소비·폐기 기록은 여기서도 되돌릴 수 있다(알림을 놓친 경우)
                        TextButton(
                            onClick = onUndo,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = ActivityUndoEligibility.ACTION_LABEL,
                                color = FreshKitchenColors.Primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Phase 158: 활동 기록 시트에 그리는 최대 줄 수(서버 기본 20건). */
