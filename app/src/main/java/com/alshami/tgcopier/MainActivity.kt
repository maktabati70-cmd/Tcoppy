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
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

class MainActivity : Activity() {

    private lateinit var etToken: EditText
    private lateinit var etSource: EditText
    private lateinit var etTarget: EditText
    private lateinit var etStart: EditText
    private lateinit var etEnd: EditText
    private lateinit var etMissing: EditText
    private lateinit var etDelay: EditText
    private lateinit var etBatch: EditText
    private lateinit var etWatchEvery: EditText
    private lateinit var rbForward: RadioButton
    private lateinit var rbCopy: RadioButton
    private lateinit var cbRemoveCaption: CheckBox
    private lateinit var cbSilent: CheckBox
    private lateinit var cbWatch: CheckBox
    private lateinit var tvStatus: TextView
    private lateinit var tvStats: TextView
    private lateinit var tvLog: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    // الحقول الجديدة: id → View
    private val et = HashMap<String, EditText>()
    private val cb = HashMap<String, CheckBox>()

    private val ui = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etToken = findViewById(R.id.etToken)
        etSource = findViewById(R.id.etSource)
        etTarget = findViewById(R.id.etTarget)
        etStart = findViewById(R.id.etStart)
        etEnd = findViewById(R.id.etEnd)
        etMissing = findViewById(R.id.etMissing)
        etDelay = findViewById(R.id.etDelay)
        etBatch = findViewById(R.id.etBatch)
        etWatchEvery = findViewById(R.id.etWatchEvery)
        rbForward = findViewById(R.id.rbForward)
        rbCopy = findViewById(R.id.rbCopy)
        cbRemoveCaption = findViewById(R.id.cbRemoveCaption)
        cbSilent = findViewById(R.id.cbSilent)
        cbWatch = findViewById(R.id.cbWatch)
        tvStatus = findViewById(R.id.tvStatus)
        tvStats = findViewById(R.id.tvStats)
        tvLog = findViewById(R.id.tvLog)
        progress = findViewById(R.id.progress)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        mapOf("owner" to R.id.etOwner, "delayMax" to R.id.etDelayMax, "daily" to R.id.etDailyLimit,
            "hFrom" to R.id.etHourFrom, "hTo" to R.id.etHourTo, "replace" to R.id.etReplace,
            "sig" to R.id.etSignature, "inc" to R.id.etInclude, "exc" to R.id.etExclude,
            "repEvery" to R.id.etReportEvery).forEach { (k, id) -> et[k] = findViewById(id) }
        mapOf("hours" to R.id.cbHours, "rmLinks" to R.id.cbRemoveLinks, "rmMent" to R.id.cbRemoveMentions,
            "rmBtn" to R.id.cbRemoveButtons, "tText" to R.id.cbTypeText, "tPhoto" to R.id.cbTypePhoto,
            "tVideo" to R.id.cbTypeVideo, "tFile" to R.id.cbTypeFile, "tAudio" to R.id.cbTypeAudio,
            "tOther" to R.id.cbTypeOther, "skipBtn" to R.id.cbSkipButtons, "report" to R.id.cbReport,
            "cmds" to R.id.cbCommands).forEach { (k, id) -> cb[k] = findViewById(id) }

        fillForm(Prefs.loadConfig(this))

        findViewById<CheckBox>(R.id.cbShowToken).setOnCheckedChangeListener { _, show ->
            etToken.inputType = if (show) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            etToken.setSelection(etToken.text.length)
        }

        btnStart.setOnClickListener { onStartClicked() }
        btnStop.setOnClickListener { CopyService.stop(this); toast("جارِ الإيقاف… سيُحفظ الموضع") }
        findViewById<Button>(R.id.btnTest).setOnClickListener { testConnection() }
        findViewById<Button>(R.id.btnReset).setOnClickListener { confirmReset() }
        findViewById<Button>(R.id.btnSetPos).setOnClickListener { editPosition() }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { askBatteryExemption() }
        findViewById<Button>(R.id.btnDetectOwner).setOnClickListener { detectOwner() }
        findViewById<TextView>(R.id.btnClearLog).setOnClickListener { CopyService.clearLog(); refresh() }
        findViewById<TextView>(R.id.btnDev).setOnClickListener {
            openUrl("https://wa.me/963968744241")
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() { super.onResume(); ui.post(ticker) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(ticker); if (!CopyService.running) saveForm() }

    // ---------------- النموذج ----------------

    private fun fillForm(c: CopyConfig) {
        etToken.setText(c.token)
        etSource.setText(c.source)
        etTarget.setText(c.target)
        etStart.setText(c.startId.toString())
        etEnd.setText(c.endId.toString())
        etMissing.setText(c.missingLimit.toString())
        etDelay.setText(trimNum(c.delaySec))
        etBatch.setText(c.batch.toString())
        etWatchEvery.setText(c.watchEverySec.toString())
        rbForward.isChecked = c.forward
        rbCopy.isChecked = !c.forward
        cbRemoveCaption.isChecked = c.removeCaption
        cbSilent.isChecked = c.silent
        cbWatch.isChecked = c.watch
        et["owner"]!!.setText(if (c.ownerId != 0L) c.ownerId.toString() else "")
        et["delayMax"]!!.setText(trimNum(c.delayMaxSec))
        et["daily"]!!.setText(c.dailyLimit.toString())
        et["hFrom"]!!.setText(c.hourFrom.toString())
        et["hTo"]!!.setText(c.hourTo.toString())
        et["replace"]!!.setText(c.replacements)
        et["sig"]!!.setText(c.signature)
        et["inc"]!!.setText(c.includeWords)
        et["exc"]!!.setText(c.excludeWords)
        et["repEvery"]!!.setText(c.reportEvery.toString())
        cb["hours"]!!.isChecked = c.hoursOn
        cb["rmLinks"]!!.isChecked = c.removeLinks
        cb["rmMent"]!!.isChecked = c.removeMentions
        cb["rmBtn"]!!.isChecked = c.removeButtons
        cb["tText"]!!.isChecked = c.typeText
        cb["tPhoto"]!!.isChecked = c.typePhoto
        cb["tVideo"]!!.isChecked = c.typeVideo
        cb["tFile"]!!.isChecked = c.typeFile
        cb["tAudio"]!!.isChecked = c.typeAudio
        cb["tOther"]!!.isChecked = c.typeOther
        cb["skipBtn"]!!.isChecked = c.skipWithButtons
        cb["report"]!!.isChecked = c.reportOn
        cb["cmds"]!!.isChecked = c.commandsOn
    }

    private fun num(k: String, def: Int) = et[k]!!.text.toString().trim().toIntOrNull() ?: def
    private fun dec(v: String, def: Double) = v.trim().replace(',', '.').toDoubleOrNull() ?: def
    private fun txt(k: String) = et[k]!!.text.toString()
    private fun chk(k: String) = cb[k]!!.isChecked

    private fun readForm(): CopyConfig = CopyConfig(
        token = etToken.text.toString().trim(),
        source = Prefs.normalizeChat(etSource.text.toString()),
        target = Prefs.normalizeChat(etTarget.text.toString()),
        startId = Prefs.parseMessageId(etStart.text.toString(), 1).coerceAtLeast(1),
        endId = Prefs.parseMessageId(etEnd.text.toString(), 0).coerceAtLeast(0),
        missingLimit = (etMissing.text.toString().toIntOrNull() ?: 50).coerceIn(5, 5000),
        delaySec = (etDelay.text.toString().replace(',', '.').toDoubleOrNull() ?: 3.0).coerceIn(0.0, 86400.0),
        batch = (etBatch.text.toString().toIntOrNull() ?: 1).coerceIn(1, 100),
        forward = rbForward.isChecked,
        removeCaption = cbRemoveCaption.isChecked,
        silent = cbSilent.isChecked,
        watch = cbWatch.isChecked,
        watchEverySec = (etWatchEvery.text.toString().toIntOrNull() ?: 60).coerceIn(10, 86400),
        ownerId = txt("owner").trim().toLongOrNull() ?: 0L,
        delayMaxSec = dec(txt("delayMax"), 0.0).coerceIn(0.0, 86400.0),
        dailyLimit = num("daily", 0).coerceIn(0, 100000),
        hoursOn = chk("hours"),
        hourFrom = num("hFrom", 8).coerceIn(0, 23),
        hourTo = num("hTo", 23).coerceIn(0, 23),
        replacements = txt("replace"),
        removeLinks = chk("rmLinks"),
        removeMentions = chk("rmMent"),
        removeButtons = chk("rmBtn"),
        signature = txt("sig"),
        typeText = chk("tText"), typePhoto = chk("tPhoto"), typeVideo = chk("tVideo"),
        typeFile = chk("tFile"), typeAudio = chk("tAudio"), typeOther = chk("tOther"),
        includeWords = txt("inc"),
        excludeWords = txt("exc"),
        skipWithButtons = chk("skipBtn"),
        reportOn = chk("report"),
        reportEvery = num("repEvery", 0).coerceIn(0, 1000000),
        commandsOn = chk("cmds")
    )

    private fun saveForm(): CopyConfig {
        val c = readForm()
        Prefs.saveConfig(this, c)
        return c
    }

    // ---------------- الأزرار ----------------

    private fun onStartClicked() {
        if (CopyService.running) { toast("النسخ يعمل بالفعل"); return }
        val c = readForm()
        when {
            c.token.isEmpty() || !c.token.contains(":") -> { toast("أدخل توكن البوت الصحيح"); return }
            c.source.isEmpty() -> { toast("أدخل القناة الأصلية"); return }
            c.target.isEmpty() -> { toast("أدخل القناة الهدف"); return }
            c.source == c.target -> { toast("القناة الأصلية والهدف متطابقتان!"); return }
            c.endId in 1 until c.startId -> { toast("رقم النهاية أصغر من رقم البداية"); return }
            c.needsInspect && c.ownerId == 0L -> {
                toast("الفلاتر وتعديل النص تحتاج معرّفك — اضغط «اكتشاف معرّفي»"); return
            }
            !(c.typeText || c.typePhoto || c.typeVideo || c.typeFile || c.typeAudio || c.typeOther) -> {
                toast("اختر نوعاً واحداً على الأقل للنسخ"); return
            }
        }
        // عرض القيم بعد التنسيق ليتأكد المستخدم
        etSource.setText(c.source); etTarget.setText(c.target)
        Prefs.saveConfig(this, c)

        val pg = Prefs.loadProgress(this)
        val resume = pg != null && pg.source == c.source && pg.target == c.target
        val msg = if (resume) "سيستأنف النسخ من الرسالة رقم ${pg!!.nextId}\n(نُسخ سابقاً: ${pg.copied})"
                  else "سيبدأ النسخ من الرسالة رقم ${c.startId}" +
                       (if (c.endId > 0) " حتى ${c.endId}" else " حتى آخر القناة") +
                       "\nالانتظار: " + (if (c.delayMaxSec > c.delaySec)
                           "${trimNum(c.delaySec)}–${trimNum(c.delayMaxSec)} ثانية (عشوائي)"
                           else "${trimNum(c.delaySec)} ثانية")
        AlertDialog.Builder(this)
            .setTitle("بدء النسخ")
            .setMessage("من: ${c.source}\nإلى: ${c.target}\n\n$msg" + extrasText(c))
            .setPositiveButton("ابدأ") { _, _ -> CopyService.start(this); toast("بدأ النسخ") }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun confirmReset() {
        if (CopyService.running) { toast("أوقف النسخ أولاً"); return }
        AlertDialog.Builder(this)
            .setTitle("تصفير التقدم")
            .setMessage("سيُنسى الموضع الحالي والإحصائيات، وفي المرة القادمة يبدأ النسخ من رقم البداية. متأكد؟")
            .setPositiveButton("نعم، صفّر") { _, _ -> Prefs.clearProgress(this); refresh(); toast("تم التصفير") }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    /** تعديل يدوي للموضع التالي (مثلاً لتخطّي جزء أو إعادة نسخ جزء) */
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
                           else Progress(c.source, c.target, id, id - 1, 0, 0, 0, System.currentTimeMillis(), false)
                Prefs.saveProgress(this, base.copy(nextId = id, lastFoundId = id - 1, finished = false))
                CopyService.log("✎ تم تعديل الموضع يدوياً إلى $id")
                refresh()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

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
                    out.append("❌ التوكن غير صحيح: ${me.description}")
                } else {
                    val bot = me.result as JSONObject
                    val botId = bot.getLong("id")
                    out.append("✅ البوت: @${bot.optString("username")}\n\n")
                    out.append(checkChat(api, "المصدر", c.source, botId, needPost = false))
                    out.append("\n")
                    out.append(checkChat(api, "الهدف", c.target, botId, needPost = true))
                    if (c.ownerId != 0L) {
                        val o = api.getChat(c.ownerId.toString())
                        out.append(if (o.ok) "\n✅ محادثتك مع البوت جاهزة (للتقارير والفلاتر)\n"
                                   else "\n❌ لا يمكن مراسلتك — افتح البوت واضغط Start\n")
                    }
                }
            } catch (e: Exception) {
                out.append("❌ تعذّر الاتصال بتلجرام: ${e.message}\nتأكد من الإنترنت (أو VPN إن كان تلجرام محجوباً).")
            }
            runOnUiThread {
                AlertDialog.Builder(this).setTitle("نتيجة الاختبار")
                    .setMessage(out.toString()).setPositiveButton("حسناً", null).show()
            }
        }.start()
    }

    private fun checkChat(api: TelegramApi, label: String, chat: String, botId: Long, needPost: Boolean): String {
        if (chat.isEmpty()) return "⚠ $label: لم تُدخل القناة\n"
        val r = api.getChat(chat)
        if (!r.ok) return "❌ $label ($chat): لم يتم الوصول — أضف البوت مشرفاً في القناة\n"
        val info = r.result as JSONObject
        val sb = StringBuilder("📡 $label: ${info.optString("title")}  [${info.optLong("id")}]\n")
        if (info.optBoolean("has_protected_content", false))
            sb.append("   ⚠ القناة تمنع النسخ (محتوى محمي) — النسخ سيفشل\n")
        val m = api.getChatMember(chat, botId)
        if (m.ok) {
            val mem = m.result as JSONObject
            val st = mem.optString("status")
            when {
                st == "administrator" && needPost && !mem.optBoolean("can_post_messages", false) ->
                    sb.append("   ❌ البوت مشرف لكن بدون صلاحية نشر الرسائل\n")
                st == "administrator" || st == "creator" -> sb.append("   ✅ البوت مشرف\n")
                else -> sb.append("   ⚠ حالة البوت: $st — يجب أن يكون مشرفاً\n")
            }
        }
        return sb.toString()
    }

    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) { toast("التطبيق مستثنى بالفعل ✅"); return }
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

        tvStatus.text = if (running) "🟢 " + CopyService.status
                        else if (pg == null) "⚪ لم يبدأ النسخ بعد" else CopyService.status.let {
                            if (it == "متوقف") "⏸ متوقف عند الرسالة ${pg.nextId}" else it
                        }
        btnStart.isEnabled = !running
        btnStart.alpha = if (running) 0.5f else 1f
        btnStop.isEnabled = running
        btnStop.alpha = if (running) 1f else 0.5f

        if (pg == null) {
            tvStats.text = "الموضع: —\nنُسخ: 0   •   مُستبعد: 0   •   فشل: 0"
            progress.progress = 0
        } else {
            val sb = StringBuilder()
            sb.append("📍 وصل إلى الرسالة: ${pg.nextId - 1}   (التالية: ${pg.nextId})\n")
            sb.append("✅ نُسخ: ${pg.copied}   •   🧹 مُستبعد: ${pg.filtered}\n")
            sb.append("🕳 غير موجود: ${pg.skipped}   •   ❌ فشل: ${pg.failed}\n")
            sb.append("📅 اليوم: ${Prefs.todayCount(this)}" + (if (c.dailyLimit > 0) " / ${c.dailyLimit}" else "") + "\n")
            if (c.endId > 0 && pg.source == c.source) {
                val total = (c.endId - c.startId + 1).coerceAtLeast(1)
                val done = (pg.nextId - c.startId).coerceIn(0, total)
                val pct = done * 100.0 / total
                progress.isIndeterminate = false
                progress.progress = (done * 1000 / total).toInt()
                sb.append("📈 الإنجاز: ${"%.1f".format(pct)}%  (${done} من ${total})\n")
                val sessionDone = pg.nextId - CopyService.sessionStartId
                if (running && sessionDone > 0 && CopyService.sessionStartMs > 0) {
                    val elapsed = (System.currentTimeMillis() - CopyService.sessionStartMs) / 1000.0
                    val rate = sessionDone / elapsed.coerceAtLeast(1.0)
                    if (rate > 0) sb.append("⏳ الوقت المتبقي تقريباً: ${formatDuration(((total - done) / rate).toLong())}\n")
                }
            } else {
                progress.isIndeterminate = running
                if (!running) progress.progress = if (pg.finished) 1000 else 0
                sb.append("📈 حتى آخر القناة (النهاية غير محددة)\n")
            }
            sb.append("🔁 ${pg.source} ← ${pg.target}")
            tvStats.text = sb.toString()
        }
        tvLog.text = CopyService.logText().ifEmpty { "لا يوجد سجل بعد" }
    }

    /** ملخص الإعدادات الإضافية في نافذة التأكيد */
    private fun extrasText(c: CopyConfig): String {
        val l = ArrayList<String>()
        if (c.needsInspect) l.add("🧠 الوضع الذكي (فلترة/تعديل)")
        if (Content.parseReplacements(c.replacements).isNotEmpty()) l.add("✂ استبدال ${Content.parseReplacements(c.replacements).size} نص")
        if (c.removeLinks) l.add("🔗 حذف الروابط")
        if (c.removeMentions) l.add("@ حذف المعرّفات")
        if (c.signature.isNotBlank()) l.add("✍ إضافة توقيع")
        if (c.dailyLimit > 0) l.add("📅 حد يومي ${c.dailyLimit}")
        if (c.hoursOn) l.add("🕗 من ${c.hourFrom}:00 إلى ${c.hourTo}:00")
        if (c.watch) l.add("👀 مراقبة الجديد بعد الانتهاء")
        return if (l.isEmpty()) "" else "\n\n" + l.joinToString("\n")
    }

    /** يقرأ آخر رسالة خاصة وصلت للبوت ليعرف معرّف المالك */
    private fun detectOwner() {
        if (CopyService.running) { toast("أوقف النسخ أولاً"); return }
        val token = etToken.text.toString().trim()
        if (token.isEmpty()) { toast("أدخل التوكن أولاً"); return }
        toast("جارِ البحث…")
        Thread {
            var msg = ""
            var foundId = 0L
            try {
                val r = TelegramApi(token).getUpdates(0, 0)
                if (!r.ok) {
                    msg = if (r.code == 409) "البوت مرتبط بـ webhook. احذفه أولاً أو استخدم بوتاً آخر."
                          else "خطأ: ${r.description}"
                } else {
                    val arr = r.result as? org.json.JSONArray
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
                          else "لم أجد رسائل. افتح البوت في تلجرام، أرسل /start، ثم اضغط الزر مرة أخرى خلال دقائق."
                }
            } catch (e: Exception) {
                msg = "تعذّر الاتصال: ${e.message}"
            }
            runOnUiThread {
                if (foundId != 0L) { et["owner"]!!.setText(foundId.toString()); saveForm() }
                AlertDialog.Builder(this).setTitle("معرّف المالك").setMessage(msg)
                    .setPositiveButton("حسناً", null).show()
            }
        }.start()
    }

    private fun formatDuration(sec: Long): String {
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return when {
            h > 0 -> "${h} س ${m} د"
            m > 0 -> "${m} د ${s} ث"
            else -> "${s} ث"
        }
    }

    private fun trimNum(d: Double): String =
        if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun openUrl(u: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { toast("لا يوجد تطبيق لفتح الرابط") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
