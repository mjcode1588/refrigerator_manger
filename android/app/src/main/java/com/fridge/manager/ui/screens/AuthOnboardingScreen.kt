package com.fridge.manager.ui.screens

import androidx.compose.material3.minimumInteractiveComponentSize
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import com.fridge.manager.ui.main.InviteCodeHelp
import com.fridge.manager.ui.main.LargeFontRowLayout
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fridge.manager.BuildConfig
import com.fridge.manager.ui.main.AuthSecretsReset
import com.fridge.manager.ui.main.Phase121SecureAuthWindow
import com.fridge.manager.ui.components.findActivity
import com.fridge.manager.ui.main.InviteCodeInput
import com.fridge.manager.ui.main.RegisterInputRules
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenMotion
import com.fridge.manager.ui.theme.FreshKitchenShapes

@Composable
fun AuthOnboardingScreen(
    isLoggedIn: Boolean,
    isLoggingIn: Boolean = false,
    onLogin: (username: String, password: String) -> Unit,
    onRegister: (username: String, password: String, nickname: String, registrationCode: String) -> Unit,
    onDevLogin: (String) -> Unit,
    onCreateHousehold: (name: String, createDefaultLocations: Boolean) -> Unit,
    onJoinHousehold: (String) -> Unit,
    // Phase 72: 우리집 만들기·참여 요청 중(두 번 눌러 가구가 2개 생기지 않게 버튼 비활성)
    isSettingUpHousehold: Boolean = false,
    // Phase 84: 토큰은 있는데 가구 id 가 없을 때 가구 다시 확인 중·실패 안내(실패하면 만들기·참여 대신 다시 확인·로그아웃)
    isCheckingHousehold: Boolean = false,
    householdCheckError: String? = null,
    onRetryHouseholdCheck: () -> Unit = {},
    onLogout: () -> Unit = {},
    isLoggingOut: Boolean = false,
) {
    val clipboardManager = LocalClipboardManager.current
    // Phase 121: 로그아웃 상태의 로그인·가입 입력 화면(비밀번호·가족 등록코드 보기)이 스크린샷·최근 앱 미리보기에
    // 남지 않게 `FLAG_SECURE`. 가구 설정 단계와 화면을 떠날 때는 해제한다.
    val secureActivity = LocalContext.current.findActivity()
    val secureWindow = Phase121SecureAuthWindow.shouldSecure(isLoggedIn)
    DisposableEffect(secureActivity, secureWindow) {
        val window = secureActivity?.window
        if (secureWindow) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (secureWindow) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    // Phase 93: 회전·다크 모드 전환·채팅 앱 다녀오기에도 입력을 보존한다(비밀번호는 저장하지 않음)
    var authTab by rememberSaveable { mutableIntStateOf(0) } // 0: 로그인, 1: 가족 등록
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var nickname by rememberSaveable { mutableStateOf("") }
    var registrationCode by rememberSaveable { mutableStateOf("") }
    var registrationCodeVisible by rememberSaveable { mutableStateOf(false) }

    // Phase 111: 로그인 상태가 바뀌면(가구 설정 단계에서 로그아웃·로그인 성공) 비밀번호·가족 등록코드·보기 상태를 비운다.
    // 처음 그린 로그아웃 상태(입력 중)에는 비우지 않도록 직전 상태를 기억해 바뀐 경우에만 비운다. 아이디·별명은 남긴다.
    var lastLoggedIn by rememberSaveable { mutableStateOf(isLoggedIn) }
    LaunchedEffect(isLoggedIn) {
        if (AuthSecretsReset.shouldClear(lastLoggedIn, isLoggedIn)) {
            password = ""
            passwordVisible = false
            registrationCode = ""
            registrationCodeVisible = false
        }
        lastLoggedIn = isLoggedIn
    }

    var householdName by rememberSaveable { mutableStateOf("행복한 우리집") }
    var createDefaultLocations by rememberSaveable { mutableStateOf(true) }
    var inviteCode by rememberSaveable { mutableStateOf("") }
    // Phase 93: 마지막으로 누른 동작(만들기/참여)에만 진행 표시를 띄운다
    var setupByJoin by rememberSaveable { mutableStateOf(false) }

    val canLogin = !isLoggingIn && username.isNotBlank() && password.isNotBlank()
    val submitLogin = { if (canLogin) onLogin(username.trim(), password) }
    // Phase 111: 서버와 같은 가입 규칙(아이디 문자·길이, 비밀번호 코드 포인트, 별명 길이·제어 문자)
    val canRegister = !isLoggingIn &&
        RegisterInputRules.canRegister(username, password, nickname, registrationCode)
    val usernameHint = RegisterInputRules.usernameHint(username)
    val passwordHint = RegisterInputRules.passwordHint(password)
    val nicknameHint = RegisterInputRules.lineTextHint(nickname, "닉네임")
    val registrationCodeHint = RegisterInputRules.registrationCodeHint(registrationCode)
    val householdNameHint = RegisterInputRules.lineTextHint(householdName, "우리집 별칭")
    val canCreateHousehold = RegisterInputRules.isValidLineText(householdName) && !isSettingUpHousehold
    val submitRegister = {
        if (canRegister) {
            onRegister(
                username.trim(),
                password,
                nickname.trim(),
                registrationCode.trim(),
            )
        }
    }
    val canJoin = InviteCodeInput.isComplete(inviteCode) && !isSettingUpHousehold
    val submitJoin = {
        if (canJoin) {
            setupByJoin = true
            onJoinHousehold(inviteCode)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.CanvasBackground)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(16.dp))

        // Refined minimal brand emblem
        Surface(
            modifier = Modifier.size(64.dp),
            shape = RoundedCornerShape(18.dp),
            color = FreshKitchenColors.Primary,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Kitchen,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "우리집 냉장고",
            style = MaterialTheme.typography.headlineMedium,
            color = FreshKitchenColors.TextPrimary,
            // Phase 222: 제목을 머리글로 알린다
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "가족과 함께 놓치지 않는 식재료·유통기한 관리",
            style = MaterialTheme.typography.bodyMedium,
            color = FreshKitchenColors.TextMuted,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(24.dp))

        if (!isLoggedIn) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceWhite,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 2단 세그먼트 탭: 로그인 / 가족 등록
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(FreshKitchenShapes.Control)
                            .background(FreshKitchenColors.SurfaceMuted)
                            .padding(4.dp)
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AuthSegmentTab(
                            label = "로그인",
                            selected = authTab == 0,
                            onClick = { if (!isLoggingIn) authTab = 0 },
                            modifier = Modifier.weight(1f),
                        )
                        AuthSegmentTab(
                            label = "가족 등록",
                            selected = authTab == 1,
                            onClick = { if (!isLoggingIn) authTab = 1 },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    AnimatedContent(
                        targetState = authTab,
                        transitionSpec = {
                            val dir = if (targetState > initialState) 1 else -1
                            (fadeIn(
                                animationSpec = tween(
                                    durationMillis = FreshKitchenMotion.StandardMs,
                                    easing = FreshKitchenMotion.EnterEasing,
                                ),
                            ) + slideInHorizontally(
                                animationSpec = tween(
                                    durationMillis = FreshKitchenMotion.StandardMs,
                                    easing = FreshKitchenMotion.EnterEasing,
                                ),
                                initialOffsetX = { it / 16 * dir },
                            )) togetherWith (fadeOut(
                                animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
                            ) + slideOutHorizontally(
                                animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
                                targetOffsetX = { -it / 16 * dir },
                            )) using SizeTransform(clip = false)
                        },
                        label = "auth_tab_transition",
                    ) { currentTab ->
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            if (currentTab == 0) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "아이디",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = FreshKitchenColors.TextSecondary,
                                    )
                            SoftInputField(
                                value = username,
                                onValueChange = { username = it },
                                placeholder = "영문·숫자 아이디 입력",
                                leadingIcon = Icons.Outlined.Person,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next,
                                ),
                                fieldLabel = "아이디",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "비밀번호",
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.TextSecondary,
                            )
                            SoftInputField(
                                value = password,
                                onValueChange = { password = it },
                                placeholder = "비밀번호 입력 (8자 이상)",
                                leadingIcon = Icons.Outlined.Lock,
                                isPassword = true,
                                passwordVisible = passwordVisible,
                                onTogglePasswordVisibility = { passwordVisible = !passwordVisible },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                // Phase 93: 완료 키로 로그인
                                keyboardActions = KeyboardActions(onDone = { submitLogin() }),
                                fieldLabel = "비밀번호",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Button(
                            onClick = { submitLogin() },
                            enabled = canLogin,
                            shape = FreshKitchenShapes.Control,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                                contentColor = Color.White,
                                // Phase 222: 연결 중(잠시 비활성)에는 안내 글자가 흐려지지 않게 평소 색을 쓴다
                                disabledContainerColor = if (isLoggingIn) {
                                    FreshKitchenColors.Primary
                                } else {
                                    FreshKitchenColors.Primary.copy(alpha = 0.45f)
                                },
                                disabledContentColor = if (isLoggingIn) Color.White else Color.White.copy(alpha = 0.85f),
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp),
                        ) {
                            if (isLoggingIn) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("서버에 연결 중입니다...", style = MaterialTheme.typography.labelLarge)
                            } else {
                                Text("로그인", style = MaterialTheme.typography.labelLarge)
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Login,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "닉네임",
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.TextSecondary,
                            )
                            SoftInputField(
                                value = nickname,
                                onValueChange = { nickname = RegisterInputRules.limitCodePoints(it) },
                                placeholder = "예: 엄마, 아빠, 남편, 아내",
                                leadingIcon = Icons.Outlined.Badge,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                fieldLabel = "닉네임",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            InputHint(nicknameHint)
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "아이디",
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.TextSecondary,
                            )
                            SoftInputField(
                                value = username,
                                onValueChange = { username = it },
                                placeholder = "영문·숫자·_·- (3~32자)",
                                leadingIcon = Icons.Outlined.Person,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next,
                                ),
                                fieldLabel = "아이디",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            InputHint(usernameHint)
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "비밀번호",
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.TextSecondary,
                            )
                            SoftInputField(
                                value = password,
                                onValueChange = { password = it },
                                placeholder = "8~128자 비밀번호",
                                leadingIcon = Icons.Outlined.Lock,
                                isPassword = true,
                                passwordVisible = passwordVisible,
                                onTogglePasswordVisibility = { passwordVisible = !passwordVisible },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Next,
                                ),
                                fieldLabel = "비밀번호",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            InputHint(passwordHint)
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "가족 등록코드",
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.TextSecondary,
                            )
                            SoftInputField(
                                value = registrationCode,
                                onValueChange = { registrationCode = it },
                                placeholder = "가족에게 받은 등록코드",
                                leadingIcon = Icons.Outlined.Key,
                                isPassword = true,
                                passwordVisible = registrationCodeVisible,
                                onTogglePasswordVisibility = {
                                    registrationCodeVisible = !registrationCodeVisible
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                // Phase 93: 완료 키로 등록
                                keyboardActions = KeyboardActions(onDone = { submitRegister() }),
                                fieldLabel = "가족 등록코드",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            InputHint(registrationCodeHint)
                        }

                        Button(
                            onClick = { submitRegister() },
                            enabled = canRegister,
                            shape = FreshKitchenShapes.Control,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                                contentColor = Color.White,
                                // Phase 222: 연결 중(잠시 비활성)에는 안내 글자가 흐려지지 않게 평소 색을 쓴다
                                disabledContainerColor = if (isLoggingIn) {
                                    FreshKitchenColors.Primary
                                } else {
                                    FreshKitchenColors.Primary.copy(alpha = 0.45f)
                                },
                                disabledContentColor = if (isLoggingIn) Color.White else Color.White.copy(alpha = 0.85f),
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp),
                        ) {
                            if (isLoggingIn) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("서버에 연결 중입니다...", style = MaterialTheme.typography.labelLarge)
                            } else {
                                Text("우리집 계정 등록하기", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                        }
                    }

                    // 가족 전용 보안 배지
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(FreshKitchenShapes.Control)
                            .background(FreshKitchenColors.AccentSurface)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VerifiedUser,
                            contentDescription = null,
                            tint = FreshKitchenColors.Primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "우리집 가족 전용 · 가족 등록이 끝나면 외부 가입이 자동으로 막혀요",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.PrimaryDark,
                        )
                    }
                }
            }

            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(16.dp))

                // Preview demo account pill (Debug 빌드 전용)
                Surface(
                    onClick = { onDevLogin("민수") },
                    enabled = !isLoggingIn,
                    shape = FreshKitchenShapes.Pill,
                    color = FreshKitchenColors.PrimarySoft,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PlayCircleOutline,
                            contentDescription = null,
                            tint = FreshKitchenColors.PrimaryDark,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "체험 계정으로 먼저 둘러보기 (Debug)",
                            style = MaterialTheme.typography.labelLarge,
                            color = FreshKitchenColors.PrimaryDark,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = "로그인 세션은 30일간 안전하게 암호화되어 유지됩니다.",
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
                textAlign = TextAlign.Center,
            )
        } else if (isCheckingHousehold || householdCheckError != null) {
            HouseholdRecheckCard(
                isChecking = isCheckingHousehold,
                errorMessage = householdCheckError,
                onRetry = onRetryHouseholdCheck,
                onLogout = onLogout,
                isLoggingOut = isLoggingOut,
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.Start,
            ) {
                Text(
                    text = "우리집 공간을 시작해볼까요?",
                    style = MaterialTheme.typography.titleLarge,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 222: 제목을 머리글로 알린다
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "새로운 냉장고 공간을 만들거나 이미 생성된 가족 공간에 합류하세요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }

            Spacer(Modifier.height(16.dp))

            // Option A: Create Household (flat surface, no gradient)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceWhite,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Home,
                                contentDescription = null,
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "새 우리집 만들기",
                                style = MaterialTheme.typography.titleMedium,
                                color = FreshKitchenColors.TextPrimary,
                                // Phase 222: 제목을 머리글로 알린다
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        Surface(
                            shape = FreshKitchenShapes.Pill,
                            color = FreshKitchenColors.PrimarySoft,
                        ) {
                            Text(
                                text = "추천",
                                style = MaterialTheme.typography.labelSmall,
                                color = FreshKitchenColors.PrimaryDark,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Text(
                        text = "우리집 별칭",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                    )

                    SoftInputField(
                        value = householdName,
                        // Phase 111: 서버 한도(100자)까지만 받는다
                        onValueChange = { householdName = RegisterInputRules.limitCodePoints(it) },
                        placeholder = "예: 행복한 우리집",
                        fieldLabel = "우리집 별칭",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    InputHint(householdNameHint)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(FreshKitchenShapes.Control)
                            // Phase 222: 행 전체를 스위치로 읽고 누르게 한다(스위치 이름 = 행 제목)
                            .toggleable(
                                value = createDefaultLocations,
                                role = Role.Switch,
                                onValueChange = { createDefaultLocations = it },
                            )
                            .background(FreshKitchenColors.SurfaceMuted)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Kitchen,
                                contentDescription = null,
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Column {
                                Text(
                                    text = "기본 보관 장소 자동 생성",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                                Text(
                                    text = "냉장실 · 냉동실 · 실온 팬트리",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FreshKitchenColors.TextMuted,
                                )
                            }
                        }
                        Switch(
                            checked = createDefaultLocations,
                            onCheckedChange = null,
                            // Phase 224: 줄 높이가 예전과 같게(스위치 자리 48dp 유지)
                            modifier = Modifier.minimumInteractiveComponentSize(),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = FreshKitchenColors.Primary,
                            ),
                        )
                    }

                    Button(
                        onClick = {
                            if (canCreateHousehold) {
                                setupByJoin = false
                                onCreateHousehold(householdName.trim(), createDefaultLocations)
                            }
                        },
                        enabled = canCreateHousehold,
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.Primary,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                    ) {
                        if (isSettingUpHousehold && !setupByJoin) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("냉장고 공간 생성하기", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Option B: Join via Invite Code
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceWhite,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "초대 코드로 참여하기",
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.TextPrimary,
                            // Phase 222: 제목을 머리글로 알린다
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    Text(
                        text = "가족이나 룸메이트에게 공유받은 8자리 코드를 입력해주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                    // Phase 235: 가입할 때 쓴 등록코드와 헷갈리지 않게, 초대 코드를 어디서 받는지 알려 준다
                    Text(
                        text = InviteCodeHelp.DIFFERENT_FROM_REGISTRATION,
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )

                    // Phase 222: 큰 글씨에서는 붙여넣기 버튼을 입력칸 아래로 내려 8자리 코드가 잘리지 않게 한다
                    val stackInvitePaste = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
                    val invitePasteButton: @Composable () -> Unit = {
                        Surface(
                            onClick = {
                                // Phase 93: "우리집 냉장고 초대 코드: XXXXXXXX" 처럼 문장을 붙여넣어도 코드만 넣는다
                                val pasted = clipboardManager.getText()?.text?.trim().orEmpty()
                                if (pasted.isNotEmpty()) {
                                    inviteCode = InviteCodeInput.extractFromPasted(pasted)
                                }
                            },
                            modifier = Modifier.semantics { contentDescription = "초대 코드 붙여넣기" },
                            shape = RoundedCornerShape(10.dp),
                            color = FreshKitchenColors.BorderSubtle,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentPaste,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "붙여넣기",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = FreshKitchenColors.TextSecondary,
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(FreshKitchenShapes.Control)
                            .background(FreshKitchenColors.SurfaceMuted)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (inviteCode.isEmpty()) {
                                Text(
                                    text = InviteCodeInput.PLACEHOLDER,
                                    // Phase 222: 안내 글자 대비 확보(투명도 제거)
                                    color = FreshKitchenColors.TextMuted,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 2.sp,
                                    fontSize = 15.sp,
                                )
                            }
                            BasicTextField(
                                value = inviteCode,
                                // Phase 93: 영문·숫자만 남겨 대문자 8자(띄어쓰기·`-`는 버림, 문장을 붙여넣으면 코드만)
                                onValueChange = { inviteCode = InviteCodeInput.onFieldChange(it) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Characters,
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Go,
                                ),
                                keyboardActions = KeyboardActions(onGo = { submitJoin() }),
                                textStyle = TextStyle(
                                    color = FreshKitchenColors.TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    letterSpacing = 2.sp,
                                    textAlign = TextAlign.Center,
                                ),
                                cursorBrush = SolidColor(FreshKitchenColors.Primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = "초대 코드 8자리" },
                            )
                        }
                        if (!stackInvitePaste) invitePasteButton()
                    }
                    if (stackInvitePaste) invitePasteButton()

                    if (InviteCodeInput.hasCharsOutsideAlphabet(inviteCode)) {
                        Text(
                            text = InviteCodeInput.AMBIGUOUS_HINT,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }

                    Button(
                        onClick = { submitJoin() },
                        enabled = canJoin,
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (inviteCode.isNotBlank()) {
                                FreshKitchenColors.Primary
                            } else {
                                FreshKitchenColors.SurfaceMuted
                            },
                            contentColor = if (inviteCode.isNotBlank()) {
                                Color.White
                            } else {
                                FreshKitchenColors.TextPrimary
                            },
                            disabledContainerColor = FreshKitchenColors.SurfaceMuted,
                            disabledContentColor = FreshKitchenColors.TextMuted,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                    ) {
                        if (isSettingUpHousehold && setupByJoin) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = FreshKitchenColors.TextMuted,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.GroupAdd,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text("가족 공간 참여하기", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

/**
 * Phase 84: 로그인은 되어 있지만 가구 정보를 아직 확인하지 못한 경우. 확인 전에는 가구 만들기·참여를 보여 주지 않아
 * 가구가 있는 사용자가 가구를 하나 더 만들지 않게 하고, 실패하면 `다시 확인`·`로그아웃`을 제공한다.
 */
@Composable
private fun HouseholdRecheckCard(
    isChecking: Boolean,
    errorMessage: String?,
    onRetry: () -> Unit,
    onLogout: () -> Unit,
    isLoggingOut: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (isChecking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 3.dp,
                    color = FreshKitchenColors.Primary,
                )
                Text(
                    text = "우리집 정보를 확인하고 있어요...",
                    style = MaterialTheme.typography.titleSmall,
                    color = FreshKitchenColors.TextPrimary,
                    textAlign = TextAlign.Center,
                    // Phase 222: 상태 문구를 화면 읽기에 알린다
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else {
                Text(
                    text = "우리집 정보를 확인하지 못했어요",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                    textAlign = TextAlign.Center,
                    // Phase 222: 오류 문구를 화면 읽기에 알린다
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Button(
                    onClick = onRetry,
                    enabled = !isLoggingOut,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                ) {
                    Text("다시 확인", style = MaterialTheme.typography.labelLarge)
                }
            }
            androidx.compose.material3.TextButton(
                onClick = onLogout,
                enabled = !isLoggingOut,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (isLoggingOut) "로그아웃 중..." else "로그아웃",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun AuthSegmentTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) FreshKitchenColors.Primary else Color.Transparent,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "segment_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) Color.White else FreshKitchenColors.TextMuted,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "segment_content",
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            // Phase 93: 탭 역할·선택 상태를 화면 읽기에 알린다
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            // Phase 222: 탭 누름 영역 최소 48dp
            .heightIn(min = 48.dp)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
        )
    }
}

/** Phase 111: 입력칸 아래 규칙 안내(문제가 없으면 그리지 않음). */
@Composable
private fun InputHint(hint: String?) {
    if (hint == null) return
    Text(
        text = hint,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        // Phase 222: 규칙 안내가 나타나면 화면 읽기에 알린다
        modifier = Modifier
            .padding(start = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun SoftInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    isPassword: Boolean = false,
    passwordVisible: Boolean = false,
    onTogglePasswordVisibility: (() -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    // Phase 93: 완료 키 동작, 화면 읽기용 입력칸 이름
    // (자동 완성 종류 `semantics { contentType }` 는 현재 Compose UI 1.7.5 에서 internal 이라 쓰지 않음)
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    fieldLabel: String? = null,
) {
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(FreshKitchenShapes.Control)
            .background(FreshKitchenColors.SurfaceMuted)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = FreshKitchenColors.TextMuted,
                modifier = Modifier.size(18.dp),
            )
        }
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                visualTransformation = if (isPassword && !passwordVisible) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                textStyle = TextStyle(
                    color = FreshKitchenColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(FreshKitchenColors.Primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { fieldLabel?.let { contentDescription = it } },
            )
        }
        // Phase 93: 아이콘 버튼은 기본 크기(터치 영역 48dp)로 둔다
        if (isPassword && onTogglePasswordVisibility != null) {
            IconButton(
                onClick = onTogglePasswordVisibility,
            ) {
                Icon(
                    imageVector = if (passwordVisible) {
                        Icons.Outlined.VisibilityOff
                    } else {
                        Icons.Outlined.Visibility
                    },
                    contentDescription = if (passwordVisible) {
                        "${fieldLabel ?: "입력"} 숨기기"
                    } else {
                        "${fieldLabel ?: "입력"} 표시"
                    },
                    tint = FreshKitchenColors.TextMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else if (value.isNotEmpty()) {
            IconButton(
                onClick = { onValueChange("") },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Cancel,
                    contentDescription = "${fieldLabel ?: "입력"} 지우기",
                    tint = FreshKitchenColors.TextMuted.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
