package com.hamdy.voiceroom

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

// Room screen: code, join, mute, floating bubble, invite, chat and canned messages.
// The call itself lives in VoiceService so it survives leaving the app.
class MainActivity : AppCompatActivity(), VoiceTransport.Listener {

    private lateinit var status: TextView
    private lateinit var codeInput: EditText
    private lateinit var chatLog: TextView
    private lateinit var chatInput: EditText
    private lateinit var peopleLine: TextView
    private lateinit var modeLine: TextView
    private var relayUsed = 0
    private var relayCap = 90
    private var serviceStarted = false
    private var muted = false
    private var pttOn = false
    private var dataSaverOn = false
    private var lockedNow = false

    private val prefs by lazy { getSharedPreferences("voice_room", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        codeInput = EditText(this).apply {
            hint = "كود الروم"
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(6))
        }
        status = TextView(this).apply { text = "اكتب كود الروم وادخل" }
        val join = Button(this).apply { text = "ادخل الروم"; setOnClickListener { joinRoom() } }
        val mute = Button(this).apply { text = "كتم / فتح الميكروفون"; setOnClickListener { toggleMute() } }
        val bubbleButton = Button(this).apply { text = "الزرار العايم فوق اللعبة"; setOnClickListener { toggleOverlay() } }
        val invite = Button(this).apply { text = "ابعت دعوة"; setOnClickListener { shareInvite(null) } }
        val whatsapp = Button(this).apply { text = "دعوة على واتساب"; setOnClickListener { shareInvite("com.whatsapp") } }
        val leave = Button(this).apply { text = "خروج"; setOnClickListener { leaveRoom() } }
        val talk = Button(this).apply {
            text = "اتكلم (اضغط واستمر)"
            setOnTouchListener { v, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> VoiceService.instance?.pushToTalkDown()
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> VoiceService.instance?.pushToTalkUp()
                }
                v.performClick()
            }
        }
        val pttButton = Button(this).apply { text = "وضع الضغط للتحدث"; setOnClickListener { togglePtt() } }
        val dataButton = Button(this).apply { text = "وضع توفير البيانات"; setOnClickListener { toggleDataSaver() } }
        val micTest = Button(this).apply { text = "اختبار الميكروفون"; setOnClickListener { showMicTest() } }
        val lockButton = Button(this).apply { text = "قفل / فتح الروم (صاحب الروم)"; setOnClickListener { toggleLock() } }
        val speakerButton = Button(this).apply { text = "الصوت: السماعة"; setOnClickListener { setRoute("speaker") } }
        val earpieceButton = Button(this).apply { text = "الصوت: ودن التليفون"; setOnClickListener { setRoute("earpiece") } }
        val bluetoothButton = Button(this).apply { text = "الصوت: بلوتوث"; setOnClickListener { setRoute("bluetooth") } }
        val audioNote = TextView(this).apply {
            textSize = 12f
            text = "ملاحظة: التطبيق بيشتغل في وضع المكالمة عشان مانع الصدى يشتغل، فممكن صوت اللعبة يتغير. " +
                "اختار مسار الصوت من الأزرار اللي فوق. مانع الصدى بيبقى أضعف لو رجعت لوضع الميديا."
        }
        peopleLine = TextView(this).apply { textSize = 13f; text = "لعبت مع: —" }
        modeLine = TextView(this).apply {
            textSize = 15f
            text = "⏳ بجرب اتصال مباشر بين الجهازين..."
        }

        chatLog = TextView(this).apply {
            textSize = 14f
            setPadding(16, 16, 16, 16)
            text = "الشات:\n"
        }
        val chatScroll = ScrollView(this).apply {
            addView(chatLog)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (200 * resources.displayMetrics.density).toInt(),
            )
        }
        chatInput = EditText(this).apply { hint = "اكتب رسالة" }
        val send = Button(this).apply { text = "ابعت"; setOnClickListener { sendChat() } }

        root.addView(codeInput)
        root.addView(join)
        root.addView(mute)
        root.addView(bubbleButton)
        root.addView(invite)
        root.addView(whatsapp)
        root.addView(leave)
        root.addView(talk)
        root.addView(pttButton)
        root.addView(dataButton)
        root.addView(micTest)
        root.addView(lockButton)
        root.addView(speakerButton)
        root.addView(earpieceButton)
        root.addView(bluetoothButton)
        root.addView(audioNote)
        root.addView(status)
        root.addView(modeLine)
        root.addView(peopleLine)
        root.addView(chatScroll)
        root.addView(chatInput)
        root.addView(send)

        val canned = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("استنى شوية", "دقيقة وأكون معاك", "جاهز", "ادخل الروم").forEach { text ->
            canned.addView(Button(this).apply {
                this.text = text
                textSize = 11f
                setOnClickListener { pushCanned(text) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(canned)

        setContentView(ScrollView(this).apply { addView(root) })

        val last = prefs.getString("last_code", null)
        if (!last.isNullOrEmpty()) codeInput.setText(last)
        updatePeople()

        askPermissions()
        requestGameFriendlyAudioFocus()
        showEmuiGuidanceOnce()
        // Only on a cold start: a rotation must not rejoin and cut the audio.
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        VoiceService.uiListener = this
        serviceStarted = VoiceService.instance != null
        if (serviceStarted) muted = VoiceService.instance?.muted ?: false
    }

    // --- invite links -------------------------------------------------------------

    /** /r/CODE link opened from WhatsApp or a browser: prefill and join straight away. */
    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        val host = Uri.parse(BuildConfig.INVITE_BASE).host ?: return
        if (data.host != host) return
        val segments = data.pathSegments
        val code = when {
            segments.size >= 2 && segments[0] == "r" -> segments[1]
            else -> segments.lastOrNull()
        } ?: return
        if (!code.matches(Regex("[A-Za-z0-9]{4,6}"))) return
        codeInput.setText(code.uppercase())
        joinRoom()
    }

    private fun inviteLink(code: String): String = "${BuildConfig.INVITE_BASE}/r/$code"

    private fun shareInvite(packageName: String?) {
        val code = currentCode() ?: run {
            status.text = "اكتب كود الروم الأول"
            return
        }
        val text = "تعالى نلعب مع بعض في روم صوتي.\nكود الروم: $code\nرابط الدخول: ${inviteLink(code)}"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        if (packageName != null) send.setPackage(packageName)
        try {
            startActivity(Intent.createChooser(send, "ابعت الدعوة"))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "مفيش تطبيق يبعت عليه", Toast.LENGTH_SHORT).show()
        }
    }

    // --- permissions and audio ----------------------------------------------------

    private fun askPermissions() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
        }
    }

    // USAGE_MEDIA + MAY_DUCK so the game keeps playing and only dips while friends talk.
    // Never USAGE_VOICE_COMMUNICATION: that would send the game's audio to the call path.
    private fun requestGameFriendlyAudioFocus() {
        // No MODE_NORMAL here: LiveKit switches AudioManager.mode to MODE_IN_COMMUNICATION on
        // join so echo cancellation works. Fighting it causes echo, so the route is chosen
        // with the speaker/earpiece/Bluetooth buttons instead.
        val am = getSystemService(AudioManager::class.java)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(false)
            .build()
        am.requestAudioFocus(request)
    }

    /** EMUI kills background audio unless the app is allowed to run in the background. */
    private fun showEmuiGuidanceOnce() {
        if (prefs.getBoolean("emui_shown", false)) return
        prefs.edit().putBoolean("emui_shown", true).apply()
        AlertDialog.Builder(this)
            .setTitle("خطوة مهمة قبل ما تلعب")
            .setMessage(
                "عشان الصوت يفضل شغال وانت في اللعبة، الإيموي بيقفل التطبيقات اللي في الخلفية. اعمل الخطوات دي:\n\n" +
                    "١) الإعدادات ← البطارية ← تشغيل التطبيقات ← روم صوتي ← إدارة يدوية\n" +
                    "وشغّل الثلاثة: التشغيل التلقائي، التشغيل الثانوي، التشغيل في الخلفية.\n\n" +
                    "٢) الإعدادات ← التطبيقات ← روم صوتي ← البطارية ← اختار غير مقيد (Unrestricted).\n\n" +
                    "٣) قفل التطبيق في شاشة التطبيقات الأخيرة (اسحب لتحت على أيقونة القفل)."
            )
            .setPositiveButton("إعدادات التطبيق") { _, _ -> openAppSettings() }
            .setNeutralButton("تحسين البطارية") { _, _ ->
                runCatching {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
            .setNegativeButton("بعدين", null)
            .show()
    }

    /** Speaker / earpiece / Bluetooth. The SDK owns the audio mode; this only picks the route. */
    private fun setRoute(route: String) {
        val am = getSystemService(AudioManager::class.java)
        when (route) {
            "speaker" -> {
                runCatching { am.stopBluetoothSco() }
                am.isBluetoothScoOn = false
                am.isSpeakerphoneOn = true
                status.text = "الصوت على السماعة"
            }
            "earpiece" -> {
                runCatching { am.stopBluetoothSco() }
                am.isBluetoothScoOn = false
                am.isSpeakerphoneOn = false
                status.text = "الصوت على ودن التليفون"
            }
            "bluetooth" -> {
                runCatching { am.startBluetoothSco() }
                am.isBluetoothScoOn = true
                status.text = "بحاول أوصل على البلوتوث (لازم تكون متوصل أول)"
            }
        }
    }

    private fun openAppSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName"),
            )
        )
    }

    // --- room ---------------------------------------------------------------------

    private fun currentCode(): String? {
        val code = codeInput.text.toString().trim().uppercase()
        return if (code.matches(Regex("[A-Z0-9]{4,6}"))) code else null
    }

    private fun startVoiceService(action: String) {
        val intent = Intent(this, VoiceService::class.java).setAction(action)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        serviceStarted = true
    }

    private fun joinRoom() {
        val code = currentCode() ?: run {
            status.text = "الكود 4 لـ6 حروف وأرقام"
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            status.text = "لازم إذن الميكروفون الأول"
            askPermissions()
            return
        }
        prefs.edit().putString("last_code", code).apply()
        val intent = Intent(this, VoiceService::class.java)
            .setAction(VoiceService.ACTION_JOIN)
            .putExtra(VoiceService.EXTRA_CODE, code)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        serviceStarted = true
        status.text = "بدخل روم $code..."
    }

    private fun toggleMute() {
        val service = VoiceService.instance
        if (service == null) {
            status.text = "ادخل روم الأول"
            return
        }
        muted = service.toggleMute()
        status.text = if (muted) "الميكروفون مقفول" else "الميكروفون مفتوح"
    }

    private fun toggleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("الزرار العايم")
                .setMessage(
                    "الزرار العايم بيفضل فوق اللعبة، بيه تكتم وتفتح الميكروفون من غير ما تخرج من اللعبة.\n\n" +
                        "محتاج إذن \"الظهور فوق التطبيقات التانية\"."
                )
                .setPositiveButton("افتح الإذن") { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName"),
                        )
                    )
                }
                .setNegativeButton("إلغاء", null)
                .show()
            return
        }
        val service = VoiceService.instance
        if (service == null) {
            status.text = "ادخل روم الأول"
            return
        }
        if (service.overlayVisible()) {
            startVoiceService(VoiceService.ACTION_HIDE_OVERLAY)
            status.text = "الزرار العايم اتقفل"
        } else {
            startVoiceService(VoiceService.ACTION_SHOW_OVERLAY)
            status.text = "الزرار العايم ظهر"
        }
    }

    private fun leaveRoom() {
        if (serviceStarted) {
            // Do not stopService right after startForegroundService: on Android 8+ that can
            // kill the service before it reaches startForeground and crash. The service
            // leaves the room and stops itself.
            val intent = Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_LEAVE)
            startService(intent)
            serviceStarted = false
        }
        status.text = "خرجت من الروم"
    }

    // --- push to talk, low data, lock ----------------------------------------------

    private fun togglePtt() {
        pttOn = !pttOn
        VoiceService.instance?.setPushToTalk(pttOn)
        status.text = if (pttOn) "الضغط للتحدث شغال: المايك يفتح وانت ضاغط" else "المايك رجع عادي"
    }

    private fun toggleDataSaver() {
        dataSaverOn = !dataSaverOn
        VoiceService.instance?.setDataSaver(dataSaverOn)
        status.text = if (dataSaverOn) "توفير البيانات شغال: الصوت بيتبعت وقت الضغط بس" else "توفير البيانات اتقفل"
    }

    private fun toggleLock() {
        val service = VoiceService.instance ?: run { status.text = "ادخل روم الأول"; return }
        lockedNow = !lockedNow
        service.setRoomLock(lockedNow)
        status.text = if (lockedNow) "الروم اتقفلت" else "الروم اتفتحت"
    }

    // --- microphone test -----------------------------------------------------------

    private fun showMicTest() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            askPermissions()
            return
        }
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val label = TextView(this).apply { text = "اتكلم بصوت عادي وشوف المؤشر بيتحرك" }
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
            addView(label)
            addView(bar)
        }
        var running = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("اختبار الميكروفون")
            .setView(holder)
            .setNegativeButton("قفل") { _, _ -> running = false }
            .create()
        dialog.setOnDismissListener { running = false }
        dialog.show()
        Thread {
            var recorder: android.media.AudioRecord? = null
            try {
                val rate = 16000
                val min = android.media.AudioRecord.getMinBufferSize(
                    rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT,
                )
                recorder = android.media.AudioRecord(
                    android.media.MediaRecorder.AudioSource.MIC,
                    rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT,
                    min.coerceAtLeast(2048),
                )
                recorder.startRecording()
                val buffer = ShortArray(1024)
                while (running) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read <= 0) continue
                    var sum = 0.0
                    for (i in 0 until read) {
                        val v = buffer[i].toDouble()
                        sum += v * v
                    }
                    val rms = kotlin.math.sqrt(sum / read)
                    val level = ((rms / 8000.0) * 100).toInt().coerceIn(0, 100)
                    runOnUiThread { bar.progress = level }
                }
            } catch (e: Exception) {
                runOnUiThread { label.text = "الميكروفون مش متاح: ${e.message}" }
            } finally {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
            }
        }.start()
    }

    // --- people played with ---------------------------------------------------------

    private fun recordPeer(id: String) {
        val raw = prefs.getString("people", "{}") ?: "{}"
        val json = runCatching { org.json.JSONObject(raw) }.getOrElse { org.json.JSONObject() }
        json.put(id, json.optInt(id, 0) + 1)
        prefs.edit().putString("people", json.toString()).apply()
        updatePeople()
    }

    private fun updatePeople() {
        val raw = prefs.getString("people", "{}") ?: "{}"
        val json = runCatching { org.json.JSONObject(raw) }.getOrElse { org.json.JSONObject() }
        val entries = mutableListOf<Pair<String, Int>>()
        for (key in json.keys()) entries.add(key to json.optInt(key, 0))
        entries.sortByDescending { it.second }
        peopleLine.text = if (entries.isEmpty()) {
            "لعبت مع: —"
        } else {
            "لعبت مع: " + entries.take(6).joinToString(" · ") { "${it.first} (${it.second})" }
        }
    }

    // --- chat ---------------------------------------------------------------------

    private fun sendChat() {
        val text = chatInput.text.toString()
        if (text.isBlank()) return
        val service = VoiceService.instance
        if (service == null) {
            status.text = "ادخل روم الأول"
            return
        }
        service.sendChat(text)
        appendChat("أنا", text)
        chatInput.setText("")
    }

    private fun pushCanned(text: String) {
        val service = VoiceService.instance
        if (service == null) {
            status.text = "ادخل روم الأول"
            return
        }
        service.sendChat(text)
        appendChat("أنا", text)
        if (text.contains("استنى") || text.contains("دقيقة")) {
            Toast.makeText(this, "اتبعت: $text", Toast.LENGTH_SHORT).show()
        }
    }

    private fun appendChat(from: String, text: String) {
        runOnUiThread { chatLog.append("$from: $text\n") }
    }

    // --- transport callbacks -------------------------------------------------------

    override fun onStatus(text: String) {
        runOnUiThread { status.text = text }
    }

    override fun onPeerJoined(id: String) {
        runOnUiThread {
            status.text = "صاحبك دخل الروم"
            recordPeer(id)
        }
    }

    override fun onMode(mode: String) {
        runOnUiThread {
            modeLine.text = when (mode) {
                "connecting" -> "⏳ بجرب اتصال مباشر بين الجهازين..."
                "direct" -> "🟢 مباشر بين الجهازين — مش بياخد من رصيد السيرفر"
                "relay" -> "🟠 عن طريق السيرفر — استهلكت $relayUsed من $relayCap دقيقة النهاردة"
                "blocked" -> "🔴 الروم اتقفلت: الاتصال المباشر فشل ورصيد السيرفر خلص"
                else -> "—"
            }
        }
    }

    override fun onRelayMinutes(used: Int, cap: Int) {
        relayUsed = used
        relayCap = cap
        runOnUiThread {
            if (modeLine.text.startsWith("🟠")) {
                modeLine.text = "🟠 عن طريق السيرفر — استهلكت $used من $cap دقيقة النهاردة"
            }
        }
    }

    override fun onLockChanged(locked: Boolean, by: String) {
        lockedNow = locked
        runOnUiThread {
            status.text = if (locked) "الروم مقفولة ($by)" else "الروم مفتوحة"
        }
    }

    override fun onPeerLeft(id: String) {
        runOnUiThread { status.text = "صاحبك خرج" }
    }

    override fun onSpeaking(ids: List<String>) {
        // The bubble paints this itself; the screen only needs the count.
        if (ids.isEmpty()) return
    }

    override fun onChatMessage(from: String, text: String) {
        appendChat(from, text)
    }

    override fun onDestroy() {
        if (VoiceService.uiListener === this) VoiceService.uiListener = null
        super.onDestroy()
    }
}
