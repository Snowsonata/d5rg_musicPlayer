package com.d5rg.musicplayer.parser

import android.content.Context
import com.d5rg.musicplayer.model.NoteEvent
import com.d5rg.musicplayer.model.PianoScore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

object ScoreJsonCodec {

    fun parseJson(raw: String, fileName: String): PianoScore {
        val root = JSONObject(raw)
        val title = root.optString("title", fileName.substringBeforeLast('.'))
        val meta = root.optJSONObject("meta")
        val bpm = meta?.optDouble("bpm", 100.0) ?: 100.0
        val source = meta?.optString("source_format", "json") ?: "json"

        val notesArr = root.optJSONArray("notes")
        val notes = ArrayList<NoteEvent>(notesArr?.length() ?: 0)
        if (notesArr != null) {
            for (i in 0 until notesArr.length()) {
                val obj = notesArr.getJSONObject(i)
                notes.add(
                    NoteEvent(
                        startMs = obj.getLong("t"),
                        durationMs = obj.getInt("d").coerceAtLeast(25),
                        midi = obj.getInt("m").coerceIn(0, 127),
                        velocity = obj.optInt("v", 80),
                        track = obj.optInt("tr", 0)
                    )
                )
            }
        }
        require(notes.isNotEmpty()) { "JSON 曲谱中缺少有效的 notes 数据" }
        return PianoScore(
            fileName = fileName,
            title = title,
            bpm = bpm,
            sourceFormat = source,
            notes = notes.sortedWith(compareBy<NoteEvent> { it.startMs }.thenBy { it.midi })
        )
    }

    fun toJson(score: PianoScore): String {
        val root = JSONObject()
        root.put("schema_version", "2.0")
        root.put("game", "IdentityV_Piano")
        root.put("title", score.title)

        val meta = JSONObject()
        meta.put("bpm", score.bpm)
        meta.put("source_format", score.sourceFormat)
        meta.put("duration_ms", score.durationMs)
        meta.put("note_count", score.notes.size)
        root.put("meta", meta)

        val arr = JSONArray()
        for (n in score.notes) {
            val obj = JSONObject()
            obj.put("t", n.startMs)
            obj.put("d", n.durationMs)
            obj.put("m", n.midi)
            obj.put("v", n.velocity)
            obj.put("tr", n.track)
            arr.put(obj)
        }
        root.put("notes", arr)
        return root.toString(2)
    }
}

object ScoreStorage {

    fun getScoresDir(context: Context): File {
        val dir = context.getExternalFilesDir("scores") ?: File(context.filesDir, "scores")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun listScoreFiles(context: Context): List<File> {
        return getScoresDir(context)
            .listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun loadScore(file: File): PianoScore {
        return ScoreJsonCodec.parseJson(file.readText(Charsets.UTF_8), file.name)
    }

    /**
     * Import any offline supported format (.mid / .midi / .mxl / .musicxml / .xml / .json)
     * and persist as standardized Schema v2.0 .idvpiano.json in the app's score library.
     */
    fun importStreamOffline(context: Context, input: InputStream, originalName: String): Pair<File, PianoScore> {
        val lower = originalName.lowercase()
        val parsed = when {
            lower.endsWith(".mid") || lower.endsWith(".midi") -> MidiParser.parse(input, originalName)
            lower.endsWith(".mxl") || lower.endsWith(".musicxml") || lower.endsWith(".xml") ->
                MusicXmlParser.parse(input, originalName)
            lower.endsWith(".json") -> ScoreJsonCodec.parseJson(input.readBytes().toString(Charsets.UTF_8), originalName)
            else -> throw IllegalArgumentException("不支持的离线格式: $originalName（支持 .mid / .mxl / .musicxml / .json，PDF 请通过 OMR 服务转换）")
        }
        return saveScore(context, parsed)
    }

    fun saveScore(context: Context, score: PianoScore): Pair<File, PianoScore> {
        val dir = getScoresDir(context)
        val safeStem = score.title
            .replace(Regex("[^a-zA-Z0-9_\\- \\u4e00-\\u9fa5]"), "_")
            .trim()
            .ifEmpty { "score_${System.currentTimeMillis()}" }
        val fileName = "$safeStem.idvpiano.json"
        val outFile = File(dir, fileName)
        val updated = score.copy(fileName = fileName)
        outFile.writeText(ScoreJsonCodec.toJson(updated), Charsets.UTF_8)
        return outFile to updated
    }
}
