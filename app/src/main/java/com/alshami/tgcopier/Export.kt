package com.alshami.tgcopier

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * يكتب ملفات التصدير في مجلد التنزيلات: Download/TgCopier/<اسم المجلد>/
 * أندرويد 10+ عبر MediaStore (بلا صلاحيات)، وما قبله عبر الملفات مباشرة.
 */
class ExportWriter(private val ctx: Context, val folder: String) {

    val relPath = "${Environment.DIRECTORY_DOWNLOADS}/TgCopier/$folder/"

    /** يكتب ملفاً (ويستبدله إن وُجد). يعيد true عند النجاح */
    fun write(name: String, mime: String, body: (OutputStream) -> Unit): Boolean {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val r = ctx.contentResolver
                var uri: Uri? = find(name)
                if (uri == null) {
                    val v = ContentValues()
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    v.put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                }
                if (uri == null) return false
                val out: OutputStream = r.openOutputStream(uri, "wt") ?: return false
                out.use { body(it) }
                return true
            }
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TgCopier/$folder")
            dir.mkdirs()
            FileOutputStream(File(dir, name)).use { body(it) }
            return true
        } catch (e: Exception) {
            return false
        }
    }

    private fun find(name: String): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        var id = -1L
        val c = ctx.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(relPath, name), null
        )
        if (c != null) {
            try { if (c.moveToFirst()) id = c.getLong(0) } finally { c.close() }
        }
        return if (id >= 0) Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString()) else null
    }

    companion object {
        /** روابط كل ملفات مجلد تصدير (للمشاركة إلى درايف). أندرويد 10+ فقط */
        fun listUris(ctx: Context, folder: String): ArrayList<Uri> {
            val out = ArrayList<Uri>()
            if (Build.VERSION.SDK_INT < 29) return out
            val rel = "${Environment.DIRECTORY_DOWNLOADS}/TgCopier/$folder/"
            val c = ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?", arrayOf(rel), null
            ) ?: return out
            try {
                while (c.moveToNext())
                    out.add(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0).toString()))
            } finally { c.close() }
            return out
        }

        fun safeName(s: String): String =
            s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim().take(80).ifEmpty { "file" }
    }
}

/** منشور واحد في التصدير (الألبوم منشور واحد بعدة ملفات) */
class ExportPost(val id: Long, val date: Long, var html: String, val group: String) {
    val files = ArrayList<Pair<String, String>>()   // (اسم الملف، النوع: photo/video/audio/file)
    val skipped = ArrayList<String>()                // وصف الملفات الأكبر من 20MB
}

object ExportPage {
    fun build(title: String, source: String, posts: List<ExportPost>, link: (Long) -> String?): String {
        val sb = StringBuilder()
        sb.append("""<!DOCTYPE html><html lang="ar" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>${Content.esc(title)}</title>
<style>
body{margin:0;background:#0B1220;color:#E8EEF6;font-family:system-ui,Tahoma,sans-serif;line-height:1.7}
header{padding:24px 16px;background:#121B2A;border-bottom:1px solid #22314A}
h1{margin:0;font-size:22px}.sub{color:#8496AD;font-size:13px;margin-top:4px}
main{max-width:760px;margin:0 auto;padding:16px}
.post{background:#121B2A;border:1px solid #22314A;border-radius:16px;padding:14px 16px;margin-bottom:12px}
.meta{color:#8496AD;font-size:12px;margin-bottom:8px;display:flex;gap:10px}
.meta a{color:#2AABEE;text-decoration:none}
.text{white-space:pre-wrap;word-wrap:break-word}
.media{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:6px;margin-top:10px}
.media img,.media video{width:100%;border-radius:10px;display:block;background:#18233A}
.file{display:block;margin-top:8px;padding:10px 12px;background:#18233A;border-radius:10px;color:#2AABEE;text-decoration:none}
.skip{margin-top:8px;color:#F5A524;font-size:13px}
blockquote{border-right:3px solid #2AABEE;margin:6px 0;padding-right:10px;color:#B9C6D8}
a{color:#2AABEE}
</style></head><body>
<header><h1>${Content.esc(title)}</h1><div class="sub">${Content.esc(source)} · ${posts.size} منشور · تصدير ناسخ القنوات</div></header><main>
""")
        val fmt = java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.US)
        for (p in posts) {
            sb.append("<div class=\"post\"><div class=\"meta\"><span>#${p.id}</span>")
            if (p.date > 0) sb.append("<span>${fmt.format(java.util.Date(p.date * 1000))}</span>")
            link(p.id)?.let { sb.append("<a href=\"$it\">فتح في تلجرام</a>") }
            sb.append("</div>")
            if (p.html.isNotBlank()) sb.append("<div class=\"text\">${p.html}</div>")
            val pics = p.files.filter { it.second == "photo" || it.second == "video" }
            if (pics.isNotEmpty()) {
                sb.append("<div class=\"media\">")
                for ((f, t) in pics) {
                    val u = Uri.encode(f)
                    if (t == "photo") sb.append("<a href=\"$u\"><img loading=\"lazy\" src=\"$u\"></a>")
                    else sb.append("<video controls preload=\"none\" src=\"$u\"></video>")
                }
                sb.append("</div>")
            }
            for ((f, t) in p.files) if (t != "photo" && t != "video")
                sb.append("<a class=\"file\" href=\"${Uri.encode(f)}\">${Content.esc(f)}</a>")
            for (s in p.skipped) sb.append("<div class=\"skip\">${Content.esc(s)}</div>")
            sb.append("</div>\n")
        }
        sb.append("</main></body></html>")
        return sb.toString()
    }
}
