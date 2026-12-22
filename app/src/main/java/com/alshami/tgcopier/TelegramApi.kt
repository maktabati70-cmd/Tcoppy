package com.alshami.tgcopier

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** نتيجة أي طلب لـ Bot API */
class ApiResult(
    val ok: Boolean,
    val code: Int,
    val description: String,
    val result: Any?,
    val retryAfter: Int
)

class TelegramApi(private val token: String) {

    @Throws(IOException::class)
    fun call(method: String, params: JSONObject = JSONObject()): ApiResult {
        val conn = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(params.toString().toByteArray(Charsets.UTF_8)) }

            val httpCode = conn.responseCode
            val stream = if (httpCode in 200..299) conn.inputStream else conn.errorStream
                ?: throw IOException("HTTP $httpCode")
            val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = try { JSONObject(body) } catch (e: Exception) {
                throw IOException("رد غير مفهوم من الخادم (HTTP $httpCode)")
            }
            val ok = json.optBoolean("ok", false)
            return ApiResult(
                ok = ok,
                code = if (ok) 200 else json.optInt("error_code", httpCode),
                description = json.optString("description", ""),
                result = json.opt("result"),
                retryAfter = json.optJSONObject("parameters")?.optInt("retry_after", 0) ?: 0
            )
        } finally {
            conn.disconnect()
        }
    }

    fun getMe() = call("getMe")

    fun getChat(chat: String) = call("getChat", JSONObject().put("chat_id", chat))

    fun getChatMember(chat: String, userId: Long) =
        call("getChatMember", JSONObject().put("chat_id", chat).put("user_id", userId))

    /**
     * نسخ أو تحويل مجموعة رسائل دفعة واحدة.
     * تلجرام يتجاهل تلقائياً الأرقام غير الموجودة ويحافظ على الألبومات داخل الدفعة.
     * يعيد عدد الرسائل التي وصلت فعلاً في result (JSONArray).
     */
    fun copyBatch(
        target: String,
        source: String,
        ids: List<Long>,
        forward: Boolean,
        silent: Boolean,
        removeCaption: Boolean
    ): ApiResult {
        val p = JSONObject()
            .put("chat_id", target)
            .put("from_chat_id", source)
            .put("message_ids", JSONArray(ids))
            .put("disable_notification", silent)
        if (!forward && removeCaption) p.put("remove_caption", true)
        return call(if (forward) "forwardMessages" else "copyMessages", p)
    }

    /** تحويل رسالة واحدة (نستخدمه لقراءة محتواها عبر محادثة المالك) */
    fun forwardOne(to: String, from: String, id: Long, silent: Boolean = true) =
        call("forwardMessage", JSONObject().put("chat_id", to).put("from_chat_id", from)
            .put("message_id", id).put("disable_notification", silent))

    /** نسخ رسالة واحدة مع إمكانية استبدال الكابشن أو الأزرار */
    fun copyOne(
        to: String, from: String, id: Long, silent: Boolean,
        captionHtml: String? = null, removeCaption: Boolean = false, removeButtons: Boolean = false
    ): ApiResult {
        val p = JSONObject().put("chat_id", to).put("from_chat_id", from)
            .put("message_id", id).put("disable_notification", silent)
        when {
            captionHtml != null -> p.put("caption", captionHtml).put("parse_mode", "HTML")
            removeCaption -> p.put("caption", "")
        }
        if (removeButtons) p.put("reply_markup", JSONObject().put("inline_keyboard", JSONArray()))
        return call("copyMessage", p)
    }

    fun sendMessage(
        to: String, html: String, silent: Boolean = false,
        replyMarkup: JSONObject? = null, parseHtml: Boolean = true
    ): ApiResult {
        val p = JSONObject().put("chat_id", to).put("text", html).put("disable_notification", silent)
        if (parseHtml) p.put("parse_mode", "HTML")
        if (replyMarkup != null) p.put("reply_markup", replyMarkup)
        return call("sendMessage", p)
    }

    fun sendMediaGroup(to: String, media: JSONArray, silent: Boolean) =
        call("sendMediaGroup", JSONObject().put("chat_id", to).put("media", media)
            .put("disable_notification", silent))

    fun deleteMessage(chat: String, id: Long) =
        call("deleteMessage", JSONObject().put("chat_id", chat).put("message_id", id))

    /** حذف حتى 100 رسالة دفعة واحدة */
    fun deleteMessages(chat: String, ids: JSONArray) =
        call("deleteMessages", JSONObject().put("chat_id", chat).put("message_ids", ids))

    /** يزيل تفاعل البوت (إن وُجد) من رسالة. نستخدم ردّه لمعرفة وجود الرسالة دون إرسال شيء */
    fun setReaction(chat: String, id: Long) =
        call("setMessageReaction", JSONObject().put("chat_id", chat).put("message_id", id)
            .put("reaction", JSONArray()))

    fun getFile(fileId: String) = call("getFile", JSONObject().put("file_id", fileId))

    /** تنزيل ملف من خوادم تلجرام (حتى 20MB حسب حدود Bot API) إلى out */
    @Throws(IOException::class)
    fun download(filePath: String, out: java.io.OutputStream) {
        val conn = URL("https://api.telegram.org/file/bot$token/$filePath").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 120_000
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            conn.inputStream.use { it.copyTo(out, 64 * 1024) }
        } finally {
            conn.disconnect()
        }
    }

    fun getUpdates(offset: Long, timeoutSec: Int) =
        call("getUpdates", JSONObject().put("offset", offset).put("timeout", timeoutSec)
            .put("allowed_updates", JSONArray().put("message")))
}
