package com.example.gameai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class GameClickerService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { instance = null; super.onDestroy() }

    suspend fun click(x: Float, y: Float) = gesture(x, y, x, y, 120)
    suspend fun swipe(x: Float, y: Float, endX: Float, endY: Float) = gesture(x, y, endX, endY, 300)

    private suspend fun gesture(x: Float, y: Float, ex: Float, ey: Float, ms: Long): Boolean =
        suspendCancellableCoroutine { c ->
            val path = Path().apply {
                moveTo(x.coerceAtLeast(0f), y.coerceAtLeast(0f))
                if (x != ex || y != ey) lineTo(ex.coerceAtLeast(0f), ey.coerceAtLeast(0f))
            }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { c.resume(true) }
                override fun onCancelled(d: GestureDescription?) { c.resume(false) }
            }, null)
            if (!sent) c.resume(false)
        }

    companion object { var instance: GameClickerService? = null }
}
