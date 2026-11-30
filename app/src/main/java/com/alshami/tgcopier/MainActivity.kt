package com.alshami.tgcopier

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {

    private val et = HashMap<String, EditText>()
    private val cb = HashMap<String, CheckBox>()
    private lateinit var rbForward: RadioButton
    private lateinit var rbCopy: RadioButton
    private lateinit var rbUnits: List<RadioButton>
    private lateinit var rbFromFirst: RadioButton
    private lateinit var rbFromId: RadioButton
    private lateinit var tvStatus: TextView
    private lateinit var tvStats: TextView
    private lateinit var tvLog: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button

    private val ui = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        mapOf(
            "token" to R.id.etToken, "source" to R.id.etSource, "target" to R.id.etTarget,
            "owner" to R.id.etOwner, "start" to R.id.etStart, "end" to R.id.etEnd,
            "delay" to R.id.etDelay, "daily" to R.id.etDailyLimit, "hFrom" to R.id.etHourFrom,
            "hTo" to R.id.etHourTo, "replace" to R.id.etReplace, "sig" to R.id.etSignature,
            "exc" to R.id.etExclude
        ).forEach { (k, id) -> et[k] = findViewById(id) }
        mapOf(
            "random" to R.id.cbRandom, "hours" to R.id.cbHours, "watch" to R.id.cbWatch,
            "rmLinks" to R.id.cbRemoveLinks, "rmMent" to R.id.cbRemoveMentions, "rmBtn" to R.id.cbRemoveButtons,
            "tText" to R.id.cbTypeText, "tPhoto" to R.id.cbTypePhoto, "tVideo" to R.id.cbTypeVideo,
            "tFile" to R.id.cbTypeFile, "tAudio" to R.id.cbTypeAudio, "tOther" to R.id.cbTypeOther,
            "report" to R.id.cbReport
        ).forEach { (k, id) -> cb[k] = findViewById(id) }

        rbForward = findViewById(R.id.rbForward)
        rbCopy = findViewById(R.id.rbCopy)
        rbUnits = listOf(findViewById(R.id.rbSec), findViewById(R.id.rbMin), findViewById(R.id.rbHour))
        rbFromFirst = findViewById(R.id.rbFromFirst)
        rbFromId = findViewById(R.id.rbFromId)
        rbFromFirst.setOnCheckedChangeListener { _, _ -> updateStartField() }
        tvStatus = findViewById(R.id.tvStatus)
        tvStats = findViewById(R.id.tvStats)
        tvLog = findViewById(R.id.tvLog)
        progress = findViewById(R.id.progress)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)

        fillForm(Prefs.loadConfig(this))

        findViewById<CheckBox>(R.id.cbShowToken).setOnCheckedChangeListener { _, show ->
            val t = et["token"]!!
            t.inputType = InputType.TYPE_CLASS_TEXT or
                    if (show) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            t.setSelection(t.text.length)
        }

        val box = findViewById<LinearLayout>(R.id.advancedBox)
        val btnAdv = findViewById<TextView>(R.id.btnAdvanced)
        btnAdv.setOnClickListener {
            val show = box.visibility != View.VISIBLE
            box.visibility = if (show) View.VISIBLE else View.GONE
            btnAdv.text = if (show) "إعدادات متقدمة ▴" else "إعدادات متقدمة ▾"
        }

        btnStart.setOnClickListener { onStartClicked() }
        btnStop.setOnClickListener { CopyService.stop(this); toast("جارِ الإيقاف… سيُحفظ الموضع") }
        findViewById<Button>(R.id.btnTest).setOnClickListener { testConnection() }
        findViewById<Button>(R.id.btnReset).setOnClickListener { confirmReset() }
        findViewById<Button>(R.id.btnSetPos).setOnClickListener { editPosition() }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { askBatteryExemption() }
        findViewById<Button>(R.id.btnDetectOwner).setOnClickListener { detectOwner() }
        findViewById<TextView>(R.id.btnClearLog).setOnClickListener { CopyService.clearLog(); refresh() }
        findViewById<TextView>(R.id.btnDev).setOnClickListener { openUrl("https://wa.me/963968744241") }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() { super.onResume(); ui.post(ticker) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(ticker); if (!CopyService.running) saveForm() }

    // ---------------- النموذج ----------------

    private fun txt(k: String) = et[k]!!.text.toString()
    private fun num(k: String, def: Int) = txt(k).trim().toIntOrNull() ?: def
    private fun chk(k: String) = cb[k]!!.isChecked
    private fun set(k: String, v: String) = et[k]!!.setText(v)

    private fun fillForm(c: CopyConfig) {
        set("token", c.token); set("source", c.source); set("target", c.target)
        set("owner", if (c.ownerId != 0L) c.ownerId.toString() else "")
        set("start", if (c.startId > 1) c.startId.toString() else ""); set("end", c.endId.toString())
        rbFromFirst.isChecked = c.startId <= 1
        rbFromId.isChecked = c.startId > 1
        updateStartField()
        val unit = c.delayUnit.coerceIn(0, 2)
        set("delay", trimNum(c.delaySec / unitMult(unit))); set("daily", c.dailyLimit.toString())
        rbUnits[unit].isChecked = true
        set("hFrom", c.hourFrom.toString()); set("hTo", c.hourTo.toString())
        set("replace", c.replacements); set("sig", c.signature); set("exc", c.excludeWords)
        rbForward.isChecked = c.forward; rbCopy.isChecked = !c.forward
        cb["random"]!!.isChecked = c.randomDelay
        cb["hours"]!!.isChecked = c.hoursOn
        cb["watch"]!!.isChecked = c.watch
        cb["rmLinks"]!!.isChecked = c.removeLinks
        cb["rmMent"]!!.isChecked = c.removeMentions
        cb["rmBtn"]!!.isChecked = c.removeButtons
        cb["tText"]!!.isChecked = c.typeText
        cb["tPhoto"]!!.isChecked = c.typePhoto
        cb["tVideo"]!!.isChecked = c.typeVideo
        cb["tFile"]!!.isChecked = c.typeFile
        cb["tAudio"]!!.isChecked = c.typeAudio
        cb["tOther"]!!.isChecked = c.typeOther
        cb["report"]!!.isChecked = c.reportOn
    }

    private fun updateStartField() {
        val e = et["start"]!!
        e.isEnabled = rbFromId.isChecked
        e.alpha = if (rbFromId.isChecked) 1f else 0.4f
    }

    private fun unitMult(u: Int) = when (u) { 1 -> 60.0; 2 -> 3600.0; else -> 1.0 }
    private fun selectedUnit() = rbUnits.indexOfFirst { it.isChecked }.coerceAtLeast(0)
    private fun unitName(u: Int) = when (u) { 1 -> "دقيقة"; 2 -> "ساعة"; else -> "ثانية" }

    private fun readForm(): CopyConfig = CopyConfig(
        token = txt("token").trim(),
        source = Prefs.normalizeChat(txt("source")),
        target = Prefs.normalizeChat(txt("target")),
        ownerId = txt("owner").trim().toLongOrNull() ?: 0L,
        startId = if (rbFromFirst.isChecked) 1L else Prefs.parseMessageId(txt("start"), 1).coerceAtLeast(1),
        endId = Prefs.parseMessageId(txt("end"), 0).coerceAtLeast(0),
        delaySec = ((txt("delay").trim().replace(',', '.').toDoubleOrNull() ?: 3.0) * unitMult(selectedUnit()))
            .coerceIn(0.0, 7 * 86400.0),
        delayUnit = selectedUnit(),
        randomDelay = chk("random"),
        dailyLimit = num("daily", 0).coerceIn(0, 100000),
        hoursOn = chk("hours"),
        hourFrom = num("hFrom", 8).coerceIn(0, 23),
        hourTo = num("hTo", 23).coerceIn(0, 23),
        forward = rbForward.isChecked,
        watch = chk("watch"),
        replacements = txt("replace"),
        removeLinks = chk("rmLinks"),
        removeMentions = chk("rmMent"),
        removeButtons = chk("rmBtn"),
        signature = txt("sig"),
        typeText = chk("tText"), typePhoto = chk("tPhoto"), typeVideo = chk("tVideo"),
        typeFile = chk("tFile"), typeAudio = chk("tAudio"), typeOther = chk("tOther"),
        excludeWords = txt("exc"),
        reportOn = chk("report")
        // باقي الإعدادات بقيم ثابتة مناسبة: دفعة 1، صامت، نهاية القناة بعد 50 رقماً فارغاً
    )

    private fun saveForm(): CopyConfig = readForm().also { Prefs.saveConfig(this, it) }

    // ---------------- الأزرار ----------------

    private fun onStartClicked() {
        if (CopyService.running) { toast("النسخ يعمل بالفعل"); return }
        val c = readForm()
        val error = when {
            c.token.isEmpty() || !c.token.contains(":") -> "أدخل توكن البوت الصحيح"
            c.source.isEmpty() -> "أدخل القناة الأصلية"
            rbFromId.isChecked && Prefs.parseMessageId(txt("start"), -1) < 1 -> "أدخل رقم المنشور أو رابطه للبدء منه"
            c.target.isEmpty() -> "أدخل القناة الهدف"
            c.source == c.target -> "القناة الأصلية والهدف متطابقتان"
            c.endId in 1 until c.startId -> "رقم النهاية أصغر من رقم البداية"
            c.usesFilters && c.ownerId == 0L -> "الفلاتر وتعديل النص تحتاج معرّفك، اضغط «اكتشاف»"
            !(c.typeText || c.typePhoto || c.typeVideo || c.typeFile || c.typeAudio || c.typeOther) ->
                "اختر نوعاً واحداً على الأقل للنسخ"
            else -> null
        }
        if (error != null) { toast(error); return }
        set("source", c.source); set("target", c.target)
        Prefs.saveConfig(this, c)

        val pg = Prefs.loadProgress(this)
        val canResume = pg != null && pg.source == c.source && pg.target == c.target && pg.nextId > c.startId
        val from = if (c.startId <= 1) "أول منشور في القناة" else "المنشور رقم ${c.startId}"
        val to = if (c.endId > 0) "حتى المنشور ${c.endId}" else "حتى آخر القناة"
        val gap = "الوقت بين كل منشور: ${trimNum(c.delaySec / unitMult(c.delayUnit))} ${unitName(c.delayUnit)}" +
                  (if (c.randomDelay) " (عشوائي حوله)" else "")
        val note = if (c.ownerId == 0L) "\n\nملاحظة: بدون معرّفك تُنسخ صور الألبوم كصور منفصلة." else ""
        val head = "من: ${c.source}\nإلى: ${c.target}\n$gap"

        val startFresh = {
            Prefs.clearProgress(this)
            CopyService.log("بدء من $from")
            CopyService.start(this); toast("بدأ النسخ")
        }
        val b = AlertDialog.Builder(this).setTitle("بدء النسخ")
        if (canResume) {
            b.setMessage("$head\n\nتوقف النسخ السابق عند المنشور ${pg!!.nextId - 1} (نُسخ ${pg.copied}).\n" +
                    "هل تكمل من حيث توقف، أم تبدأ من جديد من $from؟$note")
                .setPositiveButton("أكمل من ${pg.nextId}") { _, _ -> CopyService.start(this); toast("استئناف النسخ") }
                .setNeutralButton("من جديد") { _, _ -> startFresh() }
                .setNegativeButton("إلغاء", null)
        } else {
            b.setMessage("$head\n\nسيبدأ من $from $to.$note")
                .setPositiveButton("ابدأ") { _, _ -> startFresh() }
                .setNegativeButton("إلغاء", null)
        }
        b.show()
    }

    private fun confirmReset() {
        if (CopyService.running) { toast("أوقف النسخ أولاً"); return }
        AlertDialog.Builder(this)
            .setTitle("تصفير التقدم")
            .setMessage("سيبدأ النسخ القادم من رقم البداية من جديد. متأكد؟")
            .setPositiveButton("نعم") { _, _ -> Prefs.clearProgress(this); refresh(); toast("تم التصفير") }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun editPosition() {
        if (CopyService.running) { toast("أوقف النسخ أولاً"); return }
        val c = saveForm()
        val pg = Prefs.loadProgress(this)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText((pg?.nextId ?: c.startId).toString())
            hint = "رقم الرسالة أو رابطها"
        }
        AlertDialog.Builder(this)
            .setTitle("المتابعة من الرسالة رقم")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val id = Prefs.parseMessageId(input.text.toString(), -1)
                if (id < 1) { toast("رقم غير صالح"); return@setPositiveButton }
                val base = if (pg != null && pg.source == c.source && pg.target == c.target) pg
                           else Progress(c.source, c.target, nextId = id, lastFoundId = id - 1)
                Prefs.saveProgress(this, base.copy(nextId = id, lastFoundId = id - 1, finished = false))
                CopyService.log("تم تعديل الموضع يدوياً إلى $id")
                refresh()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    /**
     * اختبار فعلي: يرسل رسالة تجريبية للقناة الهدف ثم يحذفها،
     * ويحاول قراءة رسالة من القناة الأصلية. يعرض رد تلجرام كما هو عند الفشل.
     */
    private fun testConnection() {
        val c = saveForm()
        if (c.token.isEmpty()) { toast("أدخل التوكن أولاً"); return }
        toast("جارِ الاختبار…")
        Thread {
            val out = StringBuilder()
            try {
                val api = TelegramApi(c.token)
                val me = api.getMe()
                if (!me.ok) {
                    out.append("❌ التوكن غير صحيح\n(${me.description})")
                } else {
                    val bot = me.result as JSONObject
                    val botId = bot.getLong("id")
                    out.append("✅ البوت: @${bot.optString("username")}\n\n")

                    // ----- القناة الأصلية -----
                    out.append("القناة الأصلية:\n")
                    out.append(chatInfo(api, c.source, botId))
                    if (c.ownerId != 0L && c.source.isNotEmpty()) {
                        // نحوّل 100 رقم دفعة واحدة لمحادثتك، نعدّ الموجود، ثم نحذفها
                        val ids = (0 until 100).map { c.startId + it }
                        val f = api.copyBatch(c.ownerId.toString(), c.source, ids, true, true, false)
                        val d = f.description.lowercase()
                        if (f.ok) {
                            val arr = f.result as? JSONArray
                            val n = arr?.length() ?: 0
                            if (n > 0) {
                                val del = JSONArray()
                                for (i in 0 until n) del.put(arr!!.getJSONObject(i).optLong("message_id"))
                                try { api.deleteMessages(c.ownerId.toString(), del) } catch (_: Exception) {}
                                out.append("   ✅ القراءة تعمل: وُجد $n منشور بين #${c.startId} و#${c.startId + 99}\n")
                            } else out.append("   ⚠ لا منشورات بين #${c.startId} و#${c.startId + 99}، سيتخطاها التطبيق\n")
                        } else if (d.contains("no messages") || (d.contains("not found") && !d.contains("chat not found"))) {
                            out.append("   ⚠ لا منشورات بين #${c.startId} و#${c.startId + 99} (محذوفة أو رسائل نظام).\n" +
                                       "   الوصول يعمل، والتطبيق سيتخطاها تلقائياً.\n")
                        } else {
                            out.append("   ❌ لا يستطيع القراءة: ${f.description}\n")
                        }
                    }

                    // ----- القناة الهدف: إرسال فعلي -----
                    out.append("\nالقناة الهدف:\n")
                    out.append(chatInfo(api, c.target, botId))
                    if (c.target.isNotEmpty()) {
                        val s = api.sendMessage(c.target, "رسالة اختبار من ناسخ القنوات (ستُحذف)", true, parseHtml = false)
                        if (s.ok) {
                            out.append("   ✅ الإرسال إليها يعمل\n")
                            val mid = (s.result as? JSONObject)?.optLong("message_id") ?: 0L
                            val d = api.deleteMessage(c.target, mid)
                            if (!d.ok) out.append("   ⚠ لم أستطع حذف رسالة الاختبار، احذفها يدوياً\n")
                        } else {
                            out.append("   ❌ لا يستطيع الإرسال: ${s.description}\n")
                        }
                    }

                    // ----- محادثة المالك -----
                    if (c.ownerId != 0L) {
                        val o = api.getChat(c.ownerId.toString())
                        out.append(if (o.ok) "\n✅ محادثتك مع البوت جاهزة\n"
                                   else "\n❌ لا يمكن مراسلتك، افتح البوت واضغط Start\n")
                    }
                }
            } catch (e: Exception) {
                out.append("❌ تعذّر الاتصال بتلجرام: ${e.message}\nتأكد من الإنترنت.")
            }
            runOnUiThread {
                AlertDialog.Builder(this).setTitle("نتيجة الاختبار")
                    .setMessage(out.toString()).setPositiveButton("حسناً", null).show()
            }
        }.start()
    }

    private fun chatInfo(api: TelegramApi, chat: String, botId: Long): String {
        if (chat.isEmpty()) return "   ⚠ لم تُدخل القناة\n"
        val r = api.getChat(chat)
        if (!r.ok) return "   ❌ $chat غير موجودة أو البوت ليس فيها\n   (${r.description})\n"
        val info = r.result as JSONObject
        val type = when (info.optString("type")) {
            "channel" -> "قناة"; "supergroup", "group" -> "مجموعة"; else -> info.optString("type")
        }
        val sb = StringBuilder("   ${info.optString("title")} ($type) [${info.optLong("id")}]\n")
        if (info.optBoolean("has_protected_content", false))
            sb.append("   ⚠ تمنع حفظ المحتوى، النسخ منها سيفشل\n")
        val m = api.getChatMember(chat, botId)
        if (m.ok) {
            val st = (m.result as JSONObject).optString("status")
            sb.append(when (st) {
                "administrator", "creator" -> "   ✅ البوت مشرف\n"
                "member" -> "   ⚠ البوت عضو فقط وليس مشرفاً\n"
                else -> "   ⚠ حالة البوت: $st\n"
            })
        }
        return sb.toString()
    }

    private fun detectOwner() {
        if (CopyService.running) { toast("أوقف النسخ أولاً"); return }
        val token = txt("token").trim()
        if (token.isEmpty()) { toast("أدخل التوكن أولاً"); return }
        toast("جارِ البحث…")
        Thread {
            var msg = ""
            var foundId = 0L
            try {
                val r = TelegramApi(token).getUpdates(0, 0)
                if (!r.ok) {
                    msg = if (r.code == 409) "البوت مرتبط ببرنامج آخر (webhook). استخدم بوتاً مخصصاً."
                          else "خطأ: ${r.description}"
                } else {
                    val arr = r.result as? JSONArray
                    var name = ""
                    if (arr != null) for (i in arr.length() - 1 downTo 0) {
                        val chat = arr.optJSONObject(i)?.optJSONObject("message")?.optJSONObject("chat") ?: continue
                        if (chat.optString("type") == "private") {
                            foundId = chat.optLong("id")
                            name = (chat.optString("first_name") + " " + chat.optString("last_name")).trim()
                            break
                        }
                    }
                    msg = if (foundId != 0L) "✅ تم العثور عليك: $name\nالمعرّف: $foundId"
                          else "لم أجد رسائل. أرسل /start للبوت في تلجرام ثم اضغط اكتشاف مرة أخرى."
                }
            } catch (e: Exception) {
                msg = "تعذّر الاتصال: ${e.message}"
            }
            runOnUiThread {
                if (foundId != 0L) { set("owner", foundId.toString()); saveForm() }
                AlertDialog.Builder(this).setTitle("معرّفك").setMessage(msg)
                    .setPositiveButton("حسناً", null).show()
            }
        }.start()
    }

    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) { toast("التطبيق مستثنى بالفعل"); return }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    // ---------------- تحديث الواجهة ----------------

    private fun refresh() {
        val c = Prefs.loadConfig(this)
        val pg = Prefs.loadProgress(this)
        val running = CopyService.running

        tvStatus.text = when {
            running -> "🟢 " + CopyService.status
            pg == null -> "لم يبدأ النسخ بعد"
            CopyService.status == "متوقف" -> "متوقف عند الرسالة ${pg.nextId}"
            else -> CopyService.status
        }
        btnStart.isEnabled = !running; btnStart.alpha = if (running) 0.5f else 1f
        btnStop.isEnabled = running; btnStop.alpha = if (running) 1f else 0.5f

        if (pg == null) {
            tvStats.text = "نُسخ: 0"
            progress.isIndeterminate = false
            progress.progress = 0
        } else {
            val sb = StringBuilder()
            sb.append("وصل إلى الرسالة: ${pg.nextId - 1}\n")
            sb.append("نُسخ: ${pg.copied}   •   تخطّي: ${pg.filtered + pg.skipped}   •   فشل: ${pg.failed}")
            if (c.dailyLimit > 0) sb.append("\nاليوم: ${Prefs.todayCount(this)} / ${c.dailyLimit}")
            if (c.endId > 0 && pg.source == c.source) {
                val total = (c.endId - c.startId + 1).coerceAtLeast(1)
                val done = (pg.nextId - c.startId).coerceIn(0, total)
                progress.isIndeterminate = false
                progress.progress = (done * 1000 / total).toInt()
                sb.append("\nالإنجاز: ${"%.1f".format(done * 100.0 / total)}%")
                val sessionDone = pg.nextId - CopyService.sessionStartId
                if (running && sessionDone > 0 && CopyService.sessionStartMs > 0) {
                    val elapsed = (System.currentTimeMillis() - CopyService.sessionStartMs) / 1000.0
                    val rate = sessionDone / elapsed.coerceAtLeast(1.0)
                    if (rate > 0) sb.append("   •   المتبقي: ${formatDuration(((total - done) / rate).toLong())}")
                }
            } else {
                progress.isIndeterminate = running
                if (!running) progress.progress = if (pg.finished) 1000 else 0
            }
            tvStats.text = sb.toString()
        }
        tvLog.text = CopyService.logText().ifEmpty { "لا يوجد سجل بعد" }
    }

    private fun formatDuration(sec: Long): String {
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return when {
            h > 0 -> "$h س $m د"
            m > 0 -> "$m د $s ث"
            else -> "$s ث"
        }
    }

    private fun trimNum(d: Double): String = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun openUrl(u: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { toast("لا يوجد تطبيق لفتح الرابط") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
