package com.d5rg.musicplayer.parser

import com.d5rg.musicplayer.calibration.CalibrationProfile
import com.d5rg.musicplayer.model.CompiledScore
import com.d5rg.musicplayer.model.CompiledTouchEvent
import com.d5rg.musicplayer.model.HandMode
import com.d5rg.musicplayer.model.KeyMode
import com.d5rg.musicplayer.model.NoteEvent
import com.d5rg.musicplayer.model.PianoScore
import com.d5rg.musicplayer.model.PlaybackConfig
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Real-time musical compiler running locally on Android (< 5ms).
 * Transforms raw NoteEvents + PlaybackConfig + CalibrationProfile into a
 * deterministic 10-finger DOWN/UP touch event timeline with:
 *   - Real-time transposition & automatic optimal-key recommendation
 *   - 36-key (black keys ON) / 21-key (white keys only) folding
 *   - Hand filtering (Both / Right / Left)
 *   - Sustain duration scaling & same-key re-articulation lift gap
 *   - Subtle humanize timing & touch coordinate micro-jitter
 *   - 10-finger voice-stealing guaranteed zero 0ms ghost taps & zero stuck fingers
 */
object ScoreCompiler {

    const val MIDI_MIN = 48 // C3
    const val MIDI_MAX = 83 // B5
    const val MAX_FINGERS = 10
    private val WHITE_PCS = setOf(0, 2, 4, 5, 7, 9, 11)

    fun recommendBestTranspose(notes: List<NoteEvent>, keyMode: KeyMode): Int {
        if (notes.isEmpty()) return 0
        val center = (MIDI_MIN + MIDI_MAX) / 2.0
        var bestShift = 0
        var bestScore = Double.NEGATIVE_INFINITY

        for (shift in -12..12) {
            var inRange = 0
            var whiteMatch = 0
            var distSum = 0.0
            for (n in notes) {
                val m = n.midi + shift
                if (m in MIDI_MIN..MIDI_MAX) inRange++
                if (keyMode == KeyMode.KEYS_21 && ((m % 12) + 12) % 12 in WHITE_PCS) whiteMatch++
                distSum += abs(m - center)
            }
            val score = inRange * 100.0 +
                (if (keyMode == KeyMode.KEYS_21) whiteMatch * 120.0 else 0.0) -
                (distSum / notes.size) -
                0.25 * abs(shift)
            if (score > bestScore) {
                bestScore = score
                bestShift = shift
            }
        }
        return bestShift
    }

    fun foldToRange(midi: Int): Int {
        var m = midi
        while (m < MIDI_MIN) m += 12
        while (m > MIDI_MAX) m -= 12
        return m
    }

    fun compile(
        score: PianoScore,
        config: PlaybackConfig,
        calibration: CalibrationProfile
    ): CompiledScore {
        val effectiveCal = calibration.copy(keyMode = config.keyMode)
        val midiMap = effectiveCal.buildMidiLookup()

        // 1. Hand filtering
        val filtered = score.notes.filter { n ->
            when (config.handMode) {
                HandMode.BOTH -> true
                HandMode.RIGHT -> n.track == 0
                HandMode.LEFT -> n.track != 0
            }
        }
        if (filtered.isEmpty()) {
            return CompiledScore(emptyList(), 0L, 0, 0, 0, 0)
        }

        // 2. Transpose, fold, speed-scale, sustain-scale, optional humanize
        val rng = Random(score.title.hashCode() + config.transpose * 31)
        val timeJitterMs = when (config.humanizeLevel) {
            1 -> 6
            2 -> 12
            else -> 0
        }
        val coordJitter = when (config.humanizeLevel) {
            1 -> 0.0022f
            2 -> 0.0040f
            else -> 0f
        }

        val speed = config.speed.coerceIn(0.4f, 2.0f).toDouble()
        val sustain = config.sustainScale.coerceIn(0.4f, 1.0f).toDouble()
        var foldedCount = 0

        data class MappedNote(
            var startMs: Long,
            var durMs: Int,
            val midi: Int,
            val nx: Float,
            val ny: Float
        )

        val mapped = ArrayList<MappedNote>(filtered.size)
        for (n in filtered) {
            val shifted = n.midi + config.transpose
            val folded = foldToRange(shifted)
            if (folded != shifted) foldedCount++
            val kp = midiMap[folded] ?: continue
            val targetMidi = kp.midi // in 21-key mode, black notes snap to nearest white midi

            val jitterT = if (timeJitterMs > 0) rng.nextInt(-timeJitterMs, timeJitterMs + 1) else 0
            val st = ((n.startMs / speed).roundToLong() + jitterT).coerceAtLeast(0L)
            val dur = ((n.durationMs / speed) * sustain).roundToInt()
                .coerceIn(config.minPressMs, config.maxPressMs)
            val jx = if (coordJitter > 0f) (rng.nextFloat() * 2f - 1f) * coordJitter else 0f
            val jy = if (coordJitter > 0f) (rng.nextFloat() * 2f - 1f) * coordJitter else 0f

            mapped.add(
                MappedNote(
                    startMs = st,
                    durMs = dur,
                    midi = targetMidi,
                    nx = (kp.nx + jx).coerceIn(0.01f, 0.99f),
                    ny = (kp.ny + jy).coerceIn(0.01f, 0.99f)
                )
            )
        }

        // 3. Deduplicate simultaneous identical keys & enforce same-key re-articulation gap
        val byMidi = mapped.groupBy { it.midi }
        val cleaned = ArrayList<MappedNote>(mapped.size)
        val gapMs = config.rearticulateGapMs.coerceIn(15, 120)

        for ((_, list) in byMidi) {
            val sorted = list.sortedWith(compareBy<MappedNote> { it.startMs }.thenByDescending { it.durMs })
            val deduped = ArrayList<MappedNote>(sorted.size)
            for (item in sorted) {
                val prev = deduped.lastOrNull()
                if (prev != null && abs(item.startMs - prev.startMs) < 25L) {
                    prev.durMs = maxOf(prev.durMs, item.durMs)
                } else {
                    deduped.add(item)
                }
            }
            for (i in deduped.indices) {
                val curr = deduped[i]
                if (i + 1 < deduped.size) {
                    val nextStart = deduped[i + 1].startMs
                    val maxEnd = nextStart - gapMs
                    if (curr.startMs + curr.durMs > maxEnd) {
                        val trimmed = (maxEnd - curr.startMs).toInt()
                        curr.durMs = trimmed.coerceAtLeast(20)
                        if (curr.startMs + curr.durMs > nextStart - 15L) {
                            curr.durMs = (nextStart - 15L - curr.startMs).toInt().coerceAtLeast(15)
                        }
                    }
                }
                cleaned.add(curr)
            }
        }
        cleaned.sortWith(compareBy<MappedNote> { it.startMs }.thenBy { it.midi })

        // 4. Deterministic 10-finger DOWN/UP timeline compilation
        data class Edge(val tMs: Long, val order: Int, val isDown: Boolean, val idx: Int)
        val edges = ArrayList<Edge>(cleaned.size * 2)
        for (i in cleaned.indices) {
            val n = cleaned[i]
            edges.add(Edge(n.startMs, 1, true, i))
            edges.add(Edge(n.startMs + n.durMs, 0, false, i))
        }
        edges.sortWith(compareBy<Edge> { it.tMs }.thenBy { it.order }.thenBy { it.idx })

        val freePointers = ArrayList((0 until MAX_FINGERS).toList())
        val activeByNote = HashMap<Int, Int>() // noteIdx -> pid
        val activeByMidi = HashMap<Int, Int>() // midi -> noteIdx
        val activeOrder = ArrayList<Triple<Long, Int, Int>>() // (startT, noteIdx, pid)

        val outEvents = ArrayList<CompiledTouchEvent>(edges.size)
        var peakPoly = 0
        var voiceSteals = 0

        fun emitUp(tMs: Long, noteIdx: Int) {
            val pid = activeByNote.remove(noteIdx) ?: return
            val n = cleaned[noteIdx]
            if (activeByMidi[n.midi] == noteIdx) activeByMidi.remove(n.midi)
            activeOrder.removeAll { it.second == noteIdx }
            freePointers.add(pid)
            freePointers.sort()
            outEvents.add(CompiledTouchEvent(tMs, false, pid, n.midi, n.nx, n.ny))
        }

        for (e in edges) {
            val n = cleaned[e.idx]
            if (!e.isDown) {
                emitUp(e.tMs, e.idx)
            } else {
                val prevIdx = activeByMidi[n.midi]
                if (prevIdx != null) {
                    if (cleaned[prevIdx].startMs < e.tMs) emitUp(e.tMs, prevIdx) else continue
                }
                if (freePointers.isEmpty()) {
                    val stealable = activeOrder.firstOrNull { it.first < e.tMs }
                    if (stealable == null) {
                        voiceSteals++
                        continue
                    }
                    emitUp(e.tMs, stealable.second)
                    voiceSteals++
                }
                val pid = freePointers.removeAt(0)
                activeByNote[e.idx] = pid
                activeByMidi[n.midi] = e.idx
                activeOrder.add(Triple(e.tMs, e.idx, pid))
                if (activeByNote.size > peakPoly) peakPoly = activeByNote.size
                outEvents.add(CompiledTouchEvent(e.tMs, true, pid, n.midi, n.nx, n.ny))
            }
        }

        val totalDur = cleaned.maxOfOrNull { it.startMs + it.durMs } ?: 0L
        return CompiledScore(
            events = outEvents,
            durationMs = totalDur,
            activeNoteCount = cleaned.size,
            peakPolyphony = peakPoly,
            foldedNotes = foldedCount,
            voiceSteals = voiceSteals
        )
    }
}
