package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.fridge.manager.domain.item.NoLabelExpiry
import com.fridge.manager.domain.item.NoLabelExpiryMode
import com.fridge.manager.ui.components.NoLabelExpiryOptions
import com.fridge.manager.ui.components.NoLabelExpiryPreferences
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/** Phase 169: 기한 표시가 없는 식재료 설정(방법·일수·산 날짜)을 글꼴 1.0·2.0에서 눌러 본다. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase169NoLabelExpiryScreenTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private val today = LocalDate.of(2026, 12, 22)

    @Test
    fun choosesDaysAndRemembersThem() {
        val state = mutableStateOf(NoLabelExpiry(NoLabelExpiryMode.AI_SEARCH, today))
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                NoLabelExpiryOptions(value = state.value, today = today, onChange = { state.value = it })
            }
        }
        rule.onNodeWithText("AI가 찾기").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText("산 날짜: 오늘").performScrollTo().assertIsDisplayed()

        rule.onNodeWithText("며칠로 정하기").performScrollTo().performClick()
        rule.onNodeWithText("14일").performScrollTo().performClick()
        rule.onNodeWithText("산 날짜부터 14일 뒤(2027-01-05)로 채워요.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("며칠까지 먹기").performScrollTo().performTextReplacement("10")
        assertEquals(NoLabelExpiry(NoLabelExpiryMode.DAYS, today, 10), state.value)
        // 잘못 적으면 마지막 올바른 값을 쓴다고 알린다
        rule.onNodeWithText("며칠까지 먹기").performTextReplacement("0")
        assertEquals(10, state.value.days)
        rule.onNodeWithText("1~730 사이로 적어 주세요. 지금은 10일로 보내요.", useUnmergedTree = true).assertExists()

        val context = RuntimeEnvironment.getApplication()
        NoLabelExpiryPreferences.save(context, state.value.copy(purchaseDate = today.minusDays(3)))
        assertEquals(state.value, NoLabelExpiryPreferences.load(context, today))

        rule.onNodeWithText("비워 두기").performScrollTo().performClick()
        rule.onNodeWithText("산 날짜: 오늘").assertDoesNotExist()
    }
}
