package com.d5rg.musicplayer.parser

import com.d5rg.musicplayer.model.NoteEvent
import com.d5rg.musicplayer.model.PianoScore
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure-Kotlin offline MusicXML (.mxl compressed ZIP or .musicxml / .xml) parser.
 * Supports:
 *   - Multi-part & grand-staff piano (<staff>1/2, <backup>, <forward>, <chord>)
 *   - Tied note merging (<tie type="start"/> -> <tie type="stop"/>)
 *   - Tempo extraction (<sound tempo="..."/>)
 */
object MusicXmlParser {

    private val STEP_SEMITONES = mapOf(
        "C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11
    )

    fun parse(input: InputStream, fileName: String, title: String? = null): PianoScore {
        val rawBytes = input.readBytes()
        val xmlBytes = if (fileName.lowercase().endsWith(".mxl") || isZipHeader(rawBytes)) {
            extractRootXmlFromMxl(rawBytes)
        } else {
            rawBytes
        }

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        doc.documentElement.normalize()

        val workTitle = doc.getElementsByTagName("work-title").item(0)?.textContent?.trim()
            ?.takeIf { it.isNotEmpty() }

        // Global tempo map: quarterNoteOffset -> bpm
        val tempoEvents = ArrayList<Pair<Double, Double>>()
        val rawNotes = ArrayList<MutableNote>(1024)
        // Active ties: (partIdx, staff, voice, midi) -> MutableNote
        val openTies = HashMap<String, MutableNote>()

        val parts = doc.getElementsByTagName("part")
        for (pIdx in 0 until parts.length) {
            val partEl = parts.item(pIdx) as? Element ?: continue
            var divisions = 1.0
            var measureStartQl = 0.0

            val measures = childElements(partEl, "measure")
            for (mEl in measures) {
                var cursorQl = measureStartQl
                var lastNoteStartQl = cursorQl
                var maxMeasureEndQl = measureStartQl

                val children = mEl.childNodes
                for (i in 0 until children.length) {
                    val el = children.item(i) as? Element ?: continue
                    when (el.tagName) {
                        "attributes" -> {
                            val divText = firstChildText(el, "divisions")?.toDoubleOrNull()
                            if (divText != null && divText > 0) divisions = divText
                        }
                        "direction" -> {
                            val sound = firstChildElement(el, "sound")
                            val t = sound?.getAttribute("tempo")?.toDoubleOrNull()
                            if (t != null && t > 0) {
                                tempoEvents.add(cursorQl to t)
                            }
                        }
                        "sound" -> {
                            val t = el.getAttribute("tempo").toDoubleOrNull()
                            if (t != null && t > 0) {
                                tempoEvents.add(cursorQl to t)
                            }
                        }
                        "backup" -> {
                            val dur = (firstChildText(el, "duration")?.toDoubleOrNull() ?: 0.0) / divisions
                            cursorQl = (cursorQl - dur).coerceAtLeast(measureStartQl)
                        }
                        "forward" -> {
                            val dur = (firstChildText(el, "duration")?.toDoubleOrNull() ?: 0.0) / divisions
                            cursorQl += dur
                            maxMeasureEndQl = maxOf(maxMeasureEndQl, cursorQl)
                        }
                        "note" -> {
                            val isGrace = firstChildElement(el, "grace") != null
                            val isRest = firstChildElement(el, "rest") != null
                            val isChord = firstChildElement(el, "chord") != null
                            val durQl = if (isGrace) {
                                0.125
                            } else {
                                (firstChildText(el, "duration")?.toDoubleOrNull() ?: 0.0) / divisions
                            }

                            val noteStartQl = if (isChord) lastNoteStartQl else cursorQl
                            if (!isChord && !isGrace) {
                                lastNoteStartQl = cursorQl
                                cursorQl += durQl
                                maxMeasureEndQl = maxOf(maxMeasureEndQl, cursorQl)
                            }

                            if (!isRest) {
                                val pitchEl = firstChildElement(el, "pitch")
                                if (pitchEl != null) {
                                    val step = firstChildText(pitchEl, "step") ?: "C"
                                    val alter = firstChildText(pitchEl, "alter")?.toIntOrNull() ?: 0
                                    val octave = firstChildText(pitchEl, "octave")?.toIntOrNull() ?: 4
                                    val midi = (octave + 1) * 12 + (STEP_SEMITONES[step] ?: 0) + alter
                                    val staff = firstChildText(el, "staff")?.toIntOrNull() ?: (pIdx + 1)
                                    val voice = firstChildText(el, "voice") ?: "1"
                                    val handTrack = if (staff <= 1 && pIdx == 0) 0 else 1

                                    var tieStart = false
                                    var tieStop = false
                                    for (tieEl in childElements(el, "tie")) {
                                        when (tieEl.getAttribute("type")) {
                                            "start" -> tieStart = true
                                            "stop" -> tieStop = true
                                        }
                                    }

                                    val tieKey = "$pIdx:$staff:$midi"
                                    if (tieStop && openTies.containsKey(tieKey)) {
                                        val existing = openTies[tieKey]!!
                                        existing.durQl += durQl.coerceAtLeast(0.0625)
                                        if (!tieStart) openTies.remove(tieKey)
                                    } else {
                                        val mn = MutableNote(
                                            startQl = noteStartQl,
                                            durQl = durQl.coerceAtLeast(0.0625),
                                            midi = midi.coerceIn(0, 127),
                                            track = handTrack
                                        )
                                        rawNotes.add(mn)
                                        if (tieStart) {
                                            openTies[tieKey] = mn
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                measureStartQl = maxMeasureEndQl
            }
        }

        require(rawNotes.isNotEmpty()) { "MusicXML 中未解析出任何音符" }

        val tempos = if (tempoEvents.isEmpty()) {
            listOf(0.0 to 92.0)
        } else {
            tempoEvents.sortedBy { it.first }
        }
        val firstBpm = tempos.first().second

        fun qlToMs(ql: Double): Double {
            var ms = 0.0
            var prevQl = 0.0
            var currBpm = tempos.first().second
            for ((tQl, tBpm) in tempos) {
                if (tQl >= ql) break
                if (tQl > prevQl) {
                    ms += (tQl - prevQl) * (60_000.0 / currBpm)
                    prevQl = tQl
                }
                currBpm = tBpm
            }
            ms += (ql - prevQl).coerceAtLeast(0.0) * (60_000.0 / currBpm)
            return ms
        }

        val converted = rawNotes.map { mn ->
            val stMs = qlToMs(mn.startQl)
            val endMs = qlToMs(mn.startQl + mn.durQl)
            NoteEvent(
                startMs = stMs.roundToLong(),
                durationMs = (endMs - stMs).roundToInt().coerceAtLeast(25),
                midi = mn.midi,
                velocity = 80,
                track = mn.track
            )
        }

        val minStart = converted.minOf { it.startMs }
        val normalized = converted.map { it.copy(startMs = (it.startMs - minStart) + 400L) }
            .sortedWith(compareBy<NoteEvent> { it.startMs }.thenBy { it.midi })

        return PianoScore(
            fileName = fileName,
            title = title ?: workTitle ?: fileName.substringBeforeLast('.'),
            bpm = (firstBpm * 100.0).roundToInt() / 100.0,
            sourceFormat = "musicxml",
            notes = normalized
        )
    }

    private data class MutableNote(
        val startQl: Double,
        var durQl: Double,
        val midi: Int,
        val track: Int
    )

    private fun isZipHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    private fun extractRootXmlFromMxl(zipBytes: ByteArray): ByteArray {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries[entry.name] = zis.readBytes()
                }
                entry = zis.nextEntry
            }
        }
        // Try META-INF/container.xml first
        entries["META-INF/container.xml"]?.let { containerBytes ->
            runCatching {
                val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(ByteArrayInputStream(containerBytes))
                val rootFile = (doc.getElementsByTagName("rootfile").item(0) as? Element)
                    ?.getAttribute("full-path")
                if (!rootFile.isNullOrBlank() && entries.containsKey(rootFile)) {
                    return entries[rootFile]!!
                }
            }
        }
        // Fallback: largest .musicxml or .xml entry outside META-INF
        val fallback = entries.entries
            .filter { !it.key.startsWith("META-INF/") && (it.key.endsWith(".musicxml") || it.key.endsWith(".xml")) }
            .maxByOrNull { it.value.size }
        return fallback?.value ?: error("无效的 .mxl 压缩曲谱：未找到 MusicXML 内容")
    }

    private fun childElements(parent: Element, tagName: String): List<Element> {
        val list = ArrayList<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && (n as Element).tagName == tagName) {
                list.add(n)
            }
        }
        return list
    }

    private fun firstChildElement(parent: Element, tagName: String): Element? =
        childElements(parent, tagName).firstOrNull()

    private fun firstChildText(parent: Element, tagName: String): String? =
        firstChildElement(parent, tagName)?.textContent?.trim()
}
