package com.alshami.tgcopier

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToLong

class MainActivity : Activity() {

    private val et = HashMap<String, EditText>()
    private val cb = HashMap<String, CompoundButton>()
    private lateinit var rbForward: RadioButton
    private lateinit var rbCopy: RadioButton
    private lateinit var rbUnits: List<RadioButton>
    private lateinit var rbFromFirst: RadioButton
    private lateinit var rbFromId: RadioButton

    private lateinit var tvStatus: TextView
    private lateinit var statusDot: View
    private lateinit var tvPercent: TextView
    private lateinit var tvPosition: TextView
    private lateinit var tvCopied: TextView
    private lateinit var tvRemain: TextView
    private lateinit var tvSkipped: TextView
    private lateinit var tvFailed: TextView
    private lateinit var tvEta: TextView
    private lateinit var bar: GlowBar
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var tvLog: TextView
    private lateinit var tvLogLast: TextView
    private lateinit var logBox: View

    private val ui = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 1000) }
    }

    @SuppressLint("ClickableViewAccessibility")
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

        tvStatus = findViewById(R.id.tvStatus)
        statusDot = findViewById(R.id.statusDot)
        tvPercent = findViewById(R.id.tvPercent)
        tvPosition = findViewById(R.id.tvPosition)
        tvCopied = findViewById(R.id.tvCopied)
        tvRemain = findViewById(R.id.tvRemain)
        tvSkipped = findViewById(R.id.tvSkipped)
        tvFailed = findViewById(R.id.tvFailed)
        tvEta = findViewById(R.id.tvEta)
        bar = findViewById(R.id.bar)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        tvLog = findViewById(R.id.tvLog)
        tvLogLast = findViewById(R.id.tvLogLast)
        logBox = findViewById(R.id.logBox)

        try {
            findViewById<TextView>(R.id.tvVersion).text =
                "v" + packageManager.getPackageInfo(packageName, 0).versionName
        } catch (_: Exception) {}

        fillForm(Prefs.loadConfig(this))

        // إظهار/إخفاء التوكن
        findViewById<CompoundButton>(R.id.cbShowToken).setOnCheckedChangeListener { _, show ->
            val t = et["token"]!!
            t.inputType = InputType.TYPE_CLASS_TEXT or
                    if (show) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            t.setSelection(t.text.length)
        }
        rbFromFirst.setOnCheckedChangeListener { _, _ -> updateStartField() }
        cb["hours"]!!.setOnCheckedChangeListener { _, _ -> updateHoursRow() }

        // الأقسام القابلة للطي
        setupExpander(R.id.btnAdvanced, R.id.advancedBox, R.id.ivAdvChevron, null)
        setupExpander(R.id.btnLog, R.id.logBox, R.id.ivLogChevron) { refresh() }
        setupExpander(R.id.btnDelSection, R.id.delBox, R.id.ivDelChevron, null)
        findViewById<RadioButton>(R.id.rbDelAll).setOnCheckedChangeListener { _, all ->
            findViewById<View>(R.id.etDelSpec).visibility = if (all) View.GONE else View.VISIBLE
        }
        findViewById<Button>(R.id.btnDelete).setOnClickListener { onDeleteClicked() }
        findViewById<Button>(R.id.btnScan).setOnClickListener { onScanClicked() }
        setupExpander(R.id.btnExpSection, R.id.expBox, R.id.ivExpChevron, null)
        findViewById<Button>(R.id.btnExport).setOnClickListener { onExportClicked() }
        findViewById<Button>(R.id.btnShareDrive).setOnClickListener { shareToDrive() }
        findViewById<View>(R.id.rowFirst).setOnClickListener { openPost(true) }
        findViewById<View>(R.id.rowLast).setOnClickListener { openPost(false) }

        // السجل يمرَّر داخل الصفحة دون أن تتحرك الصفحة معه
        findViewById<ScrollView>(R.id.logScroll).setOnTouchListener { v, _ ->
            v.parent.requestDisallowInterceptTouchEvent(true); false
        }

        btnStart.setOnClickListener { onStartClicked() }
        btnStop.setOnClickListener { CopyService.stop(this); toast("جارِ الإيقاف… سيُحفظ الموضع") }
        findViewById<Button>(R.id.btnTest).setOnClickListener { testConnection() }
        findViewById<Button>(R.id.btnReset).setOnClickListener { confirmReset() }
        findViewById<Button>(R.id.btnSetPos).setOnClickListener { editPosition() }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { askBatteryExemption() }
        findViewById<Button>(R.id.btnDetectOwner).setOnClickListener { detectOwner() }
        findViewById<TextView>(R.id.btnClearLog).setOnClickListener { CopyService.clearLog(); refresh() }
        findViewById<TextView>(R.id.btnDev).setOnClickListener { openUrl("https://t.me/Nacher_Kh_bot") }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() { super.onResume(); ui.post(ticker) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(ticker); if (!CopyService.running) saveForm() }

    private fun setupExpander(headerId: Int, boxId: Int, chevronId: Int, onOpen: (() -> Unit)?) {
        val box = findViewById<View>(boxId)
        val chev = findViewById<ImageView>(chevronId)
        findViewById<View>(headerId).setOnClickListener {
            val open = box.visibility != View.VISIBLE
            if (open) {
                box.alpha = 0f
                box.visibility = View.VISIBLE
                box.animate().alpha(1f).setDuration(180).start()
                onOpen?.invoke()
            } else box.visibility = View.GONE
            chev.animate().rotation(if (open) 180f else 0f).setDuration(180).start()
        }
    }

    private fun updateStartField() {
        et["start"]!!.visibility = if (rbFromId.isChecked) View.VISIBLE else View.GONE
    }

    private fun updateHoursRow() {
        findViewById<View>(R.id.hoursRow).visibility = if (cb["hours"]!!.isChecked) View.VISIBLE else View.GONE
    }

    // ---------------- النموذج ----------------

    private fun txt(k: String) = et[k]!!.text.toString()
    private fun num(k: String, def: Int) = txt(k).trim().toIntOrNull() ?: def
    private fun chk(k: String) = cb[k]!!.isChecked
    private fun set(k: String, v: String) = et[k]!!.setText(v)

    private fun fillForm(c: CopyConfig) {
        set("token", c.token); set("source", c.source); set("target", c.target)
        set("owner", if (c.ownerId != 0L) c.ownerId.toString() else "")
        set("start", if (c.startId > 1) c.startId.toString() else "")
        set("end", if (c.endId > 0) c.endId.toString() else "")
        rbFromFirst.isChecked = c.startId <= 1
        rbFromId.isChecked = c.startId > 1
        val unit = c.delayUnit.coerceIn(0, 2)
        set("delay", trimNum(c.delaySec / unitMult(unit)))
        rbUnits[unit].isChecked = true
        set("daily", if (c.dailyLimit > 0) c.dailyLimit.toString() else "")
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
        updateStartField()
        updateHoursRow()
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
        delaySec = ((txt("delay").trim().replace(',', '.').toDoubleOrNull() ?: 6.0) * unitMult(selectedUnit()))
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
            b.setMessage("$head\n\nتوقف النسخ السابق بعد نسخ ${pg!!.copied} منشور.\n" +
                    "هل تكمل من حيث توقف، أم تبدأ من جديد من $from؟$note")
                .setPositiveButton("أكمل النسخ") { _, _ -> CopyService.start(this); toast("استئناف النسخ") }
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
        val dp = resources.displayMetrics.density
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText((pg?.nextId ?: c.startId).toString())
            hint = "رقم المنشور أو رابطه"
            setBackgroundResource(R.drawable.field_bg)
            setTextColor(Color.parseColor("#E8EEF6"))
            setHintTextColor(Color.parseColor("#56677F"))
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            minHeight = (48 * dp).toInt()
            isSingleLine = true
        }
        val wrap = android.widget.FrameLayout(this).apply {
            setPadding((22 * dp).toInt(), (8 * dp).toInt(), (22 * dp).toInt(), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("المتابعة من المنشور رقم")
            .setView(wrap)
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
                                out.append("   ✅ القراءة منها تعمل\n")
                            } else out.append("   ✅ الوصول يعمل\n")
                        } else if (d.contains("no messages") || (d.contains("not found") && !d.contains("chat not found"))) {
                            out.append("   ✅ الوصول يعمل\n")
                        } else if (d.contains("can't be")) {
                            out.append("   ✅ الوصول يعمل (بداية النطاق فيها رسائل نظام تُتخطّى تلقائياً)\n")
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

    // ---------------- الفحص ----------------

    private fun onScanClicked() {
        if (CopyService.running) { toast("أوقف العملية الجارية أولاً"); return }
        val c = saveForm()
        when {
            c.token.isEmpty() -> { toast("أدخل توكن البوت أولاً"); return }
            c.source.isEmpty() -> { toast("أدخل القناة الأصلية"); return }
            c.ownerId == 0L -> { toast("الفحص يحتاج معرّفك، اضغط «اكتشاف»"); return }
        }
        set("source", c.source)
        CopyService.startScan(this)
        toast("بدأ فحص القناة")
    }

    // ---------------- التصدير ----------------

    private fun onExportClicked() {
        if (CopyService.running) { toast("أوقف العملية الجارية أولاً"); return }
        val c = saveForm()
        when {
            c.token.isEmpty() -> { toast("أدخل توكن البوت أولاً"); return }
            c.source.isEmpty() -> { toast("أدخل القناة الأصلية"); return }
            c.ownerId == 0L -> { toast("الحفظ يحتاج معرّفك، اضغط «اكتشاف»"); return }
        }
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
            toast("اسمح بالوصول للتخزين ثم اضغط «بدء الحفظ» مجدداً")
            return
        }
        CopyService.startExport(this, findViewById<CompoundButton>(R.id.cbExpMedia).isChecked)
        toast("بدأ حفظ القناة")
    }

    /** يرسل كل ملفات آخر تصدير إلى تطبيق Google Drive (أو أي تطبيق تختاره) */
    private fun shareToDrive() {
        val folder = Prefs.exportFolder(this)
        if (folder.isEmpty()) { toast("احفظ القناة أولاً"); return }
        if (Build.VERSION.SDK_INT < 29) {
            toast("افتح مجلد Download/TgCopier/$folder من تطبيق الملفات وارفعه إلى درايف"); return
        }
        val uris = ExportWriter.listUris(this, folder)
        if (uris.isEmpty()) { toast("لم أجد ملفات في مجلد الحفظ"); return }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent(send).setPackage("com.google.android.apps.docs"))
        } catch (e: Exception) {
            startActivity(Intent.createChooser(send, "رفع ${uris.size} ملف إلى"))
        }
    }

    private fun openPost(first: Boolean) {
        val c = Prefs.loadConfig(this)
        val sc = Prefs.scan(this, c.source) ?: return
        val id = if (first) sc.first else sc.last
        val url = when {
            c.source.startsWith("@") -> "https://t.me/${c.source.removePrefix("@")}/$id"
            c.source.startsWith("-100") -> "https://t.me/c/${c.source.removePrefix("-100")}/$id"
            else -> return
        }
        openUrl(url)
    }

    // ---------------- الحذف ----------------

    private fun onDeleteClicked() {
        if (CopyService.running) { toast("أوقف العملية الجارية أولاً"); return }
        val c = saveForm()
        if (c.token.isEmpty()) { toast("أدخل توكن البوت أولاً"); return }
        val toTarget = findViewById<RadioButton>(R.id.rbDelTarget).isChecked
        val chat = if (toTarget) c.target else c.source
        val name = if (toTarget) "القناة الهدف" else "القناة الأصلية"
        if (chat.isEmpty()) { toast("أدخل $name في الإعداد الأساسي"); return }
        val all = findViewById<RadioButton>(R.id.rbDelAll).isChecked

        if (!all) {
            val spec = findViewById<EditText>(R.id.etDelSpec).text.toString()
            val ids = CopyService.parseSpec(spec)
            when {
                ids == null -> { toast("صيغة غير صحيحة. مثال: 120-150 أو رابط منشور"); return }
                ids.isEmpty() -> { toast("الصق روابط المنشورات أو أرقامها"); return }
            }
            AlertDialog.Builder(this)
                .setTitle("حذف منشورات")
                .setMessage("سيُحذف ${ids!!.size} منشور من $name ($chat).\nلا يمكن التراجع عن الحذف.")
                .setPositiveButton("حذف") { _, _ ->
                    CopyService.startDelete(this, chat, spec, false, false); toast("بدأ الحذف")
                }
                .setNegativeButton("إلغاء", null)
                .show()
            return
        }

        // حذف كل المحتوى: تأكيد بكتابة كلمة "حذف"
        val dp = resources.displayMetrics.density
        val input = EditText(this).apply {
            hint = "اكتب: حذف"
            setBackgroundResource(R.drawable.field_bg)
            setTextColor(Color.parseColor("#E8EEF6"))
            setHintTextColor(Color.parseColor("#56677F"))
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            minHeight = (48 * dp).toInt()
            isSingleLine = true
        }
        val reset = android.widget.CheckBox(this).apply {
            text = "تصفير تقدم النسخ أيضاً (لإعادة النسخ من البداية)"
            isChecked = toTarget
            setTextColor(Color.parseColor("#E8EEF6"))
            buttonTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#2AABEE"))
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (8 * dp).toInt(), (22 * dp).toInt(), 0)
            addView(input)
            addView(reset)
        }
        AlertDialog.Builder(this)
            .setTitle("حذف كل محتوى $name")
            .setMessage("سيُحذف كل ما في $chat نهائياً.\nللتأكيد اكتب كلمة «حذف».")
            .setView(box)
            .setPositiveButton("حذف الكل") { _, _ ->
                if (input.text.toString().trim() != "حذف") { toast("لم يتم الحذف: كلمة التأكيد غير صحيحة"); return@setPositiveButton }
                CopyService.startDelete(this, chat, "", true, reset.isChecked); toast("بدأ حذف كل المحتوى")
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // ---------------- تحديث الواجهة ----------------

    private val emojiPrefix = Regex("^[^\\p{L}\\p{N}#]+")
    private val clockFmt = SimpleDateFormat("h:mm", Locale.US)
    private fun clock(t: Long): String {
        val d = Date(t)
        val ampm = if (SimpleDateFormat("a", Locale.US).format(d) == "AM") "ص" else "م"
        return "الساعة ${clockFmt.format(d)} $ampm"
    }

    private fun setDot(color: String) {
        val d = statusDot.background.mutate() as? GradientDrawable ?: return
        d.setColor(Color.parseColor(color))
    }

    private fun refresh() {
        val c = Prefs.loadConfig(this)
        val pg = Prefs.loadProgress(this)
        val running = CopyService.running
        val raw = CopyService.status

        // ---- الحالة ----
        val waiting = raw.startsWith("⏳") || raw.startsWith("🌙") || raw.startsWith("📅")
        val error = raw.startsWith("❌")
        val clean = raw.replace(emojiPrefix, "").trim()
        tvStatus.text = when {
            running -> clean
            error -> clean
            pg == null -> "جاهز للبدء"
            pg.finished -> "اكتمل النسخ"
            else -> "متوقف بعد نسخ ${pg.copied} منشور"
        }
        setDot(when {
            error -> "#EF5350"
            running && waiting -> "#F5A524"
            running -> "#34C77B"
            pg?.finished == true -> "#2AABEE"
            else -> "#8496AD"
        })
        btnStart.isEnabled = !running
        btnStart.text = if (pg != null && !pg.finished && pg.source == c.source && pg.target == c.target) "متابعة النسخ" else "بدء النسخ"
        btnStop.isEnabled = running
        for (bid in intArrayOf(R.id.btnScan, R.id.btnExport, R.id.btnDelete))
            findViewById<Button>(bid).apply { isEnabled = !running; alpha = if (running) 0.45f else 1f }
        val folder = Prefs.exportFolder(this)
        findViewById<TextView>(R.id.tvExpFolder).apply {
            visibility = if (folder.isEmpty()) View.GONE else View.VISIBLE
            text = "آخر حفظ: Download/TgCopier/$folder"
        }

        // ---- بطاقة نتيجة الفحص ----
        val info = Prefs.scanInfo(this, c.source)
        val sr = Prefs.scan(this, c.source)
        findViewById<View>(R.id.scanCard).visibility = if (info != null && sr != null) View.VISIBLE else View.GONE
        if (info != null && sr != null) {
            fun meta(id: Long, i: String, label: String) =
                "$label  ·  #$id" + (i.substringBefore('|').let { if (it.isEmpty()) "" else "  ·  $it" })
            findViewById<TextView>(R.id.tvFirstMeta).text = meta(sr.first, info.first, "أول منشور")
            findViewById<TextView>(R.id.tvFirstText).text = info.first.substringAfter('|').ifEmpty { "—" }
            findViewById<TextView>(R.id.tvLastMeta).text = meta(sr.last, info.second, "آخر منشور")
            findViewById<TextView>(R.id.tvLastText).text = info.second.substringAfter('|').ifEmpty { "—" }
            findViewById<TextView>(R.id.tvScanCount).text =
                (if (sr.exact) "" else "نحو ") + fmtNum(sr.total) + " منشور"
        }
        btnStop.alpha = if (running) 1f else 0.45f

        // ---- الأرقام ----
        val scanRes = Prefs.scan(this, c.source)
        if (running && CopyService.scanning) {
            val total = CopyService.scanTotal
            val frac = if (total > 0) CopyService.scanDone.toDouble() / total else 0.0
            tvPercent.text = if (total > 0) "${(frac * 100).toInt()}%" else ""
            bar.indeterminate = total == 0L
            bar.setProgress(frac.toFloat())
            bar.active = true
            tvPosition.text = "فحص القناة: الخطوة ${minOf(CopyService.scanDone + 1, total)} من $total"
            tvSkipped.text = "—"
            tvRemain.text = "—"
            tvEta.text = "بعد انتهاء الفحص"
        } else if (pg == null && scanRes != null) {
            val approx = if (scanRes.exact) "" else "~"
            tvPercent.text = "0%"
            bar.indeterminate = false; bar.active = false; bar.setProgress(0f)
            tvPosition.text = "القناة فيها $approx${fmtNum(scanRes.total)} منشور حقيقي · اضغط بدء النسخ"
            tvCopied.text = "0"; tvFailed.text = "0"
            tvSkipped.text = approx + fmtNum(scanRes.total)
            tvRemain.text = approx + fmtNum(scanRes.total)
            tvEta.text = etaText(c, scanRes.total)
        } else if (running && CopyService.exporting) {
            val tot = scanRes?.total ?: 0L
            val frac = if (tot > 0) (CopyService.expPosts.toDouble() / tot).coerceAtMost(1.0) else 0.0
            tvPercent.text = if (tot > 0) "${(frac * 100).toInt()}%" else ""
            bar.indeterminate = tot == 0L
            bar.setProgress(frac.toFloat())
            bar.active = true
            tvPosition.text = "حفظ القناة: ${fmtNum(CopyService.expPosts)} منشور، ${fmtNum(CopyService.expFiles)} ملف"
            tvEta.text = "—"
        } else if (running && CopyService.deleting) {
            val total = CopyService.delTotal.coerceAtLeast(1)
            val frac = CopyService.delDone.toDouble() / total
            tvPercent.text = if (CopyService.delTotal > 0) "${(frac * 100).toInt()}%" else ""
            bar.indeterminate = CopyService.delTotal == 0L
            bar.setProgress(frac.toFloat())
            bar.active = true
            tvPosition.text = if (CopyService.delTotal > 0) "حذف ${fmtNum(CopyService.delDone)} من ${fmtNum(CopyService.delTotal)}" else "جارِ التحضير للحذف…"
            tvEta.text = "—"
        } else if (pg == null || pg.source != c.source) {
            tvPercent.text = ""
            tvPosition.text = if (c.source.isEmpty()) "أدخل القناتين ثم اضغط بدء النسخ" else "لم يبدأ النسخ بعد"
            tvCopied.text = "0"; tvSkipped.text = "—"; tvFailed.text = "0"; tvRemain.text = "—"
            tvEta.text = "—"
            bar.indeterminate = false; bar.active = false; bar.setProgress(0f)
        } else {
            val last = if (c.endId > 0) c.endId else Prefs.srcLast(this, c.source)
            val base = c.startId
            tvCopied.text = fmtNum(pg.copied)
            tvSkipped.text = "—"
            tvFailed.text = fmtNum(pg.failed)

            val scan = Prefs.scan(this, c.source)
            val doneNow = pg.copied + pg.filtered + pg.failed
            if (scan != null) {
                // أرقام فعلية من فحص القناة
                val grand = (scan.baseDone + scan.total).coerceAtLeast(doneNow).coerceAtLeast(1)
                val remain = if (pg.finished && !running) 0L else (grand - doneNow).coerceAtLeast(0)
                val frac = doneNow.toDouble() / grand
                val approx = if (scan.exact) "" else "~"
                tvPercent.text = "${(frac * 100).toInt()}%"
                bar.indeterminate = false
                bar.setProgress(frac.toFloat())
                tvSkipped.text = approx + fmtNum(grand)
                tvPosition.text = "تم $doneNow من $approx$grand منشور" +
                        (if (pg.filtered > 0) "  ·  مستبعد بالفلاتر ${pg.filtered}" else "")
                tvRemain.text = approx + fmtNum(remain)
                tvEta.text = etaText(c, remain)
            } else if (last > 0 && last >= base) {
                val total = (last - base + 1).toDouble()
                val doneIds = (pg.nextId - base).coerceIn(0, last - base + 1)
                val frac = if (pg.finished && c.endId == 0L) 1.0 else doneIds / total
                tvPercent.text = "${(frac * 100).toInt()}%"
                bar.indeterminate = false
                bar.setProgress(frac.toFloat())
                tvPosition.text = "تم نسخ ${pg.copied} منشور"

                // كثافة المنشورات الفعلية بين الأرقام (لاستبعاد المحذوف من التقدير)
                val found = pg.copied + pg.filtered + pg.failed
                val density = if (doneIds >= 30 && found > 0) found.toDouble() / doneIds else 1.0
                val remain = if (pg.finished) 0L else ((last - pg.nextId + 1).coerceAtLeast(0) * density).roundToLong()
                tvRemain.text = if (c.endId > 0) fmtNum(remain) else "~" + fmtNum(remain)
                tvEta.text = etaText(c, remain)
            } else {
                tvPercent.text = ""
                bar.indeterminate = running
                if (!running) bar.setProgress(if (pg.finished) 1f else 0f)
                tvPosition.text = "تم نسخ ${pg.copied} منشور"
                tvRemain.text = "—"
                tvEta.text = when {
                    running && raw.contains("فحص") -> "جارِ فحص القناة…"
                    c.ownerId == 0L -> "أدخل معرّفك أو حدّد نقطة التوقف"
                    else -> "يُحسب عند البدء"
                }
            }
            bar.active = running && !waiting
        }

        // ---- السجل ----
        val log = CopyService.logText()
        tvLogLast.text = if (log.isEmpty()) "لا توجد أحداث بعد" else log.substringBefore('\n')
        if (logBox.visibility == View.VISIBLE) {
            val t = log.ifEmpty { "لا توجد أحداث بعد" }
            if (tvLog.text.toString() != t) tvLog.text = t
        }
    }

    /** الوقت المتوقع للانتهاء بناءً على السرعة الفعلية أو المدة المحددة */
    private fun etaText(c: CopyConfig, remain: Long): String {
        if (remain <= 0) return if (CopyService.running) "قريباً" else "اكتمل"
        val sessionPosts = (Prefs.loadProgress(this)?.copied ?: 0) - CopyService.sessionStartCopied
        val elapsed = (System.currentTimeMillis() - CopyService.sessionStartMs) / 1000.0
        val perPost = if (CopyService.running && sessionPosts >= 3) elapsed / sessionPosts
                      else c.delaySec + if (c.ownerId != 0L) 2.0 else 1.0
        if (c.dailyLimit > 0) {
            val todayLeft = (c.dailyLimit - Prefs.todayCount(this)).coerceAtLeast(0)
            if (remain > todayLeft) {
                val days = ceil((remain - todayLeft).toDouble() / c.dailyLimit).toInt()
                return "نحو ${days + 1} يوم (حد يومي)"
            }
        }
        val sec = (remain * perPost).roundToLong()
        val at = clock(System.currentTimeMillis() + sec * 1000)
        return if (sec < 20 * 3600) "بعد ${formatDuration(sec)} · $at" else "بعد ${formatDuration(sec)}"
    }

    private fun fmtNum(n: Long) = String.format(Locale.US, "%,d", n)

    private fun formatDuration(sec: Long): String {
        val d = sec / 86400; val h = (sec % 86400) / 3600; val m = (sec % 3600) / 60
        return when {
            d > 0 -> "$d يوم ${h} س"
            h > 0 -> "$h س $m د"
            m > 0 -> "$m د"
            else -> "أقل من دقيقة"
        }
    }

    private fun trimNum(d: Double): String = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun openUrl(u: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { toast("لا يوجد تطبيق لفتح الرابط") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
