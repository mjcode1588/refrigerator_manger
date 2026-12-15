package com.fridge.manager.domain.shopping

/**
 * Phase 107: 장보기 체크 연타 — 기기(화면)에는 누르는 즉시 반영하고, 서버 보내기만 품목별로 차례대로 한다.
 *
 * 보낼 값은 누를 때 정한다. 기기 행은 앞선 탭이 이미 바꿔 두었으므로 그 최신 상태의 반대를 보낸다.
 * 행을 찾지 못하면(드물게 화면만 남은 경우) 화면에서 본 상태의 반대.
 */
object PurchaseToggleDecision {
    fun nextPurchased(localPurchased: Boolean?, shownPurchased: Boolean): Boolean =
        !(localPurchased ?: shownPurchased)
}

/**
 * Phase 107: 한 품목에 대해 아직 결과가 나지 않은 체크 요청들을 추적해, 요청이 끝났을 때 기기 행을 어떻게 할지 정한다.
 *
 * - 탭마다 [begin] 으로 번호를 받는다. 가장 나중 번호가 그 품목의 "최신 탭"이다.
 * - 기준 값(baseline): 결과가 나지 않은 요청이 없던 때의 행. 서버가 받아 준 요청([onSent])·대기 체크 전송
 *   ([confirmedByFlush])이 있으면 그 값으로 바뀐다. 거절되면 바뀌지 않는다.
 * - 받아 줌: 최신 탭의 요청이면 서버 응답을 행에 쓴다. 더 나중 탭이 있으면 행을 건드리지 않는다(그 탭 값이 화면에 남음).
 * - 거절: 최신 탭의 요청이면 기준 값(마지막으로 서버가 받은 상태)으로 되돌린다. 더 나중 탭이 있으면 그대로 둔다 —
 *   첫 요청의 실패가 두 번째 탭이 바꾼 값을 덮어쓰지 않는다.
 * - 연결 문제(대기)·지워진 품목·취소: 행은 그대로 두고 요청만 끝낸다.
 *
 * 스레드 안전하지 않으므로 호출하는 쪽이 하나의 잠금 안에서 부른다. [T] 는 기기 행 타입.
 */
class PurchaseToggleTracker<T> {
    private class Entry<T>(var baseline: T?) {
        var latest = 0L
        var unresolved = 0
    }

    private val entries = HashMap<Long, Entry<T>>()
    private var nextToken = 0L

    /** 탭 하나를 시작한다. [current] 는 이 탭이 바꾸기 전의 행. 이 요청의 번호를 돌려준다. */
    fun begin(id: Long, current: T?): Long {
        val entry = entries.getOrPut(id) { Entry(current) }
        val token = ++nextToken
        entry.latest = token
        entry.unresolved++
        return token
    }

    /** 서버가 받아 줌. 서버 응답을 행에 써야 하면(최신 탭) `true`. */
    fun onSent(id: Long, token: Long, confirmed: T): Boolean {
        val entry = entries[id] ?: return true
        entry.baseline = confirmed
        val isLatest = entry.latest == token
        finish(id, entry)
        return isLatest
    }

    /** 서버가 거절함. 되돌릴 행(최신 탭이고 기준 값이 있을 때)을 돌려주고, 그대로 둘 때는 `null`. */
    fun onRejected(id: Long, token: Long): T? {
        val entry = entries[id] ?: return null
        val restore = entry.baseline.takeIf { entry.latest == token }
        finish(id, entry)
        return restore
    }

    /** 연결 문제로 대기에 남음·지워진 품목·취소 — 행은 그대로 두고 요청만 끝낸다. */
    fun onLeft(id: Long) {
        val entry = entries[id] ?: return
        finish(id, entry)
    }

    /** 대기 체크 전송이 서버에 받아들여졌을 때 기준 값을 맞춘다(추적 중인 품목만). */
    fun confirmedByFlush(id: Long, update: (T) -> T) {
        val entry = entries[id] ?: return
        entry.baseline = entry.baseline?.let(update)
    }

    /** 결과가 나지 않은 요청이 있는 품목 수(테스트용). */
    fun activeCount(): Int = entries.size

    private fun finish(id: Long, entry: Entry<T>) {
        entry.unresolved--
        if (entry.unresolved <= 0) entries.remove(id)
    }
}
