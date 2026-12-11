package com.d5rg.musicplayer.model

enum class HandMode(val label: String) {
    BOTH("双手"),
    RIGHT("仅右手"),
    LEFT("仅左手")
}

enum class KeyMode(val label: String) {
    KEYS_36("36键 (含黑键)"),
    KEYS_21("21键 (仅白键)")
}

enum class TouchEngineMode(val label: String) {
    SHIZUKU("Shizuku 10指真延音 (推荐)"),
    ACCESSIBILITY("无障碍极简模式 (免Shizuku)")
}

data class NoteEvent(
    val startMs: Long,
    val durationMs: Int,
    val midi: Int,
    val velocity: Int = 80,
    val track: Int = 0
)

data class PianoScore(
    val fileName: String,
    val title: String,
    val bpm: Double,
    val sourceFormat: String,
    val notes: List<NoteEvent>,
    val durationMs: Long = notes.maxOfOrNull { it.startMs + it.durationMs } ?: 0L
)

data class PlaybackConfig(
    val speed: Float = 1.0f,
    val transpose: Int = 0,
    val sustainScale: Float = 0.94f,
    val handMode: HandMode = HandMode.BOTH,
    val keyMode: KeyMode = KeyMode.KEYS_36,
    val humanizeLevel: Int = 0, // 0=off, 1=subtle (±6ms), 2=expressive (±12ms)
    val minPressMs: Int = 50,
    val maxPressMs: Int = 6000,
    val rearticulateGapMs: Int = 35,
    val countdownSec: Int = 0,
    val loop: Boolean = false
)

data class KeyPoint(
    val midi: Int,
    val note: String,
    val label: String,
    val isBlack: Boolean,
    val nx: Float,
    val ny: Float
)

data class CompiledTouchEvent(
    val tMs: Long,
    val isDown: Boolean,
    val pointerId: Int,
    val midi: Int,
    val nx: Float,
    val ny: Float
)

data class CompiledScore(
    val events: List<CompiledTouchEvent>,
    val durationMs: Long,
    val activeNoteCount: Int,
    val peakPolyphony: Int,
    val foldedNotes: Int,
    val voiceSteals: Int
)
