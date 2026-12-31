package com.fridge.manager.ui.screens

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.datastore.NotificationSettings
import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.ItemEditBottomSheet
import com.fridge.manager.ui.main.AddLotEntryPolicy
import com.fridge.manager.ui.main.ExpiryDatePicker
import com.fridge.manager.ui.main.InviteCodeInput
import com.fridge.manager.ui.main.ItemDeleteText
import com.fridge.manager.ui.main.NotificationHourOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 162: 나머지 화면 ① — 로그인·가입·초대 코드 입력, 설정 첫 화면(가족 구성원·못 먹는 재료·비밀번호 바꾸기·알림 줄),
 * 품목 수정 창(날짜 칸·달력·두 자리 연도 안내·`유통기한 다른 병 추가`·`잘못 등록했어요 · 삭제` 확인 창)을
 * 글꼴 1.0·2.0에서 그려 확인한다(3.78절 방식).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase162RemainingScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL

        /** 테스트 화면 폭(`w360dp`). 시트·창이 열리면 `onRoot()`를 못 쓰므로 고정값으로 본다. */
        private val SCREEN_WIDTH = 360.dp
    }

    @get:Rule
    val rule = createComposeRule()

    private fun SemanticsNodeInteraction.assertInsideScreenWidth(): SemanticsNodeInteraction {
        val b = getUnclippedBoundsInRoot()
        assertTrue("화면 밖: $b", b.left >= 0.dp && b.right <= SCREEN_WIDTH + 0.5.dp)
        return this
    }

    private fun button(label: String) = rule.onNode(hasText(label) and hasClickAction())

    // ---------------------------------------------------------------------------------------------
    // 로그인·가입·초대 코드 입력 (Phase 93·111)
    // ---------------------------------------------------------------------------------------------

    private fun setAuth(
        isLoggedIn: Boolean,
        onLogin: (String, String) -> Unit = { _, _ -> },
        onRegister: (String, String, String, String) -> Unit = { _, _, _, _ -> },
        onJoin: (String) -> Unit = {},
    ) {
        rule.setScaledContent(fontScale) {
            AuthOnboardingScreen(
                isLoggedIn = isLoggedIn,
                onLogin = onLogin,
                onRegister = onRegister,
                onDevLogin = {},
                onCreateHousehold = { _, _ -> },
                onJoinHousehold = onJoin,
            )
        }
    }

    @Test
    fun login_fieldsButtonAndPasswordToggle() {
        val logins = mutableListOf<Pair<String, String>>()
        setAuth(isLoggedIn = false, onLogin = { u, p -> logins += u to p })

        rule.assertTextsFit("우리집 냉장고", "아이디", "비밀번호")
        // 탭 두 개가 화면 안
        rule.onAllNodes(hasText("로그인") and hasClickAction())[0].assertIsDisplayed().assertInsideScreenWidth()
        rule.onNode(hasText("가족 등록") and hasClickAction()).assertIsDisplayed().assertInsideScreenWidth()
        // 안내 문구는 한 줄 말줄임(Phase 130) — 잘리면 반드시 말줄임
        rule.onNodeWithText("영문·숫자 아이디 입력", useUnmergedTree = true).assertSingleLineFitsOrEllipsized()
        rule.onNodeWithText("비밀번호 입력 (8자 이상)", useUnmergedTree = true).assertSingleLineFitsOrEllipsized()

        // 입력 전에는 제출 버튼(탭 아래쪽 `로그인`)이 꺼져 있다
        rule.onAllNodes(hasText("로그인") and hasClickAction())[1].performScrollTo().assertIsNotEnabled()
        rule.onNodeWithContentDescription("아이디").assertIsDisplayed().assertInsideScreenWidth().performTextInput("minsu")
        rule.onNodeWithContentDescription("비밀번호").assertIsDisplayed().assertInsideScreenWidth().performTextInput("password1")

        // 보기 버튼(48dp 누름 영역)
        rule.onNodeWithContentDescription("비밀번호 표시").assertIsDisplayed().assertInsideScreenWidth()
            .assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp).performClick()
        rule.onNodeWithContentDescription("비밀번호 숨기기").assertIsDisplayed()

        // 탭 버튼(`로그인`)과 제출 버튼(`로그인`) 중 아래쪽이 제출 버튼
        val loginButtons = rule.onAllNodes(hasText("로그인") and hasClickAction())
        val count = loginButtons.fetchSemanticsNodes().size
        assertEquals(2, count)
        val submitButton = loginButtons[1].performScrollTo().assertIsDisplayed().assertIsEnabled().assertInsideScreenWidth()
        rule.assertTextsFit("로그인")
        submitButton.performClick()
        assertEquals(listOf("minsu" to "password1"), logins)
    }

    @Test
    fun register_errorHintsVisibleAndButtonGated() {
        val registered = mutableListOf<List<String>>()
        setAuth(isLoggedIn = false, onRegister = { u, p, n, c -> registered += listOf(u, p, n, c) })

        rule.onNode(hasText("가족 등록") and hasClickAction()).performClick()
        rule.waitForIdle()
        rule.assertTextsFit("닉네임", "가족 등록코드")

        rule.onNodeWithContentDescription("닉네임").performScrollTo().performTextInput("엄마")
        rule.onNodeWithContentDescription("아이디").performScrollTo().performTextInput("a!")
        rule.onNodeWithContentDescription("비밀번호").performScrollTo().performTextInput("short")
        rule.onNodeWithContentDescription("가족 등록코드").performScrollTo().performTextInput("family-code")

        // 오류 문구가 보이고 2.0에서도 잘리지 않음(줄바꿈 허용)
        val idHint = "아이디는 영문·숫자·_·-만 쓸 수 있어요."
        val pwHint = "비밀번호는 8자 이상이어야 해요."
        rule.onNodeWithText(idHint, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
            .assertInsideScreenWidth()
        rule.onNodeWithText(pwHint, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
            .assertInsideScreenWidth()
        val registerButton = button("우리집 계정 등록하기")
        registerButton.performScrollTo().assertIsDisplayed().assertIsNotEnabled().assertInsideScreenWidth()
        registerButton.performClick()
        assertTrue(registered.isEmpty())

        // 고치면 문구가 사라지고 버튼이 켜진다
        rule.onNodeWithContentDescription("아이디").performScrollTo().performTextReplacement("minsu_01")
        rule.onNodeWithContentDescription("비밀번호").performScrollTo().performTextReplacement("password12")
        rule.onNodeWithText(idHint).assertDoesNotExist()
        rule.onNodeWithText(pwHint).assertDoesNotExist()
        registerButton.performScrollTo().assertIsEnabled()
        rule.onNodeWithText("우리집 계정 등록하기", useUnmergedTree = true).assertTextFits()
        registerButton.performClick()
        assertEquals(listOf(listOf("minsu_01", "password12", "엄마", "family-code")), registered)
    }

    @Test
    fun inviteCode_normalizedHintAndJoin() {
        val joined = mutableListOf<String>()
        setAuth(isLoggedIn = true, onJoin = { joined += it })

        rule.onNodeWithText("초대 코드로 참여하기", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            .assertTextFits()
        rule.assertTextsFit("가족이나 룸메이트에게 공유받은 8자리 코드를 입력해주세요.")
        // Phase 235: 가입할 때 쓴 등록코드와 다른 코드라는 안내
        rule.assertTextsFit(com.fridge.manager.ui.main.InviteCodeHelp.DIFFERENT_FROM_REGISTRATION)
        val join = button("가족 공간 참여하기")
        join.performScrollTo().assertIsDisplayed().assertIsNotEnabled().assertInsideScreenWidth()
        rule.onNodeWithContentDescription("초대 코드 붙여넣기").performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth().assertHasClickAction()

        // 헷갈리는 글자(0·1·I·L·O)는 안내 문구
        val field = rule.onNodeWithContentDescription("초대 코드 8자리")
        field.performScrollTo().assertInsideScreenWidth().performTextInput("abcd0efg")
        rule.onNodeWithText(InviteCodeInput.AMBIGUOUS_HINT, useUnmergedTree = true).performScrollTo()
            .assertIsDisplayed().assertTextFits().assertInsideScreenWidth()

        // 띄어쓰기·`-`·소문자를 넣어도 대문자 8자리로 정리돼 참여 요청
        field.performTextReplacement("a7k9-m2pq")
        rule.onNodeWithText(InviteCodeInput.AMBIGUOUS_HINT).assertDoesNotExist()
        join.performScrollTo().assertIsEnabled()
        rule.onNodeWithText("가족 공간 참여하기", useUnmergedTree = true).assertTextFits()
        join.performClick()
        assertEquals(listOf("A7K9M2PQ"), joined)
    }

    // ---------------------------------------------------------------------------------------------
    // 설정 첫 화면 (Phase 149·156)
    // ---------------------------------------------------------------------------------------------

    private fun setSettings(
        memberCount: Int?,
        avoidCount: Int?,
        onOpenMembers: () -> Unit = {},
        onOpenAvoid: () -> Unit = {},
        onOpenPassword: () -> Unit = {},
        onUpdateNotification: ((NotificationSettings) -> NotificationSettings) -> Unit = {},
    ) {
        rule.setScaledContent(fontScale) {
            FamilyAndSettingsScreen(
                nickname = "엄마",
                householdName = "행복한 우리집",
                householdRole = "OWNER",
                memberCount = memberCount,
                regionName = "역삼동",
                preferredMarts = null,
                inviteCode = null,
                activities = emptyList(),
                categories = emptyList(),
                flatLocations = emptyList(),
                activeItems = emptyList(),
                diagnosticLogs = emptyList(),
                notificationSettings = NotificationSettings(enabled = true, alertDays = 3, hour = 9, minute = 0),
                onGenerateInvite = {},
                onUpdateNotificationSettings = onUpdateNotification,
                onUpdateLocationSettings = { _, _, _ -> },
                onUpdateProfile = { _, _, _ -> },
                onCreateCategory = { _, _, _ -> },
                onUpdateCategory = { _, _, _, _ -> },
                onSwapCategoryOrder = { _, _ -> },
                onDeleteCategory = { _, _ -> },
                onCreateLocation = { _, _, _, _ -> },
                onUpdateLocation = { _, _, _, _, _, _ -> },
                onSwapLocationOrder = { _, _ -> },
                onDeleteLocation = { _, _, _, _ -> },
                onClearDiagnosticLogs = {},
                onCopiedMessage = {},
                onLogout = {},
                avoidIngredientCount = avoidCount,
                onOpenAvoidIngredients = onOpenAvoid,
                onOpenMembers = onOpenMembers,
                onOpenPasswordChange = onOpenPassword,
            )
        }
    }

    /** 설정 줄(제목 + 값)이 보이고, 값은 한 줄(넘치면 말줄임)·화면 폭 안이며 줄을 누를 수 있는지. */
    private fun assertSettingsRow(title: String, meta: String?): SemanticsNodeInteraction {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
        val row = rule.onNode(hasText(title) and hasClickAction())
        row.assertIsDisplayed().assertInsideScreenWidth()
        rule.onNodeWithText(title, useUnmergedTree = true).assertTextFits()
        if (meta != null) {
            rule.onNodeWithText(meta, useUnmergedTree = true).assertIsDisplayed().assertInsideScreenWidth()
                .assertSingleLineFitsOrEllipsized()
        }
        return row
    }

    @Test
    fun settings_rowsShowValuesAndOpenSubScreens() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var members = 0
        var avoid = 0
        var password = 0
        setSettings(
            memberCount = 3,
            avoidCount = 2,
            onOpenMembers = { members++ },
            onOpenAvoid = { avoid++ },
            onOpenPassword = { password++ },
        )

        assertSettingsRow("못 먹는 재료", "2개").performClick()
        assertSettingsRow("가족 구성원", "3명").performClick()
        assertSettingsRow("유통기한 알림", "오전 9시 · D-3")
        assertSettingsRow("가족 초대 코드", "발급 · 복사")
        assertSettingsRow("비밀번호 바꾸기", null).performClick()
        assertEquals(1, avoid)
        assertEquals(1, members)
        assertEquals(1, password)
        // 프로필 줄: 가구 이름 · 인원
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("전체"))
        rule.assertTextsFit("엄마", "방장")
    }

    // Phase 236: 알림 시각 칩 6개(7·8·9·12·18·20시)가 큰 글씨·360dp 에서도 줄을 넘겨 화면 폭 안에 보이고 눌린다
    @Test
    fun settings_notificationSheetOffersSixHoursInsideScreenWidth() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var settings = NotificationSettings(enabled = true, alertDays = 3, hour = 9, minute = 30)
        setSettings(memberCount = 3, avoidCount = 2, onUpdateNotification = { change -> settings = change(settings) })

        assertSettingsRow("유통기한 알림", "오전 9시 · D-3").performClick()
        rule.waitForIdle()

        assertEquals(listOf(7, 8, 9, 12, 18, 20), NotificationHourOptions.ALL.map { it.hour })
        NotificationHourOptions.ALL.forEach { option ->
            val chip = rule.onNode(hasText(option.label) and hasClickAction())
            chip.performScrollTo().assertIsDisplayed().assertInsideScreenWidth()
            rule.onNodeWithText(option.label, useUnmergedTree = true).assertTextFits()
            chip.performClick()
            assertEquals(option.hour, settings.hour)
            assertEquals(0, settings.minute)
        }
    }

    @Test
    fun settings_unsetAvoidIngredientsShowsUnset() {
        setSettings(memberCount = 1, avoidCount = 0)
        assertSettingsRow("못 먹는 재료", "미설정")
        assertSettingsRow("가족 구성원", "1명")
    }

    // ---------------------------------------------------------------------------------------------
    // 품목 수정 창 (Phase 132·154·155·157)
    // ---------------------------------------------------------------------------------------------

    private val locations = listOf(
        StorageLocationNode(1, 1, null, "냉장고", "FRIDGE", null, 0, 0, "냉장고"),
        StorageLocationNode(2, 1, 1, "냉장실", "FRIDGE", null, 0, 1, "냉장고 > 냉장실"),
    )

    private fun setEditSheet(expiry: String, onDelete: () -> Unit) {
        val item = FoodItem(
            id = 7,
            householdId = 1,
            locationId = 2,
            locationPath = "냉장고 > 냉장실",
            name = "우유",
            category = "DAIRY",
            quantity = 1.0,
            unit = "개",
            expiryDate = expiry,
            expiryType = "BEST_BEFORE",
            dDay = 10,
            expiryState = ExpiryState.SAFE,
            status = "ACTIVE",
            memo = null,
        )
        rule.setScaledContent(fontScale) {
            ItemEditBottomSheet(
                item = item,
                categories = emptyList(),
                flatLocations = locations,
                onDismiss = {},
                onSave = { _, _ -> },
                lotCallbacks = ItemLotCallbacks(
                    onConsumeLot = { _, _, _, _ -> },
                    onOpenLot = { _, _, _ -> },
                    onUpdateLot = { _, _, _ -> },
                    onDiscardLot = { _, _ -> },
                    onAddLot = { _, _ -> },
                ),
                onDelete = onDelete,
            )
        }
    }

    @Test
    fun itemEdit_dateFieldCalendarAndTwoDigitYearMessage() {
        // `15.01.27`은 2015-01-27 — 두 자리 연도가 1년 넘게 지난 날짜라 받지 않고 네 자리로 안내(Phase 157)
        setEditSheet(expiry = "15.01.27", onDelete = {})

        rule.onNodeWithText("품목 정보 수정", useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        val message = rule.onNodeWithText(ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE, useUnmergedTree = true)
        message.performScrollTo().assertIsDisplayed().assertTextFits().assertInsideScreenWidth()
        // 지우기 버튼
        button("지우기").assertIsDisplayed().assertInsideScreenWidth()
        rule.onNodeWithText("지우기", useUnmergedTree = true).assertTextFits()

        // 달력 버튼: 48dp 누름 영역 → 달력 창 확인·취소
        val calendar = rule.onNode(hasContentDescription(ExpiryDatePicker.OPEN_DESCRIPTION) and hasClickAction())
        calendar.assertIsDisplayed().assertInsideScreenWidth()
            .assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
        calendar.performClick()
        rule.onNode(hasText(ExpiryDatePicker.CONFIRM_LABEL) and hasClickAction()).assertIsDisplayed()
        rule.onNode(hasText(ExpiryDatePicker.CANCEL_LABEL) and hasClickAction()).assertIsDisplayed().performClick()
        rule.onNode(hasText(ExpiryDatePicker.CONFIRM_LABEL) and hasClickAction()).assertDoesNotExist()

        // 묶음 추가 버튼(`유통기한 다른 병 추가`)
        rule.onNode(hasContentDescription(AddLotEntryPolicy.CONTENT_DESCRIPTION) and hasClickAction())
            .performScrollTo().assertIsDisplayed().assertIsEnabled().assertInsideScreenWidth()
        rule.onNodeWithText(AddLotEntryPolicy.LABEL, useUnmergedTree = true).assertTextFits()
    }

    @Test
    fun itemEdit_deleteAsksConfirmThenCallsBack() {
        var deleted = 0
        setEditSheet(expiry = "2027-01-15", onDelete = { deleted++ })
        rule.onNodeWithText(ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE).assertDoesNotExist()

        val delete = button(ItemDeleteText.BUTTON)
        delete.performScrollTo().assertIsDisplayed().assertIsEnabled().assertInsideScreenWidth()
        rule.onNodeWithText(ItemDeleteText.BUTTON, useUnmergedTree = true).assertTextFits()
        // Phase 254: 저장 버튼은 창 아래에 고정돼 내리지 않아도 보인다(스크롤 안에 있지 않아 `performScrollTo` 를 뺌)
        button("수정 내용 저장").assertIsDisplayed().assertInsideScreenWidth()

        // 취소하면 아무 일도 없다
        delete.performClick()
        rule.onNodeWithText(ItemDeleteText.CONFIRM_TITLE, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.assertTextsFit(ItemDeleteText.CONFIRM_BODY)
        button(ItemDeleteText.CANCEL).assertIsDisplayed().assertInsideScreenWidth().performClick()
        rule.onNodeWithText(ItemDeleteText.CONFIRM_TITLE).assertDoesNotExist()
        assertEquals(0, deleted)

        // 확인 창 `삭제` → 콜백 한 번
        delete.performScrollTo().performClick()
        button(ItemDeleteText.CONFIRM_ACTION).assertIsDisplayed().assertInsideScreenWidth().performClick()
        rule.onNodeWithText(ItemDeleteText.CONFIRM_TITLE).assertDoesNotExist()
        assertEquals(1, deleted)
    }
}
