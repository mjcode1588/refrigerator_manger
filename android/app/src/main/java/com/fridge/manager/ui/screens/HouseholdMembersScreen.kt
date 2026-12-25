package com.fridge.manager.ui.screens

import com.fridge.manager.ui.main.JoinOtherHousehold
import com.fridge.manager.ui.main.InviteCodeInput
import androidx.compose.material3.OutlinedTextField
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.ui.main.HouseholdMember
import com.fridge.manager.ui.main.HouseholdMemberRules
import com.fridge.manager.ui.main.HouseholdMembersState
import com.fridge.manager.ui.main.MemberAction
import com.fridge.manager.ui.main.MemberActionMessages
import com.fridge.manager.ui.main.MemberConfirmTexts
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

/**
 * Phase 156: 설정 → `가족 구성원` 하위 화면(Stitch `da2142f6fdce4a9c92881d603091548e`).
 * 방장에게만 다른 구성원 줄의 `⋮`(방장 넘기기·내보내기)를 보이고, 모든 동작은 확인 창을 거친다.
 * 확인 창(동작·대상)은 `rememberSaveable` 로 회전에도 남는다.
 */
@Composable
fun HouseholdMembersScreen(
    householdId: Long?,
    householdName: String,
    state: HouseholdMembersState,
    onLoad: () -> Unit,
    onTransferOwner: (Long) -> Unit,
    onRemove: (Long) -> Unit,
    onLeave: () -> Unit,
    onClearError: () -> Unit,
    onOpenInvite: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    // Phase 201: 초대 코드로 다른 가구 참여(결과: 성공 `null`, 실패면 문구)
    isJoiningOther: Boolean = false,
    onJoinOther: ((code: String, onResult: (String?) -> Unit) -> Unit)? = null,
) {
    LaunchedEffect(householdId) { onLoad() }
    BackHandler(onBack = onClose)

    val members = state.membersFor(householdId)
    val isForHousehold = householdId != null && state.householdId == householdId
    val myId = state.myUserId
    // 확인 창: 동작 이름과 대상 id(나가기는 내 id)
    var pendingAction by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingTarget by rememberSaveable { mutableStateOf<Long?>(null) }
    // 마지막 방장 나가기 안내(서버에 보내도 `LAST_OWNER_CANNOT_LEAVE` — 미리 같은 문구로 알림)
    var showLastOwnerNotice by rememberSaveable { mutableStateOf(false) }
    // Phase 201: 초대 코드로 다른 가구 참여 창
    var showJoinOther by rememberSaveable { mutableStateOf(false) }
    var joinOtherCode by rememberSaveable { mutableStateOf("") }
    var joinOtherError by rememberSaveable { mutableStateOf<String?>(null) }

    Surface(modifier = modifier.fillMaxSize(), color = FreshKitchenColors.CanvasBackground) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "뒤로",
                        tint = FreshKitchenColors.TextPrimary,
                    )
                }
                Text(
                    text = HouseholdMemberRules.TITLE,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            when {
                members == null && (!isForHousehold || state.isLoading || state.loadError == null) -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = FreshKitchenColors.Primary)
                    }
                }
                members == null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = state.loadError ?: HouseholdMemberRules.LOAD_FAILED_MESSAGE,
                            style = MaterialTheme.typography.bodyMedium,
                            color = FreshKitchenColors.TextSecondary,
                        )
                        Spacer(Modifier.size(12.dp))
                        OutlinedButton(onClick = onLoad, shape = FreshKitchenShapes.Control) {
                            Text("다시 시도")
                        }
                    }
                }
                else -> {
                    val viewerIsOwner = HouseholdMemberRules.viewerIsOwner(members, myId)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = FreshKitchenShapes.Card,
                            color = FreshKitchenColors.SurfaceWhite,
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = HouseholdMemberRules.headerText(householdName, members.size),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = FreshKitchenColors.TextPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                                )
                                members.forEach { member ->
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 18.dp),
                                        thickness = 0.5.dp,
                                        color = FreshKitchenColors.BorderSubtle,
                                    )
                                    MemberRow(
                                        member = member,
                                        myUserId = myId,
                                        showMenu = HouseholdMemberRules.showMenu(member, members, myId),
                                        enabled = !state.isBusy,
                                        isBusy = state.isBusy && state.busyTargetUserId == member.userId,
                                        onTransfer = {
                                            onClearError()
                                            pendingAction = MemberAction.TRANSFER_OWNER.name
                                            pendingTarget = member.userId
                                        },
                                        onRemove = {
                                            onClearError()
                                            pendingAction = MemberAction.REMOVE.name
                                            pendingTarget = member.userId
                                        },
                                    )
                                }
                            }
                        }

                        state.actionError?.takeIf { isForHousehold }?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.ExpiredText,
                                // Phase 222: 오류 문구를 화면 읽기에 알린다
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }

                        if (viewerIsOwner) {
                            OutlinedButton(
                                onClick = onOpenInvite,
                                enabled = !state.isBusy,
                                shape = FreshKitchenShapes.Control,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp),
                            ) {
                                Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text(HouseholdMemberRules.INVITE_BUTTON)
                            }
                        }

                        if (onJoinOther != null) {
                            TextButton(
                                onClick = {
                                    joinOtherCode = ""
                                    joinOtherError = null
                                    showJoinOther = true
                                },
                                enabled = !state.isBusy && !isJoiningOther,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = JoinOtherHousehold.ROW_LABEL,
                                    color = FreshKitchenColors.Primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }

                        Spacer(Modifier.size(12.dp))
                        val leaving = state.busyAction == MemberAction.LEAVE
                        OutlinedButton(
                            onClick = {
                                onClearError()
                                if (HouseholdMemberRules.leaveBlockedForLastOwner(members, myId)) {
                                    // 서버에 보내기 전에 안내(보내도 `LAST_OWNER_CANNOT_LEAVE`)
                                    pendingAction = null
                                    pendingTarget = null
                                    showLastOwnerNotice = true
                                } else {
                                    pendingAction = MemberAction.LEAVE.name
                                    pendingTarget = myId
                                }
                            },
                            enabled = !state.isBusy && myId != null,
                            shape = FreshKitchenShapes.Control,
                            border = BorderStroke(1.dp, FreshKitchenColors.ExpiredText),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = FreshKitchenColors.ExpiredText),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                        ) {
                            if (leaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = FreshKitchenColors.ExpiredText,
                                )
                                Spacer(Modifier.size(8.dp))
                            }
                            Text(HouseholdMemberRules.LEAVE_BUTTON, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            text = HouseholdMemberRules.LEAVE_CAPTION,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }

    val action = pendingAction?.let { name -> MemberAction.entries.firstOrNull { it.name == name } }
    if (action != null && members != null) {
        val target = members.firstOrNull { it.userId == pendingTarget }
        if (target == null) {
            LaunchedEffect(Unit) {
                pendingAction = null
                pendingTarget = null
            }
        } else {
            val dismiss = {
                pendingAction = null
                pendingTarget = null
            }
            AlertDialog(
                onDismissRequest = dismiss,
                text = {
                    Text(
                        text = MemberConfirmTexts.text(action, target.nickname),
                        style = MaterialTheme.typography.bodyMedium,
                        color = FreshKitchenColors.TextPrimary,
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            dismiss()
                            when (action) {
                                MemberAction.TRANSFER_OWNER -> onTransferOwner(target.userId)
                                MemberAction.REMOVE -> onRemove(target.userId)
                                MemberAction.LEAVE -> onLeave()
                            }
                        },
                    ) {
                        Text(
                            text = MemberConfirmTexts.confirmLabel(action),
                            color = if (action == MemberAction.TRANSFER_OWNER) {
                                FreshKitchenColors.Primary
                            } else {
                                FreshKitchenColors.ExpiredText
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = dismiss) {
                        Text("취소", color = FreshKitchenColors.TextMuted)
                    }
                },
            )
        }
    }
    if (showJoinOther && onJoinOther != null) {
        AlertDialog(
            onDismissRequest = { if (!isJoiningOther) showJoinOther = false },
            title = { Text(JoinOtherHousehold.TITLE, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = JoinOtherHousehold.BODY,
                        style = MaterialTheme.typography.bodyMedium,
                        color = FreshKitchenColors.TextSecondary,
                    )
                    OutlinedTextField(
                        value = joinOtherCode,
                        onValueChange = {
                            joinOtherCode = InviteCodeInput.onFieldChange(it)
                            joinOtherError = null
                        },
                        label = { Text(JoinOtherHousehold.FIELD_LABEL) },
                        placeholder = { Text(InviteCodeInput.PLACEHOLDER) },
                        singleLine = true,
                        enabled = !isJoiningOther,
                        isError = joinOtherError != null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // Phase 204: 첫 화면과 같이 헷갈리는 글자(0·1·I·L·O)를 넣으면 바로 알려 준다
                    val shownError = joinOtherError
                        ?: InviteCodeInput.AMBIGUOUS_HINT.takeIf {
                            InviteCodeInput.hasCharsOutsideAlphabet(joinOtherCode)
                        }
                    shownError?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.ExpiredText,
                            // Phase 222: 오류 문구를 화면 읽기에 알린다
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = JoinOtherHousehold.canSubmit(joinOtherCode, isJoiningOther),
                    onClick = {
                        joinOtherError = null
                        onJoinOther(joinOtherCode) { error ->
                            if (error == null) {
                                // 참여한 가구로 바뀌었으므로 이 화면(이전 가구의 구성원)을 닫는다
                                showJoinOther = false
                                onClose()
                            } else {
                                joinOtherError = error
                            }
                        }
                    },
                ) {
                    if (isJoiningOther) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(JoinOtherHousehold.CONFIRM, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(enabled = !isJoiningOther, onClick = { showJoinOther = false }) {
                    Text(JoinOtherHousehold.DISMISS, color = FreshKitchenColors.TextMuted)
                }
            },
        )
    }
    if (showLastOwnerNotice) {
        AlertDialog(
            onDismissRequest = { showLastOwnerNotice = false },
            text = {
                Text(
                    text = MemberActionMessages.LAST_OWNER_CANNOT_LEAVE,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
            },
            confirmButton = {
                TextButton(onClick = { showLastOwnerNotice = false }) {
                    Text("확인", color = FreshKitchenColors.Primary)
                }
            },
        )
    }
}

@Composable
private fun MemberRow(
    member: HouseholdMember,
    myUserId: Long?,
    showMenu: Boolean,
    enabled: Boolean,
    isBusy: Boolean,
    onTransfer: () -> Unit,
    onRemove: () -> Unit,
) {
    val isOwner = HouseholdMemberRules.isOwner(member.role)
    var menuOpen by rememberSaveable(member.userId) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = 18.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (isOwner) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceMuted),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = HouseholdMemberRules.initial(member.nickname),
                style = MaterialTheme.typography.titleSmall,
                color = if (isOwner) FreshKitchenColors.Primary else FreshKitchenColors.TextSecondary,
            )
        }
        Text(
            text = HouseholdMemberRules.displayName(member, myUserId),
            style = MaterialTheme.typography.titleSmall,
            color = FreshKitchenColors.TextPrimary,
            // Phase 222: 큰 글씨에서 이름이 두 줄까지 보이게 한다
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Surface(
            shape = FreshKitchenShapes.Pill,
            color = if (isOwner) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceMuted,
        ) {
            Text(
                text = HouseholdMemberRules.roleLabel(member.role),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (isOwner) FreshKitchenColors.Primary else FreshKitchenColors.TextSecondary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        if (showMenu) {
            Box {
                if (isBusy) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                } else {
                    IconButton(onClick = { menuOpen = true }, enabled = enabled) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = "${member.nickname} 관리",
                            tint = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(HouseholdMemberRules.MENU_TRANSFER) },
                        onClick = {
                            menuOpen = false
                            onTransfer()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(HouseholdMemberRules.MENU_REMOVE, color = FreshKitchenColors.ExpiredText) },
                        onClick = {
                            menuOpen = false
                            onRemove()
                        },
                    )
                }
            }
        } else {
            Spacer(Modifier.size(12.dp))
        }
    }
}
