package com.fridge.manager.ui.main

import androidx.compose.runtime.saveable.SaverScope
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.ResolvedItemImport
import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.model.MenuRecommendation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Phase 94: 무료 AI 초기화 시각 문구, 메뉴 입력 저장 변환, 등록 초안 저장, 진행 중 추천 복원, 늦은 목록 합치기. */
class Phase94PoliciesTest {

    private val saverScope = SaverScope { true }

    // ── 무료 AI 초기화 시각 ──

    @Test
    fun `무료 AI가 없을 때 초기화 시각을 함께 보여 준다`() {
        val now = Instant.parse("2026-12-15T03:00:00Z") // KST 12:00
        val label = AiUsageLogic.formatResetKst("2026-12-15T06:00:00Z", now)
        assertEquals("사용 가능한 무료 AI가 없어요 · 오늘 오후 3:00 초기화", NoFreeAiNotice.text(label))
        assertEquals("사용 가능한 무료 AI가 없어요.", NoFreeAiNotice.text(null))
        assertEquals("사용 가능한 무료 AI가 없어요.", NoFreeAiNotice.text("  "))
    }

    // ── 메뉴 추천 입력 저장 변환 ──

    @Test
    fun `고른 재료 id 와 GPS 좌표는 저장 뒤 그대로 되살린다`() {
        val saved = with(SelectedIdsSaver) { saverScope.save(listOf(3L, 1L, 2L)) }
        assertArrayEquals(longArrayOf(3L, 1L, 2L), saved)
        assertEquals(listOf(3L, 1L, 2L), SelectedIdsSaver.restore(saved!!))

        val coords = with(GpsCoordsSaver) { saverScope.save(37.5 to 127.0) }
        assertEquals(37.5 to 127.0, GpsCoordsSaver.restore(coords!!))
        assertNull(with(GpsCoordsSaver) { saverScope.save(null) })
        assertNull(GpsCoordsSaver.restore(doubleArrayOf(1.0)))
    }

    // ── 등록 초안 저장 ──

    private fun draft() = AddItemDraftState(today = { LocalDate.of(2026, 12, 15) })

    private fun import(name: String) = ResolvedItemImport(
        name = name,
        categoryCode = "DAIRY",
        locationId = 5L,
        quantity = 2.0,
        unit = "팩",
        expiryType = "USE_BY",
        expiryDate = "2026-12-20",
        memo = "메모 $name",
    )

    @Test
    fun `초안은 답변 글·대기열·입력값을 저장하고 사진은 빼고 되살린다`() {
        val source = draft()
        source.loadImports(listOf(import("우유"), import("치즈"), import("요거트")))
        source.importText = "붙여 넣은 답변"
        source.memo = "고친 메모"
        source.extraLots = listOf(LotDraftRow(1.0, "2026-12-30"))
        source.defaultLocationId = 9L
        source.photos = CompressedItemPhotos(ByteArray(10), ByteArray(5))

        val encoded = AddItemDraftSaved.encode(source.toSnapshot())
        assertNotNull(encoded)
        assertFalse(encoded!!.contains("detailBytes"))

        val restored = draft()
        restored.restoreFrom(AddItemDraftSaved.decode(encoded)!!)

        assertEquals("우유", restored.name)
        assertEquals("고친 메모", restored.memo)
        assertEquals("붙여 넣은 답변", restored.importText)
        assertEquals(listOf("치즈", "요거트"), restored.importQueue.map { it.name })
        assertEquals(listOf(LotDraftRow(1.0, "2026-12-30")), restored.extraLots)
        assertEquals(9L, restored.defaultLocationId)
        assertEquals("2026-12-20", restored.expiryDate)
        assertTrue(restored.unitEdited)
        assertNull(restored.photos)
        // 가져온 뒤 고친 것(메모·묶음)은 되살린 뒤에도 고친 것으로 본다
        assertTrue(restored.hasEditsSinceImport)
        assertTrue(restored.advanceImportQueue())
        assertEquals("치즈", restored.name)
        assertFalse(restored.hasEditsSinceImport)
    }

    @Test
    fun `저장 크기를 넘으면 답변 글과 대기열을 빼고, 그래도 넘으면 저장하지 않는다`() {
        val source = draft()
        source.name = "두부"
        source.importText = "가".repeat(200)
        source.importQueue = listOf(import("우유"))

        val trimmed = AddItemDraftSaved.encode(source.toSnapshot(), maxBytes = 400)
        assertNotNull(trimmed)
        val decoded = AddItemDraftSaved.decode(trimmed)!!
        assertEquals("두부", decoded.name)
        assertEquals("", decoded.importText)
        assertTrue(decoded.importQueue.isEmpty())

        assertNull(AddItemDraftSaved.encode(source.toSnapshot(), maxBytes = 10))
    }

    @Test
    fun `깨진 저장 값은 무시한다`() {
        assertNull(AddItemDraftSaved.decode(null))
        assertNull(AddItemDraftSaved.decode(""))
        assertNull(AddItemDraftSaved.decode("{not json"))
    }

    // ── 진행 중 추천 복원 ──

    @Test
    fun `하루가 지난 기억은 버리고 같은 가구일 때만 자동으로 이어서 확인한다`() {
        val now = 10_000_000_000L
        assertTrue(PendingMenuRestorePolicy.isFresh(now - 60_000, now))
        assertFalse(PendingMenuRestorePolicy.isFresh(now - PendingMenuRestorePolicy.MAX_AGE_MS - 1, now))
        assertFalse(PendingMenuRestorePolicy.isFresh(now + 60_000, now))

        assertTrue(PendingMenuRestorePolicy.shouldAutoResume(1L, 1L, isGenerating = false))
        assertFalse(PendingMenuRestorePolicy.shouldAutoResume(1L, 2L, isGenerating = false))
        assertFalse(PendingMenuRestorePolicy.shouldAutoResume(1L, null, isGenerating = false))
        assertFalse(PendingMenuRestorePolicy.shouldAutoResume(1L, 1L, isGenerating = true))
    }

    // ── 늦은 목록 합치기 ──

    private fun rec(id: Long, status: String = "SUCCEEDED") = MenuRecommendation(
        id = id,
        householdId = 1L,
        modelName = "m",
        status = status,
        resolvedRegion = "서울",
        menus = emptyList(),
        createdAt = "2026-12-15T00:00:00Z",
    )

    @Test
    fun `새로고침 시작 뒤 끝난 추천이 늦은 응답에 없으면 남긴다`() {
        val freshness = MenuListFreshness()
        val token = freshness.requestToken()
        // 응답이 오기 전에 추천 3이 성공으로 끝남
        freshness.markCompleted(3L)
        val held = listOf(rec(3L), rec(2L), rec(1L))
        val staleResponse = listOf(rec(2L), rec(1L))

        assertEquals(listOf(3L, 2L, 1L), freshness.merge(staleResponse, held, token).map { it.id })
    }

    @Test
    fun `새로고침 전에 끝난 추천이나 응답에 이미 있으면 서버 목록을 그대로 쓴다`() {
        val freshness = MenuListFreshness()
        freshness.markCompleted(3L)
        val token = freshness.requestToken()
        val held = listOf(rec(3L), rec(2L))

        // 요청 전에 끝난 추천은 서버 목록을 따른다(다른 사람이 지웠거나 날짜가 바뀐 경우)
        assertEquals(listOf(2L), freshness.merge(listOf(rec(2L)), held, token).map { it.id })

        val token2 = freshness.requestToken()
        freshness.markCompleted(4L)
        val held2 = listOf(rec(4L), rec(2L))
        assertEquals(listOf(4L, 2L), freshness.merge(listOf(rec(4L), rec(2L)), held2, token2).map { it.id })

        // 가구 전환·로그아웃 뒤에는 기록을 지운다
        freshness.reset()
        assertEquals(listOf(2L), freshness.merge(listOf(rec(2L)), held2, token2).map { it.id })
    }
}
