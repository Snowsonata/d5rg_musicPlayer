package com.d5rg.musicplayer

import android.annotation.SuppressLint
import android.graphics.PointF
import android.hardware.input.InputManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * Shizuku UserService running as UID 2000 (shell).
 * Injects true 10-finger independent MotionEvent sequences via
 * InputManagerGlobal (Android 14/15/16) with fallback to InputManager (Android 10-13).
 */
class TouchInjectorService : ITouchInjectorService.Stub() {

    companion object {
        private const val TAG = "D5RGTouchInjector"
        private const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
    }

    private val lock = Any()
    private val activePointers = LinkedHashMap<Int, PointF>()
    private var downTime: Long = 0L

    private val inputManagerInstance: Any by lazy { resolveInputManager() }
    private val injectMethod: Method by lazy {
        inputManagerInstance.javaClass.getMethod(
            "injectInputEvent",
            InputEvent::class.java,
            Int::class.javaPrimitiveType
        )
    }

    @SuppressLint("PrivateApi")
    private fun resolveInputManager(): Any {
        try {
            val cls = Class.forName("android.hardware.input.InputManagerGlobal")
            val inst = cls.getMethod("getInstance").invoke(null)
            if (inst != null) return inst
        } catch (t: Throwable) {
            Log.w(TAG, "InputManagerGlobal fallback: ${t.message}")
        }
        return requireNotNull(InputManager::class.java.getMethod("getInstance").invoke(null)) {
            "Cannot acquire InputManager instance"
        }
    }

    override fun pointerDown(pointerId: Int, x: Float, y: Float) {
        synchronized(lock) {
            if (activePointers.containsKey(pointerId)) pointerUpLocked(pointerId)
            val now = SystemClock.uptimeMillis()
            val wasEmpty = activePointers.isEmpty()
            if (wasEmpty) downTime = now
            activePointers[pointerId] = PointF(x, y)

            val idx = activePointers.keys.indexOf(pointerId)
            val action = if (wasEmpty) {
                MotionEvent.ACTION_DOWN
            } else {
                MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            }
            injectLocked(action, now)
        }
    }

    override fun pointerUp(pointerId: Int) {
        synchronized(lock) { pointerUpLocked(pointerId) }
    }

    private fun pointerUpLocked(pointerId: Int) {
        if (!activePointers.containsKey(pointerId)) return
        val now = SystemClock.uptimeMillis()
        val idx = activePointers.keys.indexOf(pointerId)
        val action = if (activePointers.size == 1) {
            MotionEvent.ACTION_UP
        } else {
            MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        }
        injectLocked(action, now)
        activePointers.remove(pointerId)
    }

    override fun releaseAll() {
        synchronized(lock) {
            for (pid in activePointers.keys.toList()) pointerUpLocked(pid)
        }
    }

    private fun injectLocked(action: Int, eventTime: Long) {
        val count = activePointers.size
        if (count == 0) return
        val props = Array(count) { MotionEvent.PointerProperties() }
        val coords = Array(count) { MotionEvent.PointerCoords() }
        var i = 0
        for ((pid, pt) in activePointers) {
            props[i].id = pid
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER
            coords[i].x = pt.x
            coords[i].y = pt.y
            coords[i].pressure = 1.0f
            coords[i].size = 0.25f
            i++
        }
        val ev = MotionEvent.obtain(
            downTime, eventTime, action, count, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            injectMethod.invoke(inputManagerInstance, ev, INJECT_INPUT_EVENT_MODE_ASYNC)
        } catch (t: Throwable) {
            Log.e(TAG, "injectInputEvent failed: ${t.message}", t)
        } finally {
            ev.recycle()
        }
    }

    override fun getUid(): Int = Process.myUid()

    override fun destroy() {
        releaseAll()
        exitProcess(0)
    }
}
