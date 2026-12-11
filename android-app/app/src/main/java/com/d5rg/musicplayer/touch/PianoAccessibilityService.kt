package com.d5rg.musicplayer.touch

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import com.d5rg.musicplayer.model.CompiledTouchEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Built-in zero-Shizuku fallback touch engine using Android AccessibilityService
 * + StrokeDescription.continueStroke() continuous multi-touch chaining.
 */
class PianoAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: PianoAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: we never read window content.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun tapPoint(x: Float, y: Float, durationMs: Long = 160L) {
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.5f, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(25L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchSync(gesture)
    }

    /**
     * Play a pre-compiled event list starting from [startFromMs] using chained
     * continueStroke() time slices so held bass notes remain pressed while melody moves.
     */
    fun playEvents(
        events: List<CompiledTouchEvent>,
        startFromMs: Long,
        screenW: Float,
        screenH: Float,
        stopFlag: AtomicBoolean,
        pauseFlag: AtomicBoolean,
        onProgressMs: (Long) -> Unit
    ) {
        val filtered = events.filter { it.tMs >= startFromMs }
        if (filtered.size < 2) return

        val times = filtered.map { it.tMs }.distinct().sorted()
        val byTime = filtered.groupBy { it.tMs }
        val active = LinkedHashMap<Int, Pair<Float, Float>>()
        var prevStrokes = HashMap<Int, GestureDescription.StrokeDescription>()

        for (i in 0 until times.size - 1) {
            if (stopFlag.get() || pauseFlag.get()) break
            val t0 = times[i]
            val t1 = times[i + 1]
            val dur = (t1 - t0).coerceAtLeast(1L)

            val evs0 = byTime[t0].orEmpty()
            val startedHere = HashSet<Int>()
            for (e in evs0) if (!e.isDown) active.remove(e.pointerId)
            for (e in evs0) if (e.isDown) {
                active[e.pointerId] = (e.nx * screenW).coerceIn(1f, screenW - 2f) to
                    (e.ny * screenH).coerceIn(1f, screenH - 2f)
                startedHere.add(e.pointerId)
            }

            val endingAtT1 = byTime[t1].orEmpty().filter { !it.isDown }.map { it.pointerId }.toSet()
            onProgressMs(t0)

            if (active.isEmpty()) {
                prevStrokes.clear()
                sleepInterruptible(dur, stopFlag, pauseFlag)
                continue
            }

            val builder = GestureDescription.Builder()
            val nextStrokes = HashMap<Int, GestureDescription.StrokeDescription>()
            var added = 0
            for ((pid, pt) in active) {
                if (added >= 10) break
                val willContinue = !endingAtT1.contains(pid) && !stopFlag.get() && !pauseFlag.get()
                val path = Path().apply {
                    moveTo(pt.first, pt.second)
                    lineTo(pt.first + 0.5f, pt.second)
                }
                val prev = prevStrokes[pid]
                val stroke = if (!startedHere.contains(pid) && prev != null) {
                    prev.continueStroke(path, 0L, dur, willContinue)
                } else {
                    GestureDescription.StrokeDescription(path, 0L, dur, willContinue)
                }
                builder.addStroke(stroke)
                if (willContinue) nextStrokes[pid] = stroke
                added++
            }
            prevStrokes = nextStrokes
            dispatchSync(builder.build())
        }
    }

    private fun sleepInterruptible(ms: Long, stopFlag: AtomicBoolean, pauseFlag: AtomicBoolean) {
        var remain = ms
        while (remain > 0 && !stopFlag.get() && !pauseFlag.get()) {
            val step = remain.coerceAtMost(40L)
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                break
            }
            remain -= step
        }
    }

    private fun dispatchSync(gesture: GestureDescription): Boolean {
        val latch = CountDownLatch(1)
        val ok = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            },
            null
        )
        if (!ok) return false
        latch.await(15, TimeUnit.SECONDS)
        return true
    }
}
