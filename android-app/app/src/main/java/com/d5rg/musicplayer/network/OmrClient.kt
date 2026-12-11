package com.d5rg.musicplayer.network

import com.d5rg.musicplayer.model.PianoScore
import com.d5rg.musicplayer.parser.ScoreJsonCodec
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Lightweight zero-dependency HTTP client for talking to omr-server
 * (cloud Docker / HuggingFace Space OR local PC LAN workbench).
 */
object OmrClient {

    data class HealthResult(val ok: Boolean, val omrEngine: String?, val lanUrl: String?, val message: String)

    fun checkHealth(serverBaseUrl: String): HealthResult {
        val base = normalizeBaseUrl(serverBaseUrl)
        return runCatching {
            val conn = (URL("$base/api/health").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                requestMethod = "GET"
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                HealthResult(false, null, null, "HTTP $code: $body")
            } else {
                val json = JSONObject(body)
                HealthResult(
                    ok = true,
                    omrEngine = json.optString("omr_engine", "unknown"),
                    lanUrl = json.optString("lan_url", base),
                    message = "服务在线 (引擎: ${json.optString("omr_engine", "就绪")})"
                )
            }
        }.getOrElse { err ->
            HealthResult(false, null, null, "连接失败: ${err.message}")
        }
    }

    fun uploadPdfForRecognition(
        serverBaseUrl: String,
        pdfStream: InputStream,
        fileName: String,
        bpmOverride: Float? = null
    ): PianoScore {
        val base = normalizeBaseUrl(serverBaseUrl)
        require(base.isNotEmpty()) { "请先在「设置 / PDF 服务」里配置 OMR 服务器地址" }

        val pdfBytes = pdfStream.readBytes()
        val boundary = "----D5RGBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val conn = (URL("$base/api/convert").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 180_000 // PDF OMR can take 15-60s
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        DataOutputStream(conn.outputStream).use { out ->
            if (bpmOverride != null && bpmOverride > 0f) {
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"bpm\"\r\n\r\n")
                out.writeBytes("$bpmOverride\r\n")
            }
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n")
            out.writeBytes("Content-Type: application/pdf\r\n\r\n")
            out.write(pdfBytes)
            out.writeBytes("\r\n--$boundary--\r\n")
            out.flush()
        }

        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
        if (code !in 200..299) {
            val detail = runCatching { JSONObject(body).optString("detail", body) }.getOrDefault(body)
            throw RuntimeException("PDF 识别失败 (HTTP $code): $detail")
        }

        val resp = JSONObject(body)
        val scoreObj = resp.getJSONObject("score")
        val outName = resp.optString("filename", "${fileName.substringBeforeLast('.')}.idvpiano.json")
        return ScoreJsonCodec.parseJson(scoreObj.toString(), outName)
    }

    fun downloadScoreFromUrl(downloadUrl: String): PianoScore {
        val url = downloadUrl.trim()
        require(url.startsWith("http://") || url.startsWith("https://")) {
            "请输入有效的 http:// 或 https:// 曲谱下载链接"
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            requestMethod = "GET"
        }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
        if (code !in 200..299) throw RuntimeException("下载失败 (HTTP $code)")
        val fallbackName = url.substringAfterLast('/').ifBlank { "remote_score.idvpiano.json" }
        return ScoreJsonCodec.parseJson(body, fallbackName)
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
    }
}
