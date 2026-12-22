package com.alshami.tgcopier

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** إعدادات النسخ كما أدخلها المستخدم */
data class CopyConfig(
    // الأساسيات
    val token: String = "",
    val source: String = "",
    val target: String = "",
    val ownerId: Long = 0,           // معرّف صاحب البوت (للتقارير والأوامر والفحص)
    // النطاق
    val startId: Long = 1,
    val endId: Long = 0,             // 0 = حتى آخر القناة
    val missingLimit: Int = 300,     // أرقام فارغة متتالية قبل اعتبار المصدر انتهى
    // التوقيت
    val delaySec: Double = 6.0,      // الوقت بين كل منشور
    val delayMaxSec: Double = 0.0,   // غير مستخدم حالياً
    val randomDelay: Boolean = false, // انتظار عشوائي حول المدة المحددة
    val delayUnit: Int = 0,          // وحدة العرض: 0 ثانية، 1 دقيقة، 2 ساعة
    val batch: Int = 1,
    val dailyLimit: Int = 0,         // 0 = بلا حد
    val hoursOn: Boolean = false,
    val hourFrom: Int = 8,
    val hourTo: Int = 23,
    // طريقة الإرسال
    val forward: Boolean = false,
    val removeCaption: Boolean = false,
    val silent: Boolean = true,
    val watch: Boolean = false,
    val watchEverySec: Int = 60,
    // تعديل المحتوى
    val replacements: String = "",
    val removeLinks: Boolean = false,
    val removeMentions: Boolean = false,
    val removeButtons: Boolean = false,
    val signature: String = "",
    // الفلترة
    val typeText: Boolean = true,
    val typePhoto: Boolean = true,
    val typeVideo: Boolean = true,
    val typeFile: Boolean = true,
    val typeAudio: Boolean = true,
    val typeOther: Boolean = true,
    val includeWords: String = "",
    val excludeWords: String = "",
    val skipWithButtons: Boolean = false,
    // التقارير
    val reportOn: Boolean = true,
    val reportEvery: Int = 0,        // 0 = عند الانتهاء والخطأ فقط
    val commandsOn: Boolean = true
) {
    /** الوضع الذكي يعمل دائماً عند وجود معرّف المالك (يحافظ على الألبومات ويتيح الفلاتر) */
    val needsInspect: Boolean get() = ownerId != 0L

    /** هل فعّل المستخدم فلتراً أو تعديلاً (يتطلب معرّف المالك) */
    val usesFilters: Boolean
        get() = !(typeText && typePhoto && typeVideo && typeFile && typeAudio && typeOther) ||
                excludeWords.isNotBlank() ||
                (!forward && (replacements.isNotBlank() || removeLinks || removeMentions ||
                        removeButtons || signature.isNotBlank()))
}

/** التقدّم المحفوظ: أين وصل النسخ */
data class Progress(
    val source: String,
    val target: String,
    val nextId: Long,
    val lastFoundId: Long,
    val copied: Long = 0,
    val skipped: Long = 0,           // أرقام غير موجودة/محذوفة
    val filtered: Long = 0,          // استبعدتها الفلاتر
    val failed: Long = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val finished: Boolean = false
)

object Prefs {
    private const val FILE = "tgcopier"
    private fun sp(ctx: Context): SharedPreferences = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun saveConfig(ctx: Context, c: CopyConfig) {
        sp(ctx).edit()
            .putString("token", c.token).putString("source", c.source).putString("target", c.target)
            .putLong("ownerId", c.ownerId)
            .putLong("startId", c.startId).putLong("endId", c.endId).putInt("missingLimit", c.missingLimit)
            .putString("delaySec", c.delaySec.toString()).putString("delayMaxSec", c.delayMaxSec.toString()).putBoolean("randomDelay", c.randomDelay).putInt("delayUnit", c.delayUnit)
            .putInt("batch", c.batch).putInt("dailyLimit", c.dailyLimit)
            .putBoolean("hoursOn", c.hoursOn).putInt("hourFrom", c.hourFrom).putInt("hourTo", c.hourTo)
            .putBoolean("forward", c.forward).putBoolean("removeCaption", c.removeCaption)
            .putBoolean("silent", c.silent).putBoolean("watch", c.watch).putInt("watchEverySec", c.watchEverySec)
            .putString("replacements", c.replacements).putBoolean("removeLinks", c.removeLinks)
            .putBoolean("removeMentions", c.removeMentions).putBoolean("removeButtons", c.removeButtons)
            .putString("signature", c.signature)
            .putBoolean("typeText", c.typeText).putBoolean("typePhoto", c.typePhoto)
            .putBoolean("typeVideo", c.typeVideo).putBoolean("typeFile", c.typeFile)
            .putBoolean("typeAudio", c.typeAudio).putBoolean("typeOther", c.typeOther)
            .putString("includeWords", c.includeWords).putString("excludeWords", c.excludeWords)
            .putBoolean("skipWithButtons", c.skipWithButtons)
            .putBoolean("reportOn", c.reportOn).putInt("reportEvery", c.reportEvery)
            .putBoolean("commandsOn", c.commandsOn)
            .apply()
    }

    fun loadConfig(ctx: Context): CopyConfig {
        val p = sp(ctx)
        val d = CopyConfig()
        fun s(k: String, def: String) = p.getString(k, def) ?: def
        return CopyConfig(
            token = s("token", ""), source = s("source", ""), target = s("target", ""),
            ownerId = p.getLong("ownerId", 0),
            startId = p.getLong("startId", d.startId), endId = p.getLong("endId", d.endId),
            missingLimit = p.getInt("missingLimit", d.missingLimit),
            delaySec = s("delaySec", "6").toDoubleOrNull() ?: 6.0,
            delayMaxSec = s("delayMaxSec", "0").toDoubleOrNull() ?: 0.0,
            randomDelay = p.getBoolean("randomDelay", false),
            delayUnit = p.getInt("delayUnit", 0),
            batch = p.getInt("batch", d.batch), dailyLimit = p.getInt("dailyLimit", 0),
            hoursOn = p.getBoolean("hoursOn", false), hourFrom = p.getInt("hourFrom", 8),
            hourTo = p.getInt("hourTo", 23),
            forward = p.getBoolean("forward", false), removeCaption = p.getBoolean("removeCaption", false),
            silent = p.getBoolean("silent", true), watch = p.getBoolean("watch", false),
            watchEverySec = p.getInt("watchEverySec", 60),
            replacements = s("replacements", ""), removeLinks = p.getBoolean("removeLinks", false),
            removeMentions = p.getBoolean("removeMentions", false),
            removeButtons = p.getBoolean("removeButtons", false), signature = s("signature", ""),
            typeText = p.getBoolean("typeText", true), typePhoto = p.getBoolean("typePhoto", true),
            typeVideo = p.getBoolean("typeVideo", true), typeFile = p.getBoolean("typeFile", true),
            typeAudio = p.getBoolean("typeAudio", true), typeOther = p.getBoolean("typeOther", true),
            includeWords = s("includeWords", ""), excludeWords = s("excludeWords", ""),
            skipWithButtons = p.getBoolean("skipWithButtons", false),
            reportOn = p.getBoolean("reportOn", true), reportEvery = p.getInt("reportEvery", 0),
            commandsOn = p.getBoolean("commandsOn", true)
        )
    }

    fun saveProgress(ctx: Context, g: Progress) {
        sp(ctx).edit()
            .putString("pg_source", g.source).putString("pg_target", g.target)
            .putLong("pg_next", g.nextId).putLong("pg_lastFound", g.lastFoundId)
            .putLong("pg_copied", g.copied).putLong("pg_skipped", g.skipped)
            .putLong("pg_filtered", g.filtered).putLong("pg_failed", g.failed)
            .putLong("pg_startedAt", g.startedAt).putBoolean("pg_finished", g.finished)
            .apply()
    }

    fun loadProgress(ctx: Context): Progress? {
        val p = sp(ctx)
        if (!p.contains("pg_next")) return null
        return Progress(
            source = p.getString("pg_source", "") ?: "", target = p.getString("pg_target", "") ?: "",
            nextId = p.getLong("pg_next", 1), lastFoundId = p.getLong("pg_lastFound", 0),
            copied = p.getLong("pg_copied", 0), skipped = p.getLong("pg_skipped", 0),
            filtered = p.getLong("pg_filtered", 0), failed = p.getLong("pg_failed", 0),
            startedAt = p.getLong("pg_startedAt", 0), finished = p.getBoolean("pg_finished", false)
        )
    }

    fun clearProgress(ctx: Context) {
        val e = sp(ctx).edit()
        listOf("pg_source", "pg_target", "pg_next", "pg_lastFound", "pg_copied", "pg_skipped",
            "pg_filtered", "pg_failed", "pg_startedAt", "pg_finished").forEach { e.remove(it) }
        e.remove("next_at")
        e.putLong("scan_base", 0)
        e.apply()
    }

    // ---------- تقدير آخر منشور في المصدر ----------
    fun srcLast(ctx: Context, src: String): Long {
        val p = sp(ctx)
        return if (p.getString("srcLast_for", "") == src) p.getLong("srcLast", 0) else 0
    }
    fun srcLastAge(ctx: Context, src: String): Long {
        val p = sp(ctx)
        if (p.getString("srcLast_for", "") != src) return Long.MAX_VALUE
        return System.currentTimeMillis() - p.getLong("srcLast_at", 0)
    }
    /** stamp = true عند تقدير جديد كامل (يعيد ضبط عمر التقدير) */
    fun setSrcLast(ctx: Context, src: String, id: Long, stamp: Boolean = false) {
        val e = sp(ctx).edit().putLong("srcLast", id).putString("srcLast_for", src)
        if (stamp) e.putLong("srcLast_at", System.currentTimeMillis())
        e.apply()
    }

    // ---------- نتيجة فحص المصدر ----------
    class Scan(val total: Long, val exact: Boolean, val baseDone: Long, val first: Long, val last: Long)

    fun setScan(ctx: Context, src: String, total: Long, exact: Boolean, baseDone: Long, first: Long, last: Long) {
        sp(ctx).edit().putString("scan_for", src).putLong("scan_total", total)
            .putBoolean("scan_exact", exact).putLong("scan_base", baseDone)
            .putLong("scan_first", first).putLong("scan_last", last).apply()
    }

    fun setExportFolder(ctx: Context, f: String) { sp(ctx).edit().putString("exp_folder", f).apply() }
    fun exportFolder(ctx: Context): String = sp(ctx).getString("exp_folder", "") ?: ""

    /** "التاريخ|العنوان" لأول وآخر منشور */
    fun setScanInfo(ctx: Context, src: String, firstInfo: String, lastInfo: String) {
        sp(ctx).edit().putString("scan_info_for", src).putString("scan_finfo", firstInfo)
            .putString("scan_linfo", lastInfo).apply()
    }

    fun scanInfo(ctx: Context, src: String): Pair<String, String>? {
        val p = sp(ctx)
        if (p.getString("scan_info_for", "") != src) return null
        val f = p.getString("scan_finfo", "") ?: ""
        if (f.isEmpty()) return null
        return f to (p.getString("scan_linfo", "") ?: "")
    }

    fun scanFirst(ctx: Context, src: String): Long = scan(ctx, src)?.first ?: 0L

    fun clearScan(ctx: Context) {
        val e = sp(ctx).edit()
        listOf("scan_for", "scan_total", "scan_exact", "scan_base", "scan_first", "scan_last").forEach { e.remove(it) }
        e.apply()
    }

    fun scan(ctx: Context, src: String): Scan? {
        val p = sp(ctx)
        if (p.getString("scan_for", "") != src || !p.contains("scan_total")) return null
        return Scan(p.getLong("scan_total", 0), p.getBoolean("scan_exact", false), p.getLong("scan_base", 0),
            p.getLong("scan_first", 0), p.getLong("scan_last", 0))
    }

    // ---------- موعد المنشور التالي ----------
    fun nextAt(ctx: Context): Long = sp(ctx).getLong("next_at", 0)
    fun setNextAt(ctx: Context, t: Long) { sp(ctx).edit().putLong("next_at", t).apply() }

    // ---------- عدّاد اليوم (للحد اليومي) ----------
    private fun todayKey() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    fun todayCount(ctx: Context): Int {
        val p = sp(ctx)
        return if (p.getString("day_key", "") == todayKey()) p.getInt("day_count", 0) else 0
    }

    fun addToday(ctx: Context, n: Int) {
        if (n <= 0) return
        val c = todayCount(ctx) + n
        sp(ctx).edit().putString("day_key", todayKey()).putInt("day_count", c).apply()
    }

    // ---------- أدوات تحويل المدخلات ----------

    /** يحوّل رابط/اسم القناة إلى صيغة يقبلها تلجرام: @name أو -100id */
    fun normalizeChat(input: String): String {
        var s = input.trim()
        if (s.isEmpty()) return s
        s = s.removePrefix("https://").removePrefix("http://")
        if (s.startsWith("t.me/") || s.startsWith("telegram.me/")) {
            val parts = s.substringAfter("/").split("/").filter { it.isNotEmpty() }
            if (parts.isEmpty()) return ""
            if (parts[0] == "c" && parts.size >= 2 && parts[1].all { it.isDigit() }) return "-100" + parts[1]
            val name = if (parts[0] == "s" && parts.size > 1) parts[1] else parts[0]
            return "@$name"
        }
        if (s.startsWith("@") || s.startsWith("-")) return s
        if (s.all { it.isDigit() }) return "-100$s"
        return "@$s"
    }

    /** يقبل رقماً أو رابط منشور ويعيد رقم الرسالة */
    fun parseMessageId(input: String, default: Long): Long {
        val s = input.trim().substringBefore("?").trimEnd('/')
        if (s.isEmpty()) return default
        s.toLongOrNull()?.let { return it }
        return s.substringAfterLast("/").toLongOrNull() ?: default
    }
}
