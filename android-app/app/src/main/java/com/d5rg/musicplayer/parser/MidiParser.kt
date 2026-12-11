package com.d5rg.musicplayer.parser

import com.d5rg.musicplayer.model.NoteEvent
import com.d5rg.musicplayer.model.PianoScore
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure-Kotlin Standard MIDI File (SMF Format 0 & 1) parser.
 * Zero external dependencies — runs 100% offline on Android.
 * Features:
 *   - Full tempo map integration (multiple Set Tempo meta-events)
 *   - Sustain pedal (CC64) elongation
 *   - Percussion channel (ch 9) filtering
 *   - Automatic right-hand (track 0) / left-hand (track 1) separation
 */
object MidiParser {

    private data class RawMidiEvent(
        val absTick: Long,
        val trackIdx: Int,
        val type: Int, // 1=tempo, 2=noteOn, 3=noteOff, 4=cc64
        val channel: Int,
        val data1: Int,
        val data2: Int
    )

    fun parse(input: InputStream, fileName: String, title: String? = null): PianoScore {
        val bytes = input.readBytes()
        val dis = DataInputStream(ByteArrayInputStream(bytes))

        val headerId = readAscii(dis, 4)
        require(headerId == "MThd") { "不是有效的 MIDI 文件 (缺少 MThd 头)" }
        val headerLen = dis.readInt()
        val format = dis.readUnsignedShort()
        val numTracks = dis.readUnsignedShort()
        val division = dis.readUnsignedShort()
        if (headerLen > 6) dis.skipBytes(headerLen - 6)

        require(division and 0x8000 == 0) { "暂不支持 SMPTE 时间码 MIDI" }
        val ticksPerBeat = division.coerceAtLeast(1)

        val rawEvents = ArrayList<RawMidiEvent>(2048)

        for (tIdx in 0 until numTracks) {
            if (dis.available() < 8) break
            val chunkId = readAscii(dis, 4)
            val chunkLen = dis.readInt()
            val chunkBytes = ByteArray(chunkLen)
            dis.readFully(chunkBytes)
            if (chunkId != "MTrk") continue

            val tr = ByteReader(chunkBytes)
            var absTick = 0L
            var runningStatus = 0

            while (tr.hasRemaining()) {
                absTick += tr.readVlq()
                if (!tr.hasRemaining()) break

                var status = tr.peekUnsignedByte()
                if (status and 0x80 != 0) {
                    status = tr.readUnsignedByte()
                    if (status < 0xF0) runningStatus = status
                } else {
                    status = runningStatus
                }

                when {
                    status == 0xFF -> {
                        // Meta event
                        if (!tr.hasRemaining()) break
                        val metaType = tr.readUnsignedByte()
                        val len = tr.readVlq().toInt()
                        if (metaType == 0x51 && len == 3) {
                            val b1 = tr.readUnsignedByte()
                            val b2 = tr.readUnsignedByte()
                            val b3 = tr.readUnsignedByte()
                            val usPerBeat = (b1 shl 16) or (b2 shl 8) or b3
                            rawEvents.add(RawMidiEvent(absTick, tIdx, 1, 0, usPerBeat, 0))
                        } else {
                            tr.skip(len)
                        }
                    }
                    status == 0xF0 || status == 0xF7 -> {
                        val len = tr.readVlq().toInt()
                        tr.skip(len)
                    }
                    else -> {
                        val cmd = status and 0xF0
                        val ch = status and 0x0F
                        when (cmd) {
                            0x80 -> {
                                val note = tr.readUnsignedByte()
                                val vel = tr.readUnsignedByte()
                                rawEvents.add(RawMidiEvent(absTick, tIdx, 3, ch, note, vel))
                            }
                            0x90 -> {
                                val note = tr.readUnsignedByte()
                                val vel = tr.readUnsignedByte()
                                val evType = if (vel > 0) 2 else 3
                                rawEvents.add(RawMidiEvent(absTick, tIdx, evType, ch, note, vel))
                            }
                            0xB0 -> {
                                val cc = tr.readUnsignedByte()
                                val value = tr.readUnsignedByte()
                                if (cc == 64) {
                                    rawEvents.add(RawMidiEvent(absTick, tIdx, 4, ch, cc, value))
                                }
                            }
                            0xA0, 0xE0 -> tr.skip(2)
                            0xC0, 0xD0 -> tr.skip(1)
                            else -> break
                        }
                    }
                }
            }
        }

        rawEvents.sortBy { it.absTick }

        var usPerBeat = 500_000.0 // 120 BPM default
        var firstBpm: Double? = null
        var lastTick = 0L
        var currMs = 0.0

        val active = HashMap<Pair<Int, Int>, ArrayDeque<Triple<Double, Int, Int>>>()
        val pedaled = HashMap<Int, MutableList<Quad>>()
        val pedalDown = HashMap<Int, Boolean>()
        val notes = ArrayList<NoteEvent>(1024)

        for (ev in rawEvents) {
            val dt = ev.absTick - lastTick
            if (dt > 0) {
                currMs += (dt.toDouble() / ticksPerBeat) * (usPerBeat / 1000.0)
                lastTick = ev.absTick
            }
            when (ev.type) {
                1 -> {
                    usPerBeat = ev.data1.coerceAtLeast(10_000).toDouble()
                    if (firstBpm == null) firstBpm = 60_000_000.0 / usPerBeat
                }
                4 -> {
                    val isDown = ev.data2 >= 64
                    if (pedalDown[ev.channel] == true && !isDown) {
                        pedaled[ev.channel]?.forEach { q ->
                            notes.add(NoteEvent(q.startMs.roundToLong(), (currMs - q.startMs).roundToInt().coerceAtLeast(25), q.midi, q.vel, q.track))
                        }
                        pedaled[ev.channel]?.clear()
                    }
                    pedalDown[ev.channel] = isDown
                }
                2 -> {
                    if (ev.channel == 9) continue // skip drums
                    // Close pedaled instance of same pitch before re-strike
                    pedaled[ev.channel]?.let { list ->
                        val it = list.iterator()
                        while (it.hasNext()) {
                            val q = it.next()
                            if (q.midi == ev.data1) {
                                notes.add(NoteEvent(q.startMs.roundToLong(), (currMs - q.startMs).roundToInt().coerceAtLeast(25), q.midi, q.vel, q.track))
                                it.remove()
                            }
                        }
                    }
                    val key = ev.channel to ev.data1
                    active.getOrPut(key) { ArrayDeque() }.addLast(Triple(currMs, ev.data2, ev.trackIdx))
                }
                3 -> {
                    if (ev.channel == 9) continue
                    val key = ev.channel to ev.data1
                    val queue = active[key]
                    if (queue != null && queue.isNotEmpty()) {
                        val (st, vel, trIdx) = queue.removeFirst()
                        if (pedalDown[ev.channel] == true) {
                            pedaled.getOrPut(ev.channel) { ArrayList() }.add(Quad(st, ev.data1, vel, trIdx))
                        } else {
                            notes.add(NoteEvent(st.roundToLong(), (currMs - st).roundToInt().coerceAtLeast(25), ev.data1, vel, trIdx))
                        }
                    }
                }
            }
        }

        // Flush any unclosed notes
        for ((key, queue) in active) {
            for ((st, vel, trIdx) in queue) {
                notes.add(NoteEvent(st.roundToLong(), (currMs - st).roundToInt().coerceAtLeast(50), key.second, vel, trIdx))
            }
        }
        for ((_, list) in pedaled) {
            for (q in list) {
                notes.add(NoteEvent(q.startMs.roundToLong(), (currMs - q.startMs).roundToInt().coerceAtLeast(50), q.midi, q.vel, q.track))
            }
        }

        require(notes.isNotEmpty()) { "MIDI 文件中没有找到有效音符" }

        // Normalize lead-in and classify hands (0=right/higher, 1=left/lower)
        val minStart = notes.minOf { it.startMs }
        val distinctTracks = notes.map { it.track }.distinct()
        val rightTrackId = if (distinctTracks.size == 2) {
            distinctTracks.maxBy { tr -> notes.filter { it.track == tr }.map { it.midi }.average() }
        } else null

        val normalized = notes.map { n ->
            val hand = if (rightTrackId != null) {
                if (n.track == rightTrackId) 0 else 1
            } else {
                if (n.midi >= 60) 0 else 1
            }
            n.copy(startMs = (n.startMs - minStart) + 400L, track = hand)
        }.sortedWith(compareBy<NoteEvent> { it.startMs }.thenBy { it.midi })

        return PianoScore(
            fileName = fileName,
            title = title ?: fileName.substringBeforeLast('.'),
            bpm = ((firstBpm ?: 120.0) * 100.0).roundToInt() / 100.0,
            sourceFormat = "midi_fmt$format",
            notes = normalized
        )
    }

    private data class Quad(val startMs: Double, val midi: Int, val vel: Int, val track: Int)

    private fun readAscii(dis: DataInputStream, len: Int): String {
        val b = ByteArray(len)
        dis.readFully(b)
        return String(b, Charsets.US_ASCII)
    }

    private class ByteReader(private val buf: ByteArray) {
        private var pos = 0
        fun hasRemaining(): Boolean = pos < buf.size
        fun peekUnsignedByte(): Int = buf[pos].toInt() and 0xFF
        fun readUnsignedByte(): Int = buf[pos++].toInt() and 0xFF
        fun skip(n: Int) { pos = (pos + n).coerceAtMost(buf.size) }
        fun readVlq(): Long {
            var value = 0L
            while (pos < buf.size) {
                val b = buf[pos++].toInt() and 0xFF
                value = (value shl 7) or (b and 0x7F).toLong()
                if (b and 0x80 == 0) break
            }
            return value
        }
    }
}
