package com.d5rg.musicplayer.calibration

import com.d5rg.musicplayer.model.KeyMode
import com.d5rg.musicplayer.model.KeyPoint
import kotlin.math.abs

/**
 * Universal affine 36-key / 21-key layout model for Identity V piano.
 *
 * Calibrated from just TWO anchor points on ANY phone or tablet:
 *   - (low1X, low1Y)  = center of bottom-left Low 1 (C3)
 *   - (high7X, high7Y) = center of top-right High 7 (B5)
 *
 * Defaults are pre-verified on Samsung Galaxy S25+ (19.5:9, 3120x1440 / 2340x1080).
 */
data class CalibrationProfile(
    val low1X: Float = 0.167829f,
    val low1Y: Float = 0.878390f,
    val high7X: Float = 0.829771f,
    val high7Y: Float = 0.530085f,
    val blackOffsetRatio: Float = 0.51f,
    val keyMode: KeyMode = KeyMode.KEYS_36
) {
    companion object {
        val S25_PLUS_DEFAULT = CalibrationProfile()

        private val WHITE_OFFSETS = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        private val BLACK_SLOTS = listOf(
            Triple("#1", 0.5f, 1),
            Triple("#2", 1.5f, 3),
            Triple("#4", 3.5f, 6),
            Triple("#5", 4.5f, 8),
            Triple("#6", 5.5f, 10)
        )
        // Map semitone (0..11) to nearest white semitone for 21-key mode
        private val NEAREST_WHITE = intArrayOf(0, 0, 2, 4, 4, 5, 5, 7, 7, 9, 11, 11)

        fun fromTwoPoints(
            low1X: Float,
            low1Y: Float,
            high7X: Float,
            high7Y: Float,
            current: CalibrationProfile = S25_PLUS_DEFAULT
        ): CalibrationProfile {
            // Ensure proper orientation even if user tapped top-right before bottom-left
            val minX = minOf(low1X, high7X).coerceIn(0.02f, 0.45f)
            val maxX = maxOf(low1X, high7X).coerceIn(0.55f, 0.98f)
            val topY = minOf(low1Y, high7Y).coerceIn(0.15f, 0.70f)
            val botY = maxOf(low1Y, high7Y).coerceIn(0.55f, 0.97f)
            return current.copy(
                low1X = minX,
                low1Y = botY,
                high7X = maxX,
                high7Y = topY
            )
        }
    }

    fun nudge(dx: Float, dy: Float): CalibrationProfile = copy(
        low1X = (low1X + dx).coerceIn(0.02f, 0.48f),
        high7X = (high7X + dx).coerceIn(0.52f, 0.98f),
        low1Y = (low1Y + dy).coerceIn(0.45f, 0.98f),
        high7Y = (high7Y + dy).coerceIn(0.12f, 0.78f)
    )

    fun scale(scaleX: Float, scaleY: Float): CalibrationProfile {
        val cx = (low1X + high7X) / 2f
        val cy = (low1Y + high7Y) / 2f
        val halfW = ((high7X - low1X) / 2f) * scaleX
        val halfH = ((low1Y - high7Y) / 2f) * scaleY
        return copy(
            low1X = (cx - halfW).coerceIn(0.02f, 0.46f),
            high7X = (cx + halfW).coerceIn(0.54f, 0.98f),
            high7Y = (cy - halfH).coerceIn(0.12f, 0.75f),
            low1Y = (cy + halfH).coerceIn(0.50f, 0.98f)
        )
    }

    /**
     * Generate all 36 keys (or 21 white keys if KEYS_21).
     */
    fun buildKeys(): List<KeyPoint> {
        val dx = (high7X - low1X) / 6f
        val dy = (low1Y - high7Y) / 2f
        val octaves = listOf(
            Triple(0, 72, "+"), // High C5..B5 (row 0 = top)
            Triple(1, 60, ""),  // Mid  C4..B4 (row 1 = mid)
            Triple(2, 48, "-")  // Low  C3..B3 (row 2 = bottom)
        )
        val result = ArrayList<KeyPoint>(36)
        for ((row, baseMidi, suffix) in octaves) {
            val wy = high7Y + row * dy
            val octNum = (baseMidi / 12) - 1
            for (col in 0..6) {
                val midi = baseMidi + WHITE_OFFSETS[col]
                val wx = low1X + col * dx
                result.add(
                    KeyPoint(
                        midi = midi,
                        note = "${NOTE_NAMES[midi % 12]}$octNum",
                        label = "${col + 1}$suffix",
                        isBlack = false,
                        nx = wx.coerceIn(0.01f, 0.99f),
                        ny = wy.coerceIn(0.01f, 0.99f)
                    )
                )
            }
            if (keyMode == KeyMode.KEYS_36) {
                val by = wy - dy * blackOffsetRatio
                for ((prefix, slot, off) in BLACK_SLOTS) {
                    val midi = baseMidi + off
                    val bx = low1X + slot * dx
                    result.add(
                        KeyPoint(
                            midi = midi,
                            note = "${NOTE_NAMES[midi % 12]}$octNum",
                            label = "$prefix$suffix",
                            isBlack = true,
                            nx = bx.coerceIn(0.01f, 0.99f),
                            ny = by.coerceIn(0.01f, 0.99f)
                        )
                    )
                }
            }
        }
        return result.sortedBy { it.midi }
    }

    fun buildMidiLookup(): Map<Int, KeyPoint> {
        val keys = buildKeys().associateBy { it.midi }.toMutableMap()
        if (keyMode == KeyMode.KEYS_21) {
            // Map black-key MIDI notes gracefully to nearest white key in same octave
            for (midi in 48..83) {
                if (!keys.containsKey(midi)) {
                    val base = (midi / 12) * 12
                    val whiteMidi = base + NEAREST_WHITE[midi % 12]
                    keys[midi] = keys[whiteMidi] ?: keys.values.minBy { abs(it.midi - midi) }
                }
            }
        }
        return keys
    }
}
