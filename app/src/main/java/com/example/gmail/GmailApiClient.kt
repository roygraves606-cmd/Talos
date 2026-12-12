package com.example.gmail

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class GmailMessageSummary(
    val id: String,
    val threadId: String,
    val subject: String,
    val from: String,
    val date: String,
    val snippet: String,
    val body: String = ""
)

data class GmailDraftInfo(
    val draftId: String,
    val messageId: String,
    val to: String,
    val subject: String,
    val body: String,
    val attachmentName: String? = null
)

/**
 * Direct Gmail REST API v1 client over HTTPS using OAuth 2.0 Bearer access tokens.
 */
class GmailApiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun searchMessages(accessToken: String, query: String, maxResults: Int = 10): List<GmailMessageSummary> {
        val encodedQ = java.net.URLEncoder.encode(query, "UTF-8")
        val url = "$BASE_URL/messages?q=$encodedQ&maxResults=${maxResults.coerceIn(1, 25)}"
        val listJson = getJson(accessToken, url)
        val arr = listJson.optJSONArray("messages") ?: return emptyList()
        val results = mutableListOf<GmailMessageSummary>()
        for (i in 0 until arr.length()) {
            val id = arr.getJSONObject(i).getString("id")
            results += getMessage(accessToken, id)
        }
        return results
    }

    fun getMessage(accessToken: String, messageId: String): GmailMessageSummary {
        val json = getJson(accessToken, "$BASE_URL/messages/$messageId?format=full")
        val payload = json.optJSONObject("payload")
        val headers = payload?.optJSONArray("headers")
        var subject = "(No Subject)"
        var from = ""
        var date = ""
        if (headers != null) {
            for (i in 0 until headers.length()) {
                val h = headers.getJSONObject(i)
                when (h.optString("name").lowercase()) {
                    "subject" -> subject = h.optString("value")
                    "from" -> from = h.optString("value")
                    "date" -> date = h.optString("value")
                }
            }
        }
        val bodyText = extractPlainBody(payload)
        return GmailMessageSummary(
            id = json.getString("id"),
            threadId = json.optString("threadId"),
            subject = subject,
            from = from,
            date = date,
            snippet = json.optString("snippet"),
            body = bodyText
        )
    }

    fun getThread(accessToken: String, threadId: String): List<GmailMessageSummary> {
        val json = getJson(accessToken, "$BASE_URL/threads/$threadId?format=full")
        val msgs = json.optJSONArray("messages") ?: return emptyList()
        val out = mutableListOf<GmailMessageSummary>()
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            out += getMessage(accessToken, m.getString("id"))
        }
        return out
    }

    fun createDraft(
        accessToken: String,
        to: String,
        subject: String,
        bodyText: String,
        attachmentFile: File? = null
    ): GmailDraftInfo {
        val rawMime = buildMimeMessage(to, subject, bodyText, attachmentFile)
        val encoded = Base64.encodeToString(rawMime.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP)
        val payload = JSONObject().put("message", JSONObject().put("raw", encoded))
        val resp = postJson(accessToken, "$BASE_URL/drafts", payload)
        val msg = resp.optJSONObject("message")
        return GmailDraftInfo(
            draftId = resp.getString("id"),
            messageId = msg?.optString("id").orEmpty(),
            to = to,
            subject = subject,
            body = bodyText,
            attachmentName = attachmentFile?.name
        )
    }

    fun updateDraft(
        accessToken: String,
        draftId: String,
        to: String,
        subject: String,
        bodyText: String,
        attachmentFile: File? = null
    ): GmailDraftInfo {
        val rawMime = buildMimeMessage(to, subject, bodyText, attachmentFile)
        val encoded = Base64.encodeToString(rawMime.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP)
        val payload = JSONObject().put("message", JSONObject().put("raw", encoded))
        val req = Request.Builder()
            .url("$BASE_URL/drafts/$draftId")
            .addHeader("Authorization", "Bearer $accessToken")
            .put(payload.toString().toRequestBody(jsonMedia))
            .build()
        val resp = executeForJson(req)
        val msg = resp.optJSONObject("message")
        return GmailDraftInfo(
            draftId = resp.getString("id"),
            messageId = msg?.optString("id").orEmpty(),
            to = to,
            subject = subject,
            body = bodyText,
            attachmentName = attachmentFile?.name
        )
    }

    fun listDrafts(accessToken: String, maxResults: Int = 10): List<GmailDraftInfo> {
        val listJson = getJson(accessToken, "$BASE_URL/drafts?maxResults=${maxResults.coerceIn(1, 20)}")
        val arr = listJson.optJSONArray("drafts") ?: return emptyList()
        val out = mutableListOf<GmailDraftInfo>()
        for (i in 0 until arr.length()) {
            val id = arr.getJSONObject(i).getString("id")
            val detail = getJson(accessToken, "$BASE_URL/drafts/$id?format=full")
            val msg = detail.optJSONObject("message")
            val payload = msg?.optJSONObject("payload")
            val headers = payload?.optJSONArray("headers")
            var to = ""
            var subject = "(Draft)"
            if (headers != null) {
                for (hIdx in 0 until headers.length()) {
                    val h = headers.getJSONObject(hIdx)
                    when (h.optString("name").lowercase()) {
                        "to" -> to = h.optString("value")
                        "subject" -> subject = h.optString("value")
                    }
                }
            }
            out += GmailDraftInfo(
                draftId = id,
                messageId = msg?.optString("id").orEmpty(),
                to = to,
                subject = subject,
                body = extractPlainBody(payload)
            )
        }
        return out
    }

    fun sendDraft(accessToken: String, draftId: String): String {
        val payload = JSONObject().put("id", draftId)
        val resp = postJson(accessToken, "$BASE_URL/drafts/send", payload)
        return resp.optString("id", draftId)
    }

    fun sendMessage(
        accessToken: String,
        to: String,
        subject: String,
        bodyText: String,
        attachmentFile: File? = null
    ): String {
        val rawMime = buildMimeMessage(to, subject, bodyText, attachmentFile)
        val encoded = Base64.encodeToString(rawMime.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP)
        val payload = JSONObject().put("raw", encoded)
        val resp = postJson(accessToken, "$BASE_URL/messages/send", payload)
        return resp.optString("id")
    }

    private fun buildMimeMessage(
        to: String,
        subject: String,
        bodyText: String,
        attachmentFile: File?
    ): String {
        if (attachmentFile == null || !attachmentFile.exists()) {
            return buildString {
                append("To: $to\r\n")
                append("Subject: $subject\r\n")
                append("MIME-Version: 1.0\r\n")
                append("Content-Type: text/plain; charset=\"UTF-8\"\r\n\r\n")
                append(bodyText)
            }
        }
        val boundary = "LocalMindBoundary_${System.currentTimeMillis()}"
        val fileBytes = attachmentFile.readBytes()
        val base64File = Base64.encodeToString(fileBytes, Base64.DEFAULT)
        val mimeType = when (attachmentFile.extension.lowercase()) {
            "pdf" -> "application/pdf"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            else -> "application/octet-stream"
        }
        return buildString {
            append("To: $to\r\n")
            append("Subject: $subject\r\n")
            append("MIME-Version: 1.0\r\n")
            append("Content-Type: multipart/mixed; boundary=\"$boundary\"\r\n\r\n")
            append("--$boundary\r\n")
            append("Content-Type: text/plain; charset=\"UTF-8\"\r\n\r\n")
            append(bodyText)
            append("\r\n\r\n--$boundary\r\n")
            append("Content-Type: $mimeType; name=\"${attachmentFile.name}\"\r\n")
            append("Content-Transfer-Encoding: base64\r\n")
            append("Content-Disposition: attachment; filename=\"${attachmentFile.name}\"\r\n\r\n")
            append(base64File)
            append("\r\n--$boundary--\r\n")
        }
    }

    private fun extractPlainBody(payload: JSONObject?): String {
        if (payload == null) return ""
        val mimeType = payload.optString("mimeType")
        val bodyData = payload.optJSONObject("body")?.optString("data").orEmpty()
        if (mimeType == "text/plain" && bodyData.isNotBlank()) {
            return String(Base64.decode(bodyData, Base64.URL_SAFE), Charsets.UTF_8)
        }
        val parts: JSONArray = payload.optJSONArray("parts") ?: return if (bodyData.isNotBlank()) {
            String(Base64.decode(bodyData, Base64.URL_SAFE), Charsets.UTF_8)
        } else ""
        for (i in 0 until parts.length()) {
            val found = extractPlainBody(parts.getJSONObject(i))
            if (found.isNotBlank()) return found
        }
        return ""
    }

    private fun getJson(accessToken: String, url: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $accessToken")
            .get()
            .build()
        return executeForJson(req)
    }

    private fun postJson(accessToken: String, url: String, payload: JSONObject): JSONObject {
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $accessToken")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        return executeForJson(req)
    }

    private fun executeForJson(request: Request): JSONObject {
        client.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Gmail API error HTTP ${resp.code}: $raw")
            }
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    companion object {
        private const val BASE_URL = "https://gmail.googleapis.com/gmail/v1/users/me"
    }
}
