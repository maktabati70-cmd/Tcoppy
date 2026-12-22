package com.alshami.tgcopier

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * خدمة أمامية تنفّذ النسخ في الخلفية.
 * طريقتان للعمل:
 *  - سريعة: copyMessages/forwardMessages دفعة واحدة (عند عدم وجود فلاتر أو تعديل).
 *  - ذكية: تقرأ كل رسالة (بتحويلها مؤقتاً لمحادثة المالك ثم حذفها) لتفلترها وتعدّل نصها.
 */
class CopyService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_DELETE = "delete"
        const val ACTION_SCAN = "scan"
        const val ACTION_EXPORT = "export"
        private const val CHANNEL_ID = "copy_progress"
        private const val NOTIF_ID = 7001
        private const val MAX_LOG = 300

        @Volatile var running = false
            private set
        @Volatile var status = "متوقف"
            private set
        @Volatile private var stopRequested = false
        @Volatile var sessionStartId = 0L
            private set
        @Volatile var sessionStartMs = 0L
            private set
        @Volatile var sessionStartCopied = 0L
            private set

        private val logLines = ArrayDeque<String>()
        private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

        fun log(msg: String) {
            synchronized(logLines) {
                logLines.addFirst("[${timeFmt.format(Date())}] $msg")
                while (logLines.size > MAX_LOG) logLines.removeLast()
            }
        }

        fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }
        fun clearLog() = synchronized(logLines) { logLines.clear() }

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, CopyService::class.java).setAction(ACTION_START))
        }

        /** حالة الحذف لعرضها في الواجهة */
        @Volatile var deleting = false
            private set
        @Volatile var delDone = 0L
            private set
        @Volatile var delTotal = 0L
            private set

        @Volatile var scanning = false
            private set
        @Volatile var scanDone = 0L
            private set
        @Volatile var scanTotal = 0L
            private set
        @Volatile var scanFound = 0L
            private set

        @Volatile var exporting = false
            private set
        @Volatile var expPosts = 0L
            private set
        @Volatile var expFiles = 0L
            private set

        fun startExport(ctx: Context, withMedia: Boolean) {
            ctx.startForegroundService(Intent(ctx, CopyService::class.java).setAction(ACTION_EXPORT)
                .putExtra("media", withMedia))
        }

        fun startScan(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, CopyService::class.java).setAction(ACTION_SCAN))
        }

        /** spec: أرقام/روابط/نطاقات، أو all = كل محتوى القناة */
        fun startDelete(ctx: Context, chat: String, spec: String, all: Boolean, resetProgress: Boolean) {
            ctx.startForegroundService(Intent(ctx, CopyService::class.java).setAction(ACTION_DELETE)
                .putExtra("chat", chat).putExtra("spec", spec).putExtra("all", all)
                .putExtra("reset", resetProgress))
        }

        /** يحوّل "120-150، t.me/ch/77، 90" إلى قائمة أرقام مرتبة. null = صيغة خاطئة */
        fun parseSpec(spec: String): List<Long>? {
            val out = sortedSetOf<Long>()
            for (raw in spec.split(Regex("[\\s,،]+"))) {
                val t = raw.trim()
                if (t.isEmpty()) continue
                val m = Regex("^(\\d+)-(\\d+)$").find(t)
                if (m != null) {
                    val a = m.groupValues[1].toLong(); val b = m.groupValues[2].toLong()
                    if (a < 1 || b < a || b - a > 100_000) return null
                    for (i in a..b) out.add(i)
                } else {
                    val id = Prefs.parseMessageId(t, -1)
                    if (id < 1) return null
                    out.add(id)
                }
            }
            return out.toList()
        }

        fun stop(ctx: Context) {
            stopRequested = true
            ctx.startService(Intent(ctx, CopyService::class.java).setAction(ACTION_STOP))
        }
    }

    /** نتيجة خطوة نسخ واحدة */
    private sealed class Out {
        class Done(
            val copied: Int = 0, val missing: Int = 0, val filtered: Int = 0, val failed: Int = 0,
            val next: Long, val lastFound: Long = -1, val sent: Boolean = false
        ) : Out()
        class Rate(val sec: Int) : Out()
        class Fatal(val msg: String) : Out()
        class Net(val msg: String) : Out()
    }

    private var worker: Thread? = null
    private var poller: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private lateinit var cfg: CopyConfig
    private lateinit var api: TelegramApi
    private var owner = ""
    @Volatile private var current: Progress? = null
    /** رسائل قُرئت مسبقاً أثناء تجميع الألبوم (null = غير موجودة) */
    private val peeked = HashMap<Long, JSONObject?>()
    private var skipSys = 0      // رسائل نظام في التتابع الحالي

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground("جارِ التحضير…")
        when (intent?.action) {
            ACTION_STOP -> {
                stopRequested = true
                if (worker?.isAlive != true) finishService()
            }
            ACTION_EXPORT -> if (!running) {
                stopRequested = false
                running = true
                acquireWakeLock()
                val media = intent?.getBooleanExtra("media", true) ?: true
                worker = Thread({ runExport(media) }, "export-worker").also { it.start() }
            }
            ACTION_SCAN -> if (!running) {
                stopRequested = false
                running = true
                acquireWakeLock()
                worker = Thread({ runScan() }, "scan-worker").also { it.start() }
            }
            ACTION_DELETE -> if (!running) {
                stopRequested = false
                running = true
                acquireWakeLock()
                val chat = intent?.getStringExtra("chat") ?: ""
                val spec = intent?.getStringExtra("spec") ?: ""
                val all = intent?.getBooleanExtra("all", false) ?: false
                val reset = intent?.getBooleanExtra("reset", false) ?: false
                worker = Thread({ runDelete(chat, spec, all, reset) }, "delete-worker").also { it.start() }
            }
            else -> if (!running) {
                stopRequested = false
                running = true
                acquireWakeLock()
                worker = Thread({ runCopy() }, "copy-worker").also { it.start() }
            }
        }
        return START_NOT_STICKY
    }

    // =====================================================================
    //                             الحلقة الرئيسية
    // =====================================================================

    private fun runCopy() {
        cfg = Prefs.loadConfig(this)
        api = TelegramApi(cfg.token)
        owner = if (cfg.ownerId != 0L) cfg.ownerId.toString() else ""
        peeked.clear()
        // إذا قصّر المستخدم المدة، لا ننتظر الموعد القديم الأطول
        val maxMs = (cfg.delaySec * (if (cfg.randomDelay) 1.5 else 1.0) * 1000).toLong()
        val now = System.currentTimeMillis()
        if (Prefs.nextAt(this) > now + maxMs) Prefs.setNextAt(this, now + maxMs)

        val saved = Prefs.loadProgress(this)
        var pg = if (saved != null && saved.source == cfg.source && saved.target == cfg.target) {
            log("استئناف من الرسالة رقم ${saved.nextId}")
            saved.copy(finished = false)
        } else {
            log("بدء نسخ جديد من الرسالة رقم ${cfg.startId}")
            Progress(cfg.source, cfg.target, cfg.startId, cfg.startId - 1)
        }
        Prefs.saveProgress(this, pg)
        current = pg
        sessionStartId = pg.nextId
        sessionStartMs = System.currentTimeMillis()
        sessionStartCopied = pg.copied

        var errorStop = false
        var errorMsg = ""
        var missingStreak = 0
        var watching = false
        var netRetries = 0
        var lastReportAt = pg.copied
        var jumpedTo = -1L          // آخر رقم قفزنا إليه بالبحث السريع (لا نعيد فحصه)

        try {
            // ---------- فحص قبل البدء ----------
            if (cfg.needsInspect) {
                log("🧠 الوضع الذكي: قراءة كل منشور قبل نسخه (يحافظ على الألبومات)")
                val r = api.getChat(owner)
                if (!r.ok) throw IllegalStateException(
                    "لا يمكن الوصول لمحادثتك مع البوت — افتح البوت واضغط Start ثم أعد المحاولة")
            }
            else log("ℹ بدون معرّفك: تخطّي الأرقام الفارغة أبطأ والألبومات تُرسل صوراً منفصلة")
            // الرسالة المثبتة في المصدر تعني أن المحتوى يمتد على الأقل حتى رقمها
            val sc = api.getChat(cfg.source)
            if (!sc.ok) throw IllegalStateException(translate(sc.description, "source"))
            val minEnd = (sc.result as? JSONObject)?.optJSONObject("pinned_message")?.optLong("message_id") ?: 0L
            if (cfg.commandsOn && owner.isNotEmpty()) startPoller()

            // إن سبق فحص القناة نعرف أول منشور فنبدأ منه مباشرة
            val known = Prefs.scanFirst(this, cfg.source)
            if (known > pg.nextId && pg.copied + pg.filtered + pg.failed == 0L) {
                pg = pg.copy(skipped = pg.skipped + (known - pg.nextId), nextId = known)
                Prefs.saveProgress(this, pg); current = pg
                log("البدء من أول منشور في القناة")
            }

            loop@ while (!stopRequested) {
                if (!waitSchedule()) break@loop
                if (!waitGap()) break@loop

                // ---------- وضع المراقبة ----------
                if (watching) {
                    setStatus("👀 مراقبة الجديد… الموضع ${pg.nextId}")
                    var probe = pg.nextId
                    var found = false
                    for (i in 0 until 5) {           // ننظر للأمام تحسباً لرسائل محذوفة
                        if (stopRequested) break@loop
                        when (val o = step(probe, 1)) {
                            is Out.Rate -> { sleepSec(o.sec + 1.0); break }
                            is Out.Fatal -> { errorStop = true; errorMsg = o.msg; break@loop }
                            is Out.Net -> break
                            is Out.Done -> {
                                if (o.lastFound >= 0) {
                                    pg = apply(pg, o, extraSkipped = (probe - pg.nextId).toInt())
                                    Prefs.saveProgress(this, pg); current = pg
                                    Prefs.addToday(this, o.copied)
                                    if (o.sent) { found = true; break }
                                }
                                probe = o.next
                            }
                        }
                    }
                    if (found) setGap() else sleepSec(60.0)
                    continue@loop
                }

                // ---------- اكتمال النطاق المحدد ----------
                if (cfg.endId > 0 && pg.nextId > cfg.endId) {
                    log("🏁 اكتمل النسخ حتى نقطة التوقف المحددة")
                    pg = pg.copy(finished = true); Prefs.saveProgress(this, pg); current = pg
                    if (cfg.watch) { report("🏁 اكتمل النسخ، وبدأت مراقبة الجديد.\n" + summary(pg)); watching = true; continue@loop }
                    break@loop
                }

                val from = pg.nextId
                var count = if (cfg.needsInspect) 1 else cfg.batch.coerceIn(1, 100)
                if (cfg.endId > 0) count = minOf(count.toLong(), cfg.endId - from + 1).toInt()
                if (cfg.dailyLimit > 0) count = minOf(count, (cfg.dailyLimit - Prefs.todayCount(this)).coerceAtLeast(1))
                setStatus(if (missingStreak > 0) "البحث عن المنشور التالي…" else "نشر المنشور ${postNo()}")

                var outcome: Out? = null
                if (cfg.needsInspect && missingStreak >= 1 && from != jumpedTo) {
                    val span = if (cfg.endId > 0) minOf(100L, cfg.endId - from + 1).toInt() else 100
                    setStatus("البحث عن المنشور التالي…")
                    val f = firstExisting(from, span)
                    when {
                        f == -1L -> outcome = Out.Done(missing = span, next = from + span)
                        f > from -> { outcome = Out.Done(missing = (f - from).toInt(), next = f); jumpedTo = f }
                        // f == from أو غير معروف: نتابع بالطريقة العادية
                    }
                }

                when (val o = outcome ?: step(from, count)) {
                    is Out.Rate -> {
                        log("⏳ تلجرام طلب الانتظار ${o.sec} ثانية (حد السرعة)")
                        sleepSec(o.sec + 1.0); continue@loop
                    }
                    is Out.Net -> {
                        netRetries++
                        log("⚠ خطأ شبكة (${o.msg}) — محاولة $netRetries/5")
                        if (netRetries >= 5) {
                            pg = pg.copy(failed = pg.failed + count, nextId = from + count)
                            Prefs.saveProgress(this, pg); current = pg
                            log("⛔ تعذّر نشر منشور بعد 5 محاولات، تم الانتقال للتالي")
                            netRetries = 0
                        } else sleepSec(10.0)
                        continue@loop
                    }
                    is Out.Fatal -> {
                        log("❌ خطأ يمنع المتابعة: ${o.msg}")
                        errorStop = true; errorMsg = o.msg
                        break@loop
                    }
                    is Out.Done -> {
                        netRetries = 0
                        pg = apply(pg, o)
                        Prefs.addToday(this, o.copied)
                        if (o.lastFound >= 0) skipSys = 0
                        missingStreak = if (o.lastFound >= 0) 0 else missingStreak + (o.next - from).toInt()
                        Prefs.saveProgress(this, pg); current = pg
                        if (pg.nextId > Prefs.srcLast(this, cfg.source)) Prefs.setSrcLast(this, cfg.source, pg.nextId)
                        updateNotification(pg)

                        if (cfg.reportEvery > 0 && pg.copied - lastReportAt >= cfg.reportEvery) {
                            lastReportAt = pg.copied
                            report("📊 تقرير دوري\n" + summary(pg))
                        }

                        // ---------- اكتشاف نهاية القناة ----------
                        if (cfg.endId == 0L && missingStreak >= cfg.missingLimit && pg.nextId > minEnd &&
                            cfg.needsInspect && aheadHasAnything(pg.nextId)) {
                            missingStreak = 0       // توجد رسائل لاحقة: ليست النهاية
                        }
                        if (cfg.endId == 0L && missingStreak >= cfg.missingLimit && pg.nextId > minEnd) {
                            log("🏁 وصل النسخ إلى آخر منشور في القناة")
                            pg = pg.copy(nextId = pg.lastFoundId + 1,
                                skipped = maxOf(0, pg.skipped - missingStreak), finished = true)
                            Prefs.saveProgress(this, pg); current = pg
                            missingStreak = 0
                            if (cfg.watch) {
                                report("🏁 انتهى نسخ القناة، وبدأت مراقبة الجديد.\n" + summary(pg))
                                log("👀 بدء مراقبة المنشورات الجديدة")
                                watching = true; continue@loop
                            }
                            break@loop
                        }
                        if (o.sent) setGap() else sleepSec(0.15)
                    }
                }
            }
        } catch (e: InterruptedException) {
            // إيقاف
        } catch (e: IllegalStateException) {
            log("❌ ${e.message}"); errorStop = true; errorMsg = e.message ?: ""
        } catch (e: IOException) {
            log("❌ تعذّر الاتصال: ${e.message}"); errorStop = true; errorMsg = "تعذّر الاتصال بتلجرام"
        } catch (e: Exception) {
            log("❌ خطأ غير متوقع: ${e.message}"); errorStop = true; errorMsg = e.message ?: "خطأ"
        }

        Prefs.saveProgress(this, pg); current = pg
        when {
            errorStop -> report("❌ توقف النسخ بسبب خطأ:\n$errorMsg\n\n" + summary(pg))
            stopRequested -> { log("⏸ تم الإيقاف — الموضع محفوظ عند ${pg.nextId}"); report("⏸ تم إيقاف النسخ.\n" + summary(pg)) }
            pg.finished -> report("🏁 اكتمل النسخ بنجاح.\n" + summary(pg))
        }
        setStatus(when {
            errorStop -> "❌ توقف بسبب خطأ — راجع السجل"
            pg.finished && !stopRequested -> "🏁 اكتمل — نُسخ ${pg.copied}"
            else -> "⏸ متوقف عند ${pg.nextId}"
        })
        running = false
        poller?.interrupt()
        finishService()
    }

    private fun apply(pg: Progress, o: Out.Done, extraSkipped: Int = 0) = pg.copy(
        copied = pg.copied + o.copied,
        skipped = pg.skipped + o.missing + extraSkipped,
        filtered = pg.filtered + o.filtered,
        failed = pg.failed + o.failed,
        nextId = o.next,
        lastFoundId = if (o.lastFound >= 0) o.lastFound else pg.lastFoundId
    )

    private fun step(from: Long, count: Int): Out = try {
        if (cfg.needsInspect) processPost(from) else fastBatch(from, count)
    } catch (e: IOException) {
        Out.Net(e.message ?: "انقطاع")
    }

    // =====================================================================
    //                    فحص القناة: عدد المنشورات الحقيقية
    // =====================================================================

    /**
     * فحص سريع: أول منشور وآخر منشور مع تاريخ وأول سطر من كل منهما، وعدد تقريبي بينهما.
     * لإيجاد آخر منشور دون إغراق نستخدم setMessageReaction بعد معايرة (لا ترسل أي رسالة)،
     * وإن لم تنجح المعايرة نستخدم تحويل نوافذ صغيرة.
     */
    private fun runScan() {
        cfg = Prefs.loadConfig(this)
        api = TelegramApi(cfg.token)
        owner = if (cfg.ownerId != 0L) cfg.ownerId.toString() else ""
        scanning = true; scanDone = 0; scanTotal = 4; scanFound = 0
        var err = ""
        try {
            if (owner.isEmpty()) throw IllegalStateException("الفحص يحتاج معرّفك، اضغط «اكتشاف»")
            val pg = Prefs.loadProgress(this)
            val same = pg != null && pg.source == cfg.source && pg.target == cfg.target && !pg.finished
            val from = if (same) pg!!.nextId else cfg.startId
            val baseDone = if (same) pg!!.copied + pg.filtered + pg.failed else 0L

            // 1) أول منشور
            setStatus("فحص (1/4): البحث عن أول منشور…")
            var first = -1L
            var a = from
            for (i in 0 until 1000) {
                if (stopRequested) throw InterruptedException()
                val f = firstExisting(a, 10)
                if (f >= 0) { first = f; break }
                if (f == -2L) throw IllegalStateException("تعذّر الوصول للقناة الأصلية")
                a += 10
                sleepSec(0.3)
            }
            if (first < 0) {
                Prefs.setScan(this, cfg.source, 0, true, baseDone, from, from)
                Prefs.setScanInfo(this, cfg.source, "", "")
                log("نتيجة الفحص: لا توجد منشورات للنسخ")
                return
            }
            scanDone = 1

            // 2) آخر منشور
            setStatus("فحص (2/4): البحث عن آخر منشور…")
            val sigE = sig(api.setReaction(cfg.source, first))
            val sigM = sig(api.setReaction(cfg.source, first + 50_000_000))
            val fast = sigE != sigM
            fun isPost(id: Long): Boolean? {
                if (!fast) return when (check(id, 1)) { 1 -> true; 0, 2 -> false; else -> null }
                repeat(5) {
                    val r = try { api.setReaction(cfg.source, id) } catch (e: IOException) { sleepSec(3.0); return@repeat }
                    if (r.code == 429) { sleepSec(r.retryAfter + 1.0); return@repeat }
                    sleepSec(0.07)
                    return sig(r) == sigE
                }
                return null
            }
            fun hasNear(x: Long): Boolean {
                if (!fast) { val c = check(x, 20); sleepSec(0.6); return c == 1 || c == 2 }
                for (j in 0 until 20) { if (stopRequested) return false; if (isPost(x + j) == true) return true }
                return false
            }
            var lo = first
            var stepLen = 200L
            var hi = -1L
            for (i in 0 until 25) {
                if (stopRequested) throw InterruptedException()
                if (hasNear(lo + stepLen)) { lo += stepLen; stepLen *= 2 } else { hi = lo + stepLen; break }
            }
            if (hi < 0) hi = lo + stepLen
            while (hi - lo > 20 && !stopRequested) {
                val mid = (lo + hi) / 2
                if (hasNear(mid)) lo = mid else hi = mid
            }
            var last = lo
            for (id in (hi + 20) downTo lo) {
                if (stopRequested) throw InterruptedException()
                if (isPost(id) == true) { last = id; break }
            }
            if (cfg.endId > 0 && last > cfg.endId) last = cfg.endId
            scanDone = 2

            // 3) جلب المنشورين
            setStatus("فحص (3/4): جلب أول وآخر منشور…")
            val fInfo = describe(first)
            val lInfo = if (last == first) fInfo else describe(last)
            scanDone = 3

            // 4) عدد تقريبي (عيّنات بلا إرسال عند توفر الطريقة السريعة)
            setStatus("فحص (4/4): تقدير العدد…")
            val span = last - first + 1
            var total = span
            var exact = false
            if (fast) {
                val k = minOf(span, 150L).toInt()
                var hits = 0
                for (i in 0 until k) {
                    if (stopRequested) throw InterruptedException()
                    val id = if (k <= 1) first else first + (span - 1) * i / (k - 1)
                    if (isPost(id) == true) hits++
                }
                exact = span <= 150
                total = if (exact) hits.toLong() else (span.toDouble() * hits / k).toLong()
            }
            scanFound = total
            scanDone = 4
            Prefs.setScan(this, cfg.source, total, exact, baseDone, first, last)
            Prefs.setScanInfo(this, cfg.source, fInfo, lInfo)
            Prefs.setSrcLast(this, cfg.source, last, stamp = true)
            val msg = "نتيجة الفحص: ${if (exact) "" else "نحو "}$total منشور، من #$first إلى #$last"
            log(msg); report(msg)
        } catch (e: InterruptedException) {
            log("⏸ أوقفت الفحص")
        } catch (e: IllegalStateException) {
            err = e.message ?: "خطأ"
        } catch (e: Exception) {
            err = e.message ?: "خطأ"
        } finally {
            if (err.isNotEmpty()) { log("❌ تعذّر الفحص: $err"); setStatus("❌ تعذّر الفحص — راجع السجل") }
            else if (!stopRequested) setStatus("🏁 انتهى الفحص")
            scanning = false
            running = false
            finishService()
        }
    }

    // =====================================================================
    //              التصدير: حفظ محتوى القناة في مجلد على الهاتف
    // =====================================================================

    private val maxDownload = 20L * 1024 * 1024        // حد Bot API للتنزيل

    private fun postLink(id: Long): String? = when {
        cfg.source.startsWith("@") -> "https://t.me/${cfg.source.removePrefix("@")}/$id"
        cfg.source.startsWith("-100") -> "https://t.me/c/${cfg.source.removePrefix("-100")}/$id"
        else -> null
    }

    private fun runExport(withMedia: Boolean) {
        cfg = Prefs.loadConfig(this)
        api = TelegramApi(cfg.token)
        owner = if (cfg.ownerId != 0L) cfg.ownerId.toString() else ""
        peeked.clear()
        exporting = true; expPosts = 0; expFiles = 0
        var err = ""
        val posts = ArrayList<ExportPost>()
        val title = try {
            (api.getChat(cfg.source).result as? JSONObject)?.optString("title") ?: cfg.source
        } catch (e: Exception) { cfg.source }
        val folder = ExportWriter.safeName(cfg.source.removePrefix("@") + "_" +
                SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date()))
        val w = ExportWriter(this, folder)
        Prefs.setExportFolder(this, folder)

        fun flush() {
            val html = ExportPage.build(title, cfg.source, posts) { postLink(it) }
            w.write("index.html", "text/html") { it.write(html.toByteArray(Charsets.UTF_8)) }
        }

        try {
            if (owner.isEmpty()) throw IllegalStateException("التصدير يحتاج معرّفك، اضغط «اكتشاف»")
            var id = maxOf(cfg.startId, Prefs.scanFirst(this, cfg.source))
            val end = cfg.endId
            var streak = 0
            log("بدء التصدير إلى: Download/TgCopier/$folder")
            while (!stopRequested) {
                if (end > 0 && id > end) break
                // تجاوز الفراغات بسرعة
                if (streak >= 1) {
                    setStatus("تصدير: البحث عن المنشور التالي…")
                    val f = firstExisting(id, 100)
                    if (f == -1L) {
                        id += 100; streak += 100
                        if (end == 0L && streak >= 300) { if (aheadHasAnything(id)) streak = 0 else break }
                        continue
                    }
                    if (f > id) id = f
                }
                lastWasService = false
                val (e, m) = inspect(id)
                when (e) {
                    is Out.Rate -> { sleepSec(e.sec + 1.0); continue }
                    is Out.Fatal -> throw IllegalStateException(e.msg)
                    is Out.Net -> { sleepSec(5.0); continue }
                    is Out.Done -> { id++; continue }
                    null -> {}
                }
                if (m == null) {
                    streak = if (lastWasService) 0 else streak + 1
                    if (end == 0L && streak >= 300) { if (aheadHasAnything(id + 1)) streak = 0 else break }
                    id++
                    continue
                }
                streak = 0

                // نص المنشور، ودمج عناصر الألبوم في منشور واحد
                val group = m.optString("media_group_id", "")
                val txtHtml = Content.toHtml(Content.text(m), Content.entities(m))
                val prev = posts.lastOrNull()
                val post = if (group.isNotEmpty() && prev != null && prev.group == group) prev
                           else ExportPost(id, Content.originDate(m), "", group).also { posts.add(it) }
                if (txtHtml.isNotBlank()) post.html = if (post.html.isBlank()) txtHtml else post.html + "\n" + txtHtml

                if (withMedia) saveMedia(m, id, w, post)
                expPosts = posts.size.toLong()
                setStatus("تصدير: ${posts.size} منشور، ${expFiles} ملف")
                if (posts.size % 10 == 0) flush()
                id++
                sleepSec(1.2)                           // لتجنب حد السرعة في محادثتك مع البوت
            }
        } catch (e: IllegalStateException) {
            err = e.message ?: "خطأ"
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            err = e.message ?: "خطأ"
        }
        flush()
        when {
            err.isNotEmpty() -> { log("❌ توقف التصدير: $err"); setStatus("❌ توقف التصدير — راجع السجل") }
            stopRequested -> { log("⏸ أوقفت التصدير بعد ${posts.size} منشور (المحفوظ صالح للفتح)"); setStatus("⏸ توقف التصدير") }
            else -> {
                log("✅ اكتمل التصدير: ${posts.size} منشور و$expFiles ملف في Download/TgCopier/$folder")
                setStatus("🏁 اكتمل التصدير")
            }
        }
        report("📦 التصدير: ${posts.size} منشور و$expFiles ملف\nالمجلد: Download/TgCopier/$folder")
        exporting = false
        running = false
        finishService()
    }

    /** تنزيل ملفات منشور (الأصغر من 20MB) إلى مجلد التصدير */
    private fun saveMedia(m: JSONObject, id: Long, w: ExportWriter, post: ExportPost) {
        data class F(val fid: String, val size: Long, val name: String, val kind: String, val mime: String)
        val f: F? = when {
            m.has("photo") -> m.optJSONArray("photo")?.let { arr ->
                if (arr.length() == 0) null else arr.getJSONObject(arr.length() - 1).let {
                    F(it.optString("file_id"), it.optLong("file_size"), "$id.jpg", "photo", "image/jpeg")
                }
            }
            m.has("video") -> m.getJSONObject("video").let {
                F(it.optString("file_id"), it.optLong("file_size"), "${id}_" + it.optString("file_name", "video.mp4").ifEmpty { "video.mp4" }, "video", "video/mp4")
            }
            m.has("animation") -> m.getJSONObject("animation").let {
                F(it.optString("file_id"), it.optLong("file_size"), "${id}_anim.mp4", "video", "video/mp4")
            }
            m.has("video_note") -> m.getJSONObject("video_note").let {
                F(it.optString("file_id"), it.optLong("file_size"), "${id}_round.mp4", "video", "video/mp4")
            }
            m.has("audio") -> m.getJSONObject("audio").let {
                F(it.optString("file_id"), it.optLong("file_size"), "${id}_" + it.optString("file_name", "audio.mp3").ifEmpty { "audio.mp3" }, "audio",
                    it.optString("mime_type", "audio/mpeg"))
            }
            m.has("voice") -> m.getJSONObject("voice").let {
                F(it.optString("file_id"), it.optLong("file_size"), "${id}_voice.ogg", "audio", "audio/ogg")
            }
            m.has("document") -> m.getJSONObject("document").let {
                F(it.optString("file_id"), it.optLong("file_size"), "${id}_" + it.optString("file_name", "file").ifEmpty { "file" }, "file",
                    it.optString("mime_type", "application/octet-stream"))
            }
            else -> null
        }
        if (f == null || f.fid.isEmpty()) return
        val name = ExportWriter.safeName(f.name)
        val mb = String.format(Locale.US, "%.1f", f.size / 1048576.0)
        if (f.size > maxDownload) {
            post.skipped.add("ملف أكبر من 20MB ($mb MB) لم يُنزّل: $name. افتحه من رابط تلجرام")
            return
        }
        try {
            val r = api.getFile(f.fid)
            val path = (r.result as? JSONObject)?.optString("file_path") ?: ""
            if (!r.ok || path.isEmpty()) { post.skipped.add("تعذّر تنزيل $name: ${r.description}"); return }
            setStatus("تصدير: تنزيل $name ($mb MB)…")
            var ioErr: Exception? = null
            val ok = w.write(name, f.mime) { out ->
                try { api.download(path, out) } catch (e: Exception) { ioErr = e }
            }
            if (ok && ioErr == null) { post.files.add(name to f.kind); expFiles++ }
            else post.skipped.add("تعذّر تنزيل $name")
        } catch (e: Exception) {
            post.skipped.add("تعذّر تنزيل $name")
        }
    }

    /** "التاريخ|أول سطر" لمنشور، بقراءته عبر محادثة المالك ثم الحذف */
    private fun describe(id: Long): String {
        val r = api.forwardOne(owner, cfg.source, id)
        if (!r.ok) return "|"
        val m = r.result as JSONObject
        try { api.deleteMessage(owner, m.getLong("message_id")) } catch (_: Exception) {}
        val d = Content.originDate(m)
        val date = if (d > 0) SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(d * 1000)) else ""
        val line = Content.text(m).lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(90)
        val kind = Content.categoryName(Content.category(m))
        val title = when {
            line != null && Content.category(m) == "text" -> line
            line != null -> "[$kind] $line"
            else -> m.optJSONObject("document")?.optString("file_name")?.takeIf { it.isNotEmpty() }?.let { "[$kind] $it" } ?: "[$kind]"
        }
        return "$date|$title"
    }

    /** هل توجد أي رسالة (منشور أو رسالة نظام) في 2000 رقم قادمة؟ */
    private fun aheadHasAnything(from: Long): Boolean {
        setStatus("التحقق من وجود منشورات لاحقة…")
        for (k in 0 until 40) {
            if (stopRequested) return true
            when (check(from + k * 50, 50)) {
                0 -> sleepSec(0.4)
                else -> return true          // منشور، أو رسالة نظام، أو غير معروف: لا ننهي
            }
        }
        return false
    }

    private fun sig(r: ApiResult): String =
        if (r.ok) "ok" else "${r.code}:" + r.description.lowercase().replace(Regex("[0-9]+"), "#")

    // =====================================================================
    //                               الحذف
    // =====================================================================

    private fun runDelete(chat: String, spec: String, all: Boolean, resetProgress: Boolean) {
        cfg = Prefs.loadConfig(this)
        api = TelegramApi(cfg.token)
        owner = if (cfg.ownerId != 0L) cfg.ownerId.toString() else ""
        deleting = true; delDone = 0; delTotal = 0
        @Suppress("UNUSED_VARIABLE") var deleted = 0L
        var failed = 0L
        var errorMsg = ""
        try {
            val ids: List<Long> = if (all) {
                // آخر رقم في القناة = رقم رسالة مؤقتة نرسلها الآن ثم نحذفها
                setStatus("حذف: تحديد حجم القناة…")
                val t = api.sendMessage(chat, "…", true, parseHtml = false)
                if (!t.ok) throw IllegalStateException(translate(t.description, "target"))
                val lastId = (t.result as JSONObject).optLong("message_id")
                (1..lastId).toList()
            } else {
                parseSpec(spec) ?: throw IllegalStateException("صيغة الأرقام غير صحيحة")
            }
            // التحقق من صلاحية الحذف قبل البدء
            val me = api.getMe()
            val botId = (me.result as? JSONObject)?.optLong("id") ?: 0L
            val mem = api.getChatMember(chat, botId)
            val m = mem.result as? JSONObject
            if (!mem.ok || m == null) throw IllegalStateException(translate(mem.description, "target"))
            if (m.optString("status") == "administrator" && !m.optBoolean("can_delete_messages", false))
                throw IllegalStateException("البوت لا يملك صلاحية «حذف الرسائل» في $chat — فعّلها من إعدادات المشرفين")

            delTotal = ids.size.toLong()
            log("بدء الحذف في $chat")

            var i = 0
            var zeroBatches = 0
            while (i < ids.size && !stopRequested) {
                val batch = ids.subList(i, minOf(i + 100, ids.size))
                val res = deleteSome(chat, batch)
                if (res < 0) { errorMsg = lastDeleteError; break }
                deleted += res
                failed += batch.size - res
                zeroBatches = if (res == 0) zeroBatches + 1 else 0
                if (zeroBatches >= 5) {
                    errorMsg = "تلجرام يرفض حذف هذه المنشورات. غالباً هي أقدم من 48 ساعة ولا يسمح للبوت بحذفها، احذفها يدوياً من التطبيق"
                    break
                }
                i += batch.size
                delDone = i.toLong()
                setStatus("حذف: ${delDone} من ${delTotal}")
                sleepSec(0.8)
            }
        } catch (e: IllegalStateException) {
            errorMsg = e.message ?: "خطأ"
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            errorMsg = e.message ?: "خطأ"
        }

        when {
            errorMsg.isNotEmpty() -> { log("❌ توقف الحذف: $errorMsg"); setStatus("❌ توقف الحذف — راجع السجل") }
            stopRequested -> { log("⏸ أوقفت الحذف بعد $delDone من $delTotal"); setStatus("⏸ توقف الحذف") }
            else -> {
                log("✅ انتهى الحذف")
                if (failed > 0) log("ℹ بعض الأرقام كانت فارغة أو لا يمكن حذفها (رسالة إنشاء القناة، أو منشور أقدم من 48 ساعة لا يسمح تلجرام للبوت بحذفه)")
                setStatus("🏁 انتهى الحذف")
                if (resetProgress) { Prefs.clearProgress(this); log("تم تصفير تقدم النسخ") }
            }
        }
        report(if (errorMsg.isNotEmpty()) "❌ توقف الحذف:\n$errorMsg" else "🗑 انتهى الحذف في $chat")
        deleting = false
        running = false
        finishService()
    }

    private var lastDeleteError = ""

    /**
     * يحذف دفعة. إذا رفض تلجرام الدفعة كاملة (بسبب رسالة لا تُحذف داخلها) نقسمها نصفين.
     * يعيد عدد الأرقام التي قُبل حذفها، أو -1 عند خطأ يمنع المتابعة.
     */
    private fun deleteSome(chat: String, ids: List<Long>): Int {
        if (stopRequested || ids.isEmpty()) return 0
        repeat(3) {
            val r = try { api.deleteMessages(chat, JSONArray(ids)) } catch (e: IOException) {
                sleepSec(5.0); return@repeat
            }
            when {
                r.ok -> return ids.size
                r.code == 429 -> sleepSec(r.retryAfter + 1.0)
                isFatal(r) -> { lastDeleteError = translate(r.description, "target"); return -1 }
                else -> {
                    if (ids.size == 1) return 0              // رقم لا يمكن حذفه
                    val half = ids.size / 2
                    val a = deleteSome(chat, ids.subList(0, half))
                    if (a < 0) return -1
                    val b = deleteSome(chat, ids.subList(half, ids.size))
                    if (b < 0) return -1
                    return a + b
                }
            }
        }
        return 0
    }

    // =====================================================================
    //                         الطريقة السريعة (دفعات)
    // =====================================================================

    private fun fastBatch(from: Long, count: Int): Out {
        val ids = (0 until count).map { from + it }
        val r = api.copyBatch(cfg.target, cfg.source, ids, cfg.forward, cfg.silent, cfg.removeCaption)
        classify(r)?.let { return it }
        val next = from + count
        return when {
            r.ok -> {
                val n = (r.result as? JSONArray)?.length() ?: 0
                if (n > 0) log("✅ نُشر المنشور ${postNo(n.toLong())}")
                val lastFound = when {
                    n == 0 -> -1L
                    n >= count -> next - 1
                    else -> from + n - 1          // تقدير: الناقص غالباً في آخر الدفعة
                }
                Out.Done(copied = n, missing = count - n, next = next, lastFound = lastFound, sent = n > 0)
            }
            isMissing(r) -> Out.Done(missing = count, next = next,
                lastFound = if (r.description.contains("can't be", true)) next - 1 else -1)
            else -> {
                log("⚠ تعذّر نشر منشور: ${r.description}")
                Out.Done(failed = count, next = next)
            }
        }
    }

    // =====================================================================
    //                    الطريقة الذكية (فلترة وتعديل)
    // =====================================================================

    /** يقرأ محتوى رسالة: يعيد (خطأ، الرسالة). الرسالة null = غير موجودة */
    private fun inspect(id: Long): Pair<Out?, JSONObject?> {
        if (peeked.containsKey(id)) return null to peeked.remove(id)
        val r = api.forwardOne(owner, cfg.source, id)
        classify(r, "source")?.let { return it to null }
        if (r.ok) {
            val m = r.result as JSONObject
            try { api.deleteMessage(owner, m.getLong("message_id")) } catch (_: Exception) {}
            return null to m
        }
        if (isMissing(r)) {
            lastWasService = r.description.contains("can't be", true)
            if (lastWasService) skipSys++
            return null to null
        }
        log("⚠ تعذّر قراءة منشور: ${r.description}")
        return Out.Done(failed = 1, next = id + 1, lastFound = id) to null
    }

    /** آخر رقم قُرئ كان رسالة نظام (انضمام/مغادرة/تثبيت…) */
    private var lastWasService = false

    private fun processPost(id: Long): Out {
        lastWasService = false
        val (err, first) = inspect(id)
        if (err != null) return err
        // رسالة النظام لا تُنسخ، لكنها دليل أن القناة مستمرة
        if (first == null) return Out.Done(missing = 1, next = id + 1, lastFound = if (lastWasService) id else -1)

        // ----- تجميع الألبوم -----
        val post = mutableListOf(first)
        val ids = mutableListOf(id)
        if (Content.albumType(first) != null) {
            val gid = first.optString("media_group_id", "")
            val date = Content.originDate(first)
            var k = id + 1
            while (post.size < 10 && !stopRequested) {
                val (e2, m2) = inspect(k)
                if (e2 != null) break
                if (m2 == null) { peeked[k] = null; break }
                val same = if (gid.isNotEmpty()) m2.optString("media_group_id", "") == gid
                else Content.albumType(m2) != null && date > 0 && Content.originDate(m2) == date &&
                        !(Content.hasText(m2) && post.any { Content.hasText(it) })
                if (!same) { peeked[k] = m2; break }
                post.add(m2); ids.add(k); k++
            }
        }
        val next = ids.last() + 1
        val album = if (ids.size > 1) " (ألبوم ${ids.size})" else ""

        // ----- الفلترة -----
        Content.filterReason(post, cfg)?.let { reason ->
            log("⏭ استُبعد منشور$album: $reason")
            return Out.Done(filtered = ids.size, next = next, lastFound = ids.last())
        }

        // ----- الإرسال -----
        val r: ApiResult = when {
            cfg.forward -> api.copyBatch(cfg.target, cfg.source, ids, true, cfg.silent, false)
            post.size > 1 -> sendAlbum(post, ids)
            else -> sendSingle(post[0], id) ?: run {
                log("⏭ استُبعد منشور: أصبح فارغاً بعد التعديل")
                return Out.Done(filtered = 1, next = next, lastFound = id)
            }
        }
        classify(r)?.let { return it }
        return if (r.ok) {
            log("✅ نُشر المنشور ${postNo(ids.size.toLong())}$album")
            Out.Done(copied = ids.size, next = next, lastFound = ids.last(), sent = true)
        } else {
            log("⚠ تعذّر نشر منشور$album: ${r.description}")
            Out.Done(failed = ids.size, next = next, lastFound = ids.last())
        }
    }

    /**
     * يفحص نطاقاً بتحويله دفعة واحدة لمحادثة المالك ثم حذف ما وصل.
     * 0 = فارغ تماماً، 1 = فيه منشورات، 2 = فيه رسالة نظام (قد يكون فيه منشورات)، -1 = غير معروف
     */
    private fun check(from: Long, span: Int): Int {
        repeat(3) {
            val r = try {
                api.copyBatch(owner, cfg.source, (0 until span).map { from + it }, true, true, false)
            } catch (e: IOException) { return -1 }
            when {
                r.ok -> {
                    val arr = r.result as? JSONArray
                    val n = arr?.length() ?: 0
                    if (n == 0) return 0
                    val del = JSONArray()
                    for (i in 0 until n) del.put(arr!!.getJSONObject(i).optLong("message_id"))
                    try { api.deleteMessages(owner, del) } catch (_: Exception) {}
                    return 1
                }
                r.code == 429 -> sleepSec(r.retryAfter + 1.0)
                isEmptyRange(r) -> return 0
                r.description.contains("can't be", true) -> return 2
                else -> return -1
            }
        }
        return -1
    }

    /**
     * أول رقم فيه منشور حقيقي داخل [from, from+span) بالتنصيف المتكرر.
     * يعيد الرقم، أو -1 إن كان النطاق كله فارغاً، أو -2 إن تعذّر التحديد.
     */
    private fun firstExisting(from: Long, span: Int): Long {
        if (stopRequested) return -2
        val c = check(from, span)
        return when (c) {
            0 -> -1
            -1 -> -2
            else -> {
                if (span == 1) {
                    // رقم واحد: 1 = منشور حقيقي، 2 = رسالة نظام لا تُنسخ
                    if (c == 1) from else { skipSys++; -1 }
                } else {
                    val half = span / 2
                    val left = firstExisting(from, half)
                    if (left != -1L) left else firstExisting(from + half, span - half)
                }
            }
        }
    }

    /** رد يؤكد أن النطاق كله فارغ فعلاً (وليس رفضاً بسبب رسالة نظام) */
    private fun isEmptyRange(r: ApiResult): Boolean {
        val d = r.description.lowercase()
        return r.code == 400 && !d.contains("chat not found") &&
                (d.contains("no messages") || d.contains("messages to forward not found") ||
                 d.contains("message to forward not found"))
    }

    private fun hasTextEdits() = cfg.replacements.isNotBlank() || cfg.removeLinks ||
            cfg.removeMentions || cfg.signature.isNotBlank()

    /** إرسال رسالة واحدة بعد تعديلها. null = أصبحت فارغة */
    private fun sendSingle(m: JSONObject, id: Long): ApiResult? {
        val txt = Content.text(m)
        val ents = Content.entities(m)

        if (Content.category(m) == "text") {
            var html = Content.transform(txt, ents, cfg, true)
            if (html == null && !cfg.removeButtons)
                return api.copyOne(cfg.target, cfg.source, id, cfg.silent)
            if (html == null) html = Content.toHtml(txt, ents)
            if (html.isBlank()) return null
            if (Content.visibleLength(html) > 4096) {
                html = Content.transform(txt, ents, cfg, false) ?: Content.toHtml(txt, ents)
                if (Content.visibleLength(html) > 4096)
                    return api.copyOne(cfg.target, cfg.source, id, cfg.silent)
            }
            val markup = if (cfg.removeButtons) null else urlButtons(m)
            val r = api.sendMessage(cfg.target, html, cfg.silent, markup)
            // إن فشل التنسيق لأي سبب نرسل النص كما هو
            if (!r.ok && r.code == 400 && r.description.contains("parse", true))
                return api.copyOne(cfg.target, cfg.source, id, cfg.silent, removeButtons = cfg.removeButtons)
            return r
        }

        // وسائط
        val captionable = Content.albumType(m) != null || m.has("animation") || m.has("voice")
        if (!captionable || cfg.removeCaption)
            return api.copyOne(cfg.target, cfg.source, id, cfg.silent,
                removeCaption = cfg.removeCaption && captionable, removeButtons = cfg.removeButtons)
        var cap = Content.transform(txt, ents, cfg, true)
        if (cap != null && Content.visibleLength(cap) > 1024) {
            cap = Content.transform(txt, ents, cfg, false)
            if (cap != null && Content.visibleLength(cap) > 1024) cap = null
        }
        if (cap != null && cap.isBlank())
            return api.copyOne(cfg.target, cfg.source, id, cfg.silent, removeCaption = true,
                removeButtons = cfg.removeButtons)
        val r = api.copyOne(cfg.target, cfg.source, id, cfg.silent, captionHtml = cap,
            removeButtons = cfg.removeButtons)
        if (!r.ok && r.code == 400 && r.description.contains("parse", true))
            return api.copyOne(cfg.target, cfg.source, id, cfg.silent, removeButtons = cfg.removeButtons)
        return r
    }

    private fun sendAlbum(post: List<JSONObject>, ids: List<Long>): ApiResult {
        val plainCopy = { api.copyBatch(cfg.target, cfg.source, ids, false, cfg.silent, cfg.removeCaption) }
        if (!hasTextEdits()) return plainCopy()

        val media = JSONArray()
        val capIdx = post.indexOfFirst { Content.hasText(it) }.let { if (it < 0) 0 else it }
        for ((i, m) in post.withIndex()) {
            val t = Content.albumType(m) ?: return plainCopy()
            val fid = Content.fileId(m, t) ?: return plainCopy()
            val o = JSONObject().put("type", t).put("media", fid)
            if (m.optBoolean("has_media_spoiler", false)) o.put("has_spoiler", true)
            if (!cfg.removeCaption) {
                val txt = Content.text(m); val ents = Content.entities(m)
                val withSig = i == capIdx
                var html: String? = if (Content.hasText(m) || withSig) Content.transform(txt, ents, cfg, withSig) else null
                if (html == null && Content.hasText(m)) html = Content.toHtml(txt, ents)
                if (html != null && Content.visibleLength(html) > 1024)
                    html = Content.transform(txt, ents, cfg, false) ?: Content.toHtml(txt, ents)
                if (!html.isNullOrBlank()) o.put("caption", html).put("parse_mode", "HTML")
            }
            media.put(o)
        }
        val r = api.sendMediaGroup(cfg.target, media, cfg.silent)
        if (!r.ok && r.code == 400) return plainCopy()     // ألبوم مختلط أو تنسيق غير مقبول
        return r
    }

    /** نحتفظ فقط بأزرار الروابط (أزرار البوتات الأخرى لن تعمل) */
    private fun urlButtons(m: JSONObject): JSONObject? {
        val kb = m.optJSONObject("reply_markup")?.optJSONArray("inline_keyboard") ?: return null
        val rows = JSONArray()
        for (i in 0 until kb.length()) {
            val row = kb.optJSONArray(i) ?: continue
            val nr = JSONArray()
            for (j in 0 until row.length()) {
                val b = row.optJSONObject(j) ?: continue
                if (b.has("url")) nr.put(JSONObject().put("text", b.optString("text")).put("url", b.optString("url")))
            }
            if (nr.length() > 0) rows.put(nr)
        }
        return if (rows.length() > 0) JSONObject().put("inline_keyboard", rows) else null
    }

    // =====================================================================
    //                       الجدولة والتوقيت
    // =====================================================================

    private fun inHours(h: Int): Boolean = when {
        cfg.hourFrom < cfg.hourTo -> h >= cfg.hourFrom && h < cfg.hourTo
        cfg.hourFrom > cfg.hourTo -> h >= cfg.hourFrom || h < cfg.hourTo   // مثل 22 ← 6
        else -> true
    }

    /** ينتظر ساعات العمل والحد اليومي. يعيد false إذا طُلب الإيقاف */
    private fun waitSchedule(): Boolean {
        var lastNote = ""
        while (!stopRequested) {
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val note = when {
                cfg.hoursOn && !inHours(h) -> "🌙 خارج ساعات العمل — يستأنف الساعة ${cfg.hourFrom}:00"
                cfg.dailyLimit > 0 && Prefs.todayCount(this) >= cfg.dailyLimit ->
                    "📅 وصل الحد اليومي (${cfg.dailyLimit}) — يستأنف غداً"
                else -> ""
            }
            if (note.isEmpty()) return true
            if (note != lastNote) {
                log(note); setStatus(note)
                if (lastNote.isEmpty()) report(note + "\n" + (current?.let { summary(it) } ?: ""))
                lastNote = note
            }
            sleepSec(30.0)
        }
        return false
    }

    /** بعد كل منشور: يحدد موعد المنشور التالي ويحفظه (يبقى محفوظاً حتى بعد الإيقاف) */
    private fun setGap() {
        val ms = (nextDelay() * 1000).toLong()
        Prefs.setNextAt(this, System.currentTimeMillis() + ms)
        if (ms >= 1000) log("⏳ المنشور التالي بعد ${fmtLeft(ms)}")
    }

    /** ينتظر حتى يحين موعد المنشور التالي مع عدّ تنازلي. يعيد false عند الإيقاف */
    private fun waitGap(): Boolean {
        while (!stopRequested) {
            val left = Prefs.nextAt(this) - System.currentTimeMillis()
            if (left <= 0) return true
            setStatus("⏳ المنشور التالي بعد ${fmtLeft(left)}")
            sleepSec(minOf(1.0, left / 1000.0))
        }
        return false
    }

    private fun fmtLeft(ms: Long): String {
        val t = (ms + 999) / 1000
        val h = t / 3600; val m = (t % 3600) / 60; val sec = t % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
               else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    private fun nextDelay(): Double =
        if (cfg.randomDelay) cfg.delaySec * (0.5 + Random.nextDouble())   // بين نصف المدة ومرة ونصف
        else cfg.delaySec

    private fun sleepSec(sec: Double) {
        var left = (sec * 1000).toLong()
        while (left > 0 && !stopRequested) {
            val s = minOf(left, 250L)
            Thread.sleep(s)
            left -= s
        }
    }

    // =====================================================================
    //                  التقارير وأوامر التحكم من تلجرام
    // =====================================================================

    private fun summary(pg: Progress): String {
        val sc = Prefs.scan(this, cfg.source)
        val total = if (sc != null) " من ${if (sc.exact) "" else "~"}${sc.baseDone + sc.total}" else ""
        return "✅ نُسخ: ${pg.copied}$total\n" +
               (if (pg.filtered > 0) "⏭ مستبعد بالفلاتر: ${pg.filtered}\n" else "") +
               (if (pg.failed > 0) "❌ فشل: ${pg.failed}\n" else "") +
               "📅 اليوم: ${Prefs.todayCount(this)}" +
               (if (cfg.dailyLimit > 0) " / ${cfg.dailyLimit}" else "") +
               "\n🔁 ${cfg.source} ← ${cfg.target}"
    }

    private fun report(text: String) {
        if (!cfg.reportOn || owner.isEmpty()) return
        try { api.sendMessage(owner, "ناسخ القنوات\n\n$text", parseHtml = false) } catch (_: Exception) {}
    }

    private fun startPoller() {
        poller = Thread({ try { pollLoop() } catch (_: Exception) {} }, "cmd-poller").apply { isDaemon = true; start() }
    }

    private fun pollLoop() {
        var offset = 0L
        try {   // تجاهل الأوامر القديمة
            val r = api.getUpdates(-1, 0)
            val arr = r.result as? JSONArray
            if (arr != null && arr.length() > 0)
                offset = arr.getJSONObject(arr.length() - 1).optLong("update_id") + 1
        } catch (_: Exception) {}

        while (running && !stopRequested) {
            val r = try { api.getUpdates(offset, 20) } catch (e: IOException) {
                try { Thread.sleep(5000) } catch (_: InterruptedException) { return }
                continue
            }
            if (r.code == 409) { log("⚠ أوامر تلجرام معطّلة: البوت مرتبط بـ webhook أو برنامج آخر"); return }
            val arr = r.result as? JSONArray ?: continue
            for (i in 0 until arr.length()) {
                val u = arr.optJSONObject(i) ?: continue
                offset = u.optLong("update_id") + 1
                val msg = u.optJSONObject("message") ?: continue
                val chatId = msg.optJSONObject("chat")?.optLong("id") ?: continue
                if (chatId != cfg.ownerId) continue
                val cmd = msg.optString("text").trim().substringBefore(' ').substringBefore('@').lowercase()
                val reply = when (cmd) {
                    "/status" -> "📊 الحالة: $status\n\n" + (current?.let { summary(it) } ?: "")
                    "/stop" -> { stopRequested = true; log("⏸ إيقاف بأمر من تلجرام"); "⏸ جارِ الإيقاف… سيُحفظ الموضع" }
                    "/start", "/help" -> "الأوامر المتاحة أثناء النسخ:\n/status — حالة النسخ\n/stop — إيقاف وحفظ الموضع"
                    else -> null
                }
                if (reply != null) try { api.sendMessage(owner, reply, parseHtml = false) } catch (_: Exception) {}
            }
        }
    }

    // =====================================================================
    //                            تصنيف الأخطاء
    // =====================================================================

    /** where: "source" قراءة من الأصلية، "target" إرسال للهدف، "copy" نسخ بينهما (غير محدد) */
    private fun classify(r: ApiResult, where: String = "copy"): Out? = when {
        r.ok -> null
        r.code == 429 -> Out.Rate(r.retryAfter)
        isFatal(r) -> Out.Fatal(translate(r.description, where))
        else -> null
    }

    private fun isMissing(r: ApiResult): Boolean {
        val d = r.description.lowercase()
        if (d.contains("chat not found")) return false
        return r.code == 400 && (d.contains("not found") || d.contains("can't be copied") ||
                d.contains("can't be forwarded") || d.contains("message_id_invalid") ||
                d.contains("messages_empty") || d.contains("message ids") ||
                d.contains("no messages"))
    }

    private fun isFatal(r: ApiResult): Boolean {
        val d = r.description.lowercase()
        return r.code == 401 || r.code == 403 || r.code == 404 ||
                d.contains("chat not found") || d.contains("not enough rights") ||
                d.contains("have no rights") || d.contains("bot was kicked") ||
                d.contains("not a member") || d.contains("chat_admin_required") ||
                d.contains("protected")
    }

    private fun translate(d: String, where: String): String {
        val l = d.lowercase()
        val chatName = when (where) {
            "source" -> "القناة الأصلية"
            "target" -> "القناة الهدف"
            else -> "القناة الأصلية أو الهدف"
        }
        val ar = when {
            l.contains("unauthorized") -> "التوكن غير صحيح"
            l.contains("blocked") -> "أنت حظرت البوت — افتحه واضغط Start"
            l.contains("chat not found") -> "لم يتم العثور على $chatName — تأكد من المعرّف وأن البوت مشرف فيها"
            l.contains("not enough rights") || l.contains("have no rights") || l.contains("admin_required") ->
                "البوت لا يملك الصلاحية في $chatName — تأكد أنه مشرف فيها"
            l.contains("not a member") -> "البوت ليس عضواً في $chatName — أضفه مشرفاً"
            l.contains("kicked") -> "تم طرد البوت من $chatName"
            l.contains("protected") -> "القناة الأصلية تمنع النسخ (محتوى محمي) — أوقف الحماية من إعداداتها"
            else -> "خطأ من تلجرام"
        }
        return "$ar\n(رد تلجرام: $d)"
    }

    /** ترقيم المنشورات الحقيقية فقط: "12 من 125" */
    private fun postNo(extra: Long = 1): String {
        val p = current ?: return ""
        val n = p.copied + p.filtered + p.failed + extra
        val sc = Prefs.scan(this, cfg.source)
        return if (sc != null) "$n من ${if (sc.exact) "" else "~"}${maxOf(sc.baseDone + sc.total, n)}" else "$n"
    }

    private fun rangeText(from: Long, count: Int) =
        if (count == 1) "#$from" else "#$from–#${from + count - 1}"

    private fun setStatus(s: String) { status = s }

    // =====================================================================
    //                               الإشعار
    // =====================================================================

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "تقدّم النسخ", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopPi = PendingIntent.getService(this, 1,
            Intent(this, CopyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("ناسخ القنوات")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "إيقاف", stopPi).build())
            .build()
    }

    private fun startAsForeground(text: String) {
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }

    private fun updateNotification(pg: Progress) {
        val text = "نُسخ ${postNo(0)} منشور"
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun acquireWakeLock() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TgCopier::copy").apply {
                setReferenceCounted(false); acquire()
            }
    }

    private fun finishService() {
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopRequested = true
        poller?.interrupt()
        super.onDestroy()
    }
}
