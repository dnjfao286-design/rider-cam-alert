package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.7 공유 카메라 로컬 숨김(내 기기에서만) 순수 로직 단위 테스트.
 *  - 숨긴 id 는 지도·알림 판정용 visible() 에서 빠지고, 다른 사람 카메라는 그대로 남는다.
 *  - 숨긴 카메라 목록(hiddenCams)은 서버 목록 순서를 유지한다.
 *  - 서버에서 사라진 카메라의 숨김 id 는 prune 으로 정리된다.
 *  - 숨긴 카메라가 내장 카메라를 대체하던 카메라(replaces_builtin_key)면,
 *    visible() 목록에서 빠지므로 AlertEngine 이 내장 카메라를 더 억제하지 않는다(내장 자동 복귀).
 */
class SharedVisibilityTest {

    // 배명사거리 내장 후면 카메라 자리
    private val bLat = 37.50245
    private val bLng = 127.09706

    // c1: 배명사거리 위 "북쪽(0°)" 공유 후면 카메라 — 이 테스트의 주인공
    private val c1 = SharedCam(
        id = "11111111-1111-1111-1111-111111111111",
        lat = bLat, lng = bLng, camType = "rear", headingDeg = 0,
        directionLabel = "북쪽 방향", memo = "테스트 c1", reporter = "다른 라이더"
    )

    // c2: 멀리 떨어진 양방향 공유 카메라(알림 판정에 끼어들지 않음)
    private val c2 = SharedCam(
        id = "22222222-2222-2222-2222-222222222222",
        lat = 37.51000, lng = 127.10000, camType = "rear", headingDeg = null,
        directionLabel = "양방향", memo = "테스트 c2", reporter = "또 다른 라이더"
    )

    // c3: 배명사거리 내장 카메라를 대체하는(replaces_builtin_key) 공유 카메라 — 동쪽(90°)이라 0° 주행엔 안 울림
    private val c3 = SharedCam(
        id = "33333333-3333-3333-3333-333333333333",
        lat = 37.50300, lng = 127.09800, camType = "rear", headingDeg = 90,
        directionLabel = "동쪽 방향", memo = "테스트 c3", reporter = "또 다른 라이더",
        replacesBuiltinKey = "rear:37.50245,127.09706"
    )

    private val all = listOf(c1, c2, c3)

    @Test
    fun visibleWithoutHiddenReturnsAll() {
        assertEquals(all, SharedVisibility.visible(all, emptySet()))
    }

    @Test
    fun visibleRemovesOnlyHiddenId() {
        val out = SharedVisibility.visible(all, setOf(c2.id))
        assertEquals(listOf(c1.id, c3.id), out.map { it.id })
        assertFalse(out.any { it.id == c2.id })
    }

    @Test
    fun hiddenCamsKeepsServerOrderAndOnlyHidden() {
        val out = SharedVisibility.hiddenCams(all, setOf(c3.id, c1.id))
        assertEquals(listOf(c1.id, c3.id), out.map { it.id })
        assertTrue(SharedVisibility.hiddenCams(all, emptySet()).isEmpty())
    }

    @Test
    fun hiddenUnknownIdDoesNotAppearInHiddenCams() {
        val out = SharedVisibility.hiddenCams(all, setOf("dead-id"))
        assertTrue(out.isEmpty())
    }

    @Test
    fun pruneDropsIdsNoLongerOnServer() {
        val pruned = SharedVisibility.prune(setOf(c3.id, "dead-id"), all)
        assertEquals(setOf(c3.id), pruned)
        assertEquals(emptySet<String>(), SharedVisibility.prune(emptySet(), all))
    }

    @Test
    fun hideAndUnhideAreIdempotent() {
        var hidden = SharedVisibility.hide(emptySet(), c1.id)
        assertEquals(setOf(c1.id), hidden)
        hidden = SharedVisibility.hide(hidden, c1.id)
        assertEquals(setOf(c1.id), hidden)
        hidden = SharedVisibility.hide(hidden, "   ")
        assertEquals(setOf(c1.id), hidden)
        hidden = SharedVisibility.unhide(hidden, c1.id)
        assertTrue(hidden.isEmpty())
        hidden = SharedVisibility.unhide(hidden, "not-there")
        assertTrue(hidden.isEmpty())
    }

    @Test
    fun hidingReplacingCamRestoresBuiltin() {
        val onlyReplacing = listOf(c3)
        // 숨기기 전: replaces_builtin_key 가 있는 공유 카메라가 내장 카메라를 거리 무관하게 억제한다.
        assertTrue(
            AlertEngine.isSuppressedByShared(
                bLat, bLng, onlyReplacing, true, false,
                builtinKey = "rear:37.50245,127.09706"
            )
        )
        // 숨긴 뒤: visible 목록에서 빠지므로 내장 카메라가 다시 알림 대상이 된다.
        val visible = SharedVisibility.visible(onlyReplacing, setOf(c3.id))
        assertTrue(visible.isEmpty())
        assertFalse(
            AlertEngine.isSuppressedByShared(
                bLat, bLng, visible, true, false,
                builtinKey = "rear:37.50245,127.09706"
            )
        )
    }

    @Test
    fun hiddenCamExcludedFromAlertEvaluation() {
        // c1 바로 20m 남쪽에서 북쪽(0°)으로 시속 40km — 숨기기 전에는 c1 이 울린다.
        val riderLat = bLat - 0.00018
        AlertEngine.reset()
        val before = AlertEngine.evaluateShared(
            System.currentTimeMillis(), riderLat, bLng, 0.0, 11.0f, 50,
            SharedVisibility.visible(all, emptySet()), true, false
        )
        assertTrue(before != null)
        assertTrue(before!!.message.contains("북쪽 방향"))

        // c1 을 숨기면 같은 위치·속도에서 아무 알림도 없다(내장 대체 c3 는 90°라 안 울림, c2 는 멀리).
        AlertEngine.reset()
        val after = AlertEngine.evaluateShared(
            System.currentTimeMillis(), riderLat, bLng, 0.0, 11.0f, 50,
            SharedVisibility.visible(all, setOf(c1.id)), true, false
        )
        assertNull(after)
    }
}
