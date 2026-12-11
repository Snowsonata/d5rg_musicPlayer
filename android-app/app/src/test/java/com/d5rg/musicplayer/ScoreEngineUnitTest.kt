package com.d5rg.musicplayer

import com.d5rg.musicplayer.calibration.CalibrationProfile
import com.d5rg.musicplayer.model.HandMode
import com.d5rg.musicplayer.model.KeyMode
import com.d5rg.musicplayer.model.NoteEvent
import com.d5rg.musicplayer.model.PianoScore
import com.d5rg.musicplayer.model.PlaybackConfig
import com.d5rg.musicplayer.parser.MidiParser
import com.d5rg.musicplayer.parser.MusicXmlParser
import com.d5rg.musicplayer.parser.ScoreCompiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class ScoreEngineUnitTest {

    @Test
    fun twoPointCalibrationComputesExact36And21Keys() {
        val cal36 = CalibrationProfile.fromTwoPoints(0.15f, 0.88f, 0.85f, 0.52f)
        val keys36 = cal36.buildKeys()
        assertEquals(36, keys36.size)
        val c3 = keys36.first { it.midi == 48 }
        val b5 = keys36.first { it.midi == 83 }
        assertEquals(0.15f, c3.nx, 0.001f)
        assertEquals(0.88f, c3.ny, 0.001f)
        assertEquals(0.85f, b5.nx, 0.001f)
        assertEquals(0.52f, b5.ny, 0.001f)

        val cal21 = cal36.copy(keyMode = KeyMode.KEYS_21)
        assertEquals(21, cal21.buildKeys().size)
        assertEquals(36, cal21.buildMidiLookup().size) // black notes snap to white keys
    }

    @Test
    fun offlineMidiParserHandlesTempoAndSustainPedal() {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        // MThd: format 0, 1 track, 480 TPB
        dos.writeBytes("MThd")
        dos.writeInt(6)
        dos.writeShort(0)
        dos.writeShort(1)
        dos.writeShort(480)

        val trk = ByteArrayOutputStream()
        // Tempo = 500,000 us (120 BPM => 480 ticks = 500ms)
        trk.write(byteArrayOf(0x00, 0xFF.toByte(), 0x51, 0x03, 0x07, 0xA1.toByte(), 0x20))
        // CC64 pedal ON at tick 0
        trk.write(byteArrayOf(0x00, 0xB0.toByte(), 64, 127))
        // Note ON C4 (60) at tick 0
        trk.write(byteArrayOf(0x00, 0x90.toByte(), 60, 90))
        // Note OFF C4 at tick 240 (VLQ: 0x81 0x70 = 240)
        trk.write(byteArrayOf(0x81.toByte(), 0x70, 0x80.toByte(), 60, 0))
        // CC64 pedal OFF after another 720 ticks (VLQ: 0x85 0x50 = 720 -> total 960 ticks = 1000ms)
        trk.write(byteArrayOf(0x85.toByte(), 0x50, 0xB0.toByte(), 64, 0))
        // End of track
        trk.write(byteArrayOf(0x00, 0xFF.toByte(), 0x2F, 0x00))

        val trkBytes = trk.toByteArray()
        dos.writeBytes("MTrk")
        dos.writeInt(trkBytes.size)
        dos.write(trkBytes)

        val score = MidiParser.parse(ByteArrayInputStream(baos.toByteArray()), "pedal_test.mid")
        assertEquals(120.0, score.bpm, 0.2)
        assertEquals(1, score.notes.size)
        assertEquals(60, score.notes[0].midi)
        assertTrue("Expected ~1000ms pedaled duration, got ${score.notes[0].durationMs}", score.notes[0].durationMs in 980..1020)
    }

    @Test
    fun offlineMusicXmlParserMergesTiesAndChords() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <work><work-title>Tie Test</work-title></work>
              <part id="P1">
                <measure number="1">
                  <attributes><divisions>2</divisions></attributes>
                  <direction><sound tempo="120"/></direction>
                  <note>
                    <pitch><step>C</step><octave>5</octave></pitch>
                    <duration>2</duration><tie type="start"/><staff>1</staff>
                  </note>
                  <note>
                    <pitch><step>C</step><octave>5</octave></pitch>
                    <duration>2</duration><tie type="stop"/><staff>1</staff>
                  </note>
                  <note>
                    <chord/>
                    <pitch><step>E</step><octave>5</octave></pitch>
                    <duration>2</duration><staff>1</staff>
                  </note>
                </measure>
              </part>
            </score-partwise>
        """.trimIndent()

        val score = MusicXmlParser.parse(ByteArrayInputStream(xml.toByteArray()), "ties.musicxml")
        assertEquals("Tie Test", score.title)
        assertEquals(2, score.notes.size)
        val c5 = score.notes.first { it.midi == 72 }
        assertTrue("Tied C5 expected ~1000ms, got ${c5.durationMs}", c5.durationMs in 980..1020)
    }

    @Test
    fun compilerEnforcesRearticulateGap10FingerLimitAndHandFilter() {
        val notes = mutableListOf(
            // Same-key immediate repeat on E4 (64)
            NoteEvent(0, 500, 64, 90, track = 0),
            NoteEvent(500, 500, 64, 90, track = 0),
            // Left hand bass chord
            NoteEvent(0, 1200, 48, 70, track = 1)
        )
        // 12 simultaneous cluster notes at t=2000ms -> should cap at 10 fingers with 0 ghost taps
        for (m in 48..59) notes.add(NoteEvent(2000, 600, m, 80, track = 0))

        val score = PianoScore("test.json", "Stress", 120.0, "test", notes)
        val compiled = ScoreCompiler.compile(
            score,
            PlaybackConfig(sustainScale = 1.0f, rearticulateGapMs = 35, humanizeLevel = 1),
            CalibrationProfile.S25_PLUS_DEFAULT
        )
        assertEquals(10, compiled.peakPolyphony)
        assertEquals(2, compiled.voiceSteals)

        // Verify strict DOWN/UP pairing and zero 0ms ghost taps
        val active = HashMap<Int, Long>()
        for (ev in compiled.events) {
            if (ev.isDown) {
                assertTrue("Double down on pointer ${ev.pointerId}", !active.containsKey(ev.pointerId))
                active[ev.pointerId] = ev.tMs
            } else {
                val downT = active.remove(ev.pointerId)
                assertTrue("UP without DOWN", downT != null && ev.tMs > downT)
            }
        }
        assertTrue("Stuck fingers remaining", active.isEmpty())

        // Verify left-hand-only filter
        val leftOnly = ScoreCompiler.compile(score, PlaybackConfig(handMode = HandMode.LEFT), CalibrationProfile.S25_PLUS_DEFAULT)
        assertEquals(1, leftOnly.activeNoteCount)
    }
}
