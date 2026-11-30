package com.alshami.tgcopier

import org.json.JSONArray
import org.json.JSONObject

/**
 * معالجة محتوى الرسائل: التصنيف، الفلترة، وتعديل النص مع الحفاظ على التنسيق
 * (الخط العريض، الروابط، الاقتباس…) عبر تحويل النص إلى HTML.
 */
object Content {

    // ---------------- التصنيف ----------------

    fun category(m: JSONObject): String = when {
        m.has("text") -> "text"
        m.has("photo") -> "photo"
        m.has("video") || m.has("animation") || m.has("video_note") -> "video"
        m.has("document") -> "file"
        m.has("audio") || m.has("voice") -> "audio"
        else -> "other"
    }

    fun categoryName(c: String) = when (c) {
        "text" -> "نص"; "photo" -> "صورة"; "video" -> "فيديو"
        "file" -> "ملف"; "audio" -> "صوت"; else -> "أخرى"
    }

    private fun typeAllowed(cat: String, c: CopyConfig) = when (cat) {
        "text" -> c.typeText; "photo" -> c.typePhoto; "video" -> c.typeVideo
        "file" -> c.typeFile; "audio" -> c.typeAudio; else -> c.typeOther
    }

    fun text(m: JSONObject): String = if (m.has("text")) m.optString("text") else m.optString("caption", "")
    fun entities(m: JSONObject): JSONArray? = m.optJSONArray("entities") ?: m.optJSONArray("caption_entities")
    fun hasText(m: JSONObject) = m.has("text") || m.has("caption")

    fun hasButtons(m: JSONObject): Boolean =
        (m.optJSONObject("reply_markup")?.optJSONArray("inline_keyboard")?.length() ?: 0) > 0

    /** صالحة للدمج داخل ألبوم */
    fun albumType(m: JSONObject): String? = when {
        m.has("photo") -> "photo"
        m.has("video") && !m.has("animation") -> "video"
        m.has("document") && !m.has("animation") -> "document"
        m.has("audio") -> "audio"
        else -> null
    }

    fun originDate(m: JSONObject): Long =
        m.optJSONObject("forward_origin")?.optLong("date", 0) ?: m.optLong("forward_date", 0)

    fun fileId(m: JSONObject, type: String): String? = when (type) {
        "photo" -> m.optJSONArray("photo")?.let { arr ->
            if (arr.length() == 0) null else arr.getJSONObject(arr.length() - 1).optString("file_id")
        }
        else -> m.optJSONObject(type)?.optString("file_id")
    }

    private fun words(s: String): List<String> =
        s.split('\n', ',', '،').map { it.trim() }.filter { it.isNotEmpty() }

    /** يعيد سبب الاستبعاد، أو null إذا المنشور مقبول */
    fun filterReason(post: List<JSONObject>, c: CopyConfig): String? {
        val cats = post.map { category(it) }.toSet()
        if (cats.none { typeAllowed(it, c) })
            return "نوع غير مطلوب (${cats.joinToString { categoryName(it) }})"
        val allText = post.joinToString("\n") { text(it) }.lowercase()
        val exc = words(c.excludeWords).firstOrNull { allText.contains(it.lowercase()) }
        if (exc != null) return "يحتوي كلمة مستبعدة: $exc"
        val inc = words(c.includeWords)
        if (inc.isNotEmpty() && inc.none { allText.contains(it.lowercase()) })
            return "لا يحتوي الكلمات المطلوبة"
        if (c.skipWithButtons && post.any { hasButtons(it) }) return "فيه أزرار روابط (إعلان غالباً)"
        return null
    }

    // ---------------- التحويل إلى HTML ----------------

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun escAttr(s: String) = esc(s).replace("\"", "&quot;")

    private class Ev(val pos: Int, val close: Boolean, val start: Int, val len: Int, val tag: String)

    fun toHtml(text: String, entities: JSONArray?): String {
        if (entities == null || entities.length() == 0) return esc(text)
        val evs = ArrayList<Ev>()
        for (i in 0 until entities.length()) {
            val e = entities.optJSONObject(i) ?: continue
            val off = e.optInt("offset", -1)
            val len = e.optInt("length", 0)
            if (off < 0 || len <= 0 || off + len > text.length) continue
            val pair: Pair<String, String> = when (e.optString("type")) {
                "bold" -> "<b>" to "</b>"
                "italic" -> "<i>" to "</i>"
                "underline" -> "<u>" to "</u>"
                "strikethrough" -> "<s>" to "</s>"
                "spoiler" -> "<tg-spoiler>" to "</tg-spoiler>"
                "code" -> "<code>" to "</code>"
                "pre" -> {
                    val lang = e.optString("language", "")
                    if (lang.isEmpty()) "<pre>" to "</pre>"
                    else "<pre><code class=\"language-${escAttr(lang)}\">" to "</code></pre>"
                }
                "text_link" -> "<a href=\"${escAttr(e.optString("url"))}\">" to "</a>"
                "text_mention" -> {
                    val uid = e.optJSONObject("user")?.optLong("id") ?: 0L
                    "<a href=\"tg://user?id=$uid\">" to "</a>"
                }
                "blockquote" -> "<blockquote>" to "</blockquote>"
                "expandable_blockquote" -> "<blockquote expandable>" to "</blockquote>"
                else -> continue
            }
            evs.add(Ev(off, false, off, len, pair.first))
            evs.add(Ev(off + len, true, off, len, pair.second))
        }
        // الإغلاق قبل الفتح في نفس الموضع، والداخلي يُغلق أولاً، والخارجي يُفتح أولاً
        evs.sortWith(compareBy<Ev>({ it.pos }, { if (it.close) 0 else 1 },
            { if (it.close) -it.start else -it.len }, { if (it.close) it.len else 0 }))
        val sb = StringBuilder()
        var last = 0
        for (ev in evs) {
            if (ev.pos > last) { sb.append(esc(text.substring(last, ev.pos))); last = ev.pos }
            sb.append(ev.tag)
        }
        if (last < text.length) sb.append(esc(text.substring(last)))
        return sb.toString()
    }

    /** طول النص المرئي (بدون وسوم HTML) لمقارنته بحدود تلجرام */
    fun visibleLength(html: String): Int =
        html.replace(Regex("<[^>]+>"), "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
            .length

    fun parseReplacements(raw: String): List<Pair<String, String>> =
        raw.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.map { line ->
            val i = line.indexOf("=>")
            if (i < 0) line.trim() to "" else line.substring(0, i).trim() to line.substring(i + 2).trim()
        }.filter { it.first.isNotEmpty() }

    private val linkTag = Regex("<a href=\"[^\"]*\">(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
    private val rawUrl = Regex("(https?://|www\\.|t\\.me/|telegram\\.me/)[^\\s<]+", RegexOption.IGNORE_CASE)
    private val mention = Regex("(?<![\\w.@])@[A-Za-z][A-Za-z0-9_]{3,}")

    /**
     * يطبّق الاستبدال والحذف والتوقيع.
     * يعيد HTML الجديد، أو null إذا لم يتغيّر شيء (فنستخدم النسخ العادي الأسرع).
     */
    fun transform(text: String, entities: JSONArray?, c: CopyConfig, withSignature: Boolean): String? {
        val original = toHtml(text, entities)
        var h = original
        for ((a, b) in parseReplacements(c.replacements)) h = h.replace(esc(a), esc(b))
        if (c.removeLinks) {
            h = linkTag.replace(h) { it.groupValues[1] }
            h = rawUrl.replace(h, "")
        }
        if (c.removeMentions) h = mention.replace(h, "")
        if (h != original) {
            h = h.replace(Regex("[ \\t]+\\n"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
        }
        val sig = c.signature.trim()
        if (withSignature && sig.isNotEmpty()) h = if (h.isBlank()) esc(sig) else "$h\n\n${esc(sig)}"
        return if (h == original) null else h
    }
}
