@file:Suppress("DEPRECATION")

package de.lorafunk

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.content.*
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import kotlin.random.Random

enum class Status(val label: String) {
    WAITING("wartet"), SENT("gesendet"), HEARD("empfangen"), DELIVERED("zugestellt"), FAILED("nicht zugestellt"), UNKNOWN("Zustellung unklar"), RECEIVED("")
}

class Message(val who: String, val text: String, val mine: Boolean, var status: Status) {
    val time = System.currentTimeMillis()
    val open = HashSet<Int>() // Paket-IDs ohne Bestätigung
}

/** Hält die Verbindung zum Board und liest Nachrichten vor, auch bei ausgeschaltetem Bildschirm. */
@SuppressLint("MissingPermission")
class LinkService : Service(), MeshBle.Listener {
    inner class LocalBinder : Binder() { val service get() = this@LinkService }

    companion object {
        private const val TAG = "LinkService"
        private const val CHANNEL = "link"
        private const val CHANNEL_TEXT = "text"
        private const val SEND_GAP_MS = 2_500L // Firmware lehnt Texte in kürzerem Abstand als 2 s ab
        private const val MAX_MESSAGES = 200
    }

    private class Part(val id: Int, val to: Int, val text: String, val message: Message)

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private lateinit var ble: MeshBle
    private var device: BluetoothDevice? = null
    private var stopped = false
    private var retry = 0
    private var nonce = 0
    private var configured = false
    private var myNode = 0

    var onChange: (() -> Unit)? = null
    var statusText = "Kein Board gewählt"; private set
    val connected get() = configured
    val messages = ArrayList<Message>()
    val nodes = LinkedHashMap<Int, String>()
    var target: Int
        get() = prefs.getInt("target", MeshProtocol.BROADCAST)
        set(v) { prefs.edit().putInt("target", v).apply() }

    // ---- Lebenszyklus ----

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onCreate() {
        super.onCreate()
        ble = MeshBle(this, handler, this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Funkverbindung", NotificationManager.IMPORTANCE_LOW)
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_TEXT, "Nachrichten (lautlos)", NotificationManager.IMPORTANCE_LOW)
        )
        registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        initTts()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, notification())
        if (device == null) prefs.getString("device", null)?.let { address ->
            adapter()?.let { select(it.getRemoteDevice(address)) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver(bondReceiver)
        ble.release()
        tts?.shutdown()
        audio.abandonAudioFocusRequest(focus)
        super.onDestroy()
    }

    private fun adapter() = getSystemService(BluetoothManager::class.java).adapter

    private fun notification(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .setContentTitle(getString(R.string.app_name)).setContentText(statusText).setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        ).build()

    private fun status(text: String) {
        if (text != statusText) {
            statusText = text
            getSystemService(NotificationManager::class.java).notify(1, notification())
        }
        onChange?.invoke()
    }

    // ---- Verbindung ----

    fun select(newDevice: BluetoothDevice) {
        handler.removeCallbacks(reconnect); handler.removeCallbacks(keepAlive); handler.removeCallbacks(configPoll)
        ble.release()
        if (device?.address != newDevice.address) nodes.clear()
        device = newDevice
        prefs.edit().putString("device", newDevice.address).apply()
        configured = false
        retry = 0
        open()
    }

    private val reconnect = Runnable { open() }

    private fun open() {
        val d = device ?: return
        if (stopped) return
        if (adapter()?.isEnabled != true) {
            status("Bluetooth ist aus")
            handler.postDelayed(reconnect, 5_000)
            return
        }
        when (d.bondState) {
            BluetoothDevice.BOND_BONDED -> { status("Verbinde mit ${d.name ?: d.address} …"); ble.connect(d) }
            BluetoothDevice.BOND_BONDING -> status("Kopplung läuft, PIN steht auf dem OLED")
            else -> {
                status("Kopplung läuft, PIN steht auf dem OLED")
                if (!d.createBond()) status("Kopplung nicht möglich, Board neu wählen")
            }
        }
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val d = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            if (d.address != device?.address) return
            val now = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0)
            val before = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, 0)
            if (now == BluetoothDevice.BOND_BONDED) handler.postDelayed(reconnect, 500)
            else if (now == BluetoothDevice.BOND_NONE && before == BluetoothDevice.BOND_BONDING)
                status("Kopplung fehlgeschlagen, Board neu wählen")
        }
    }

    override fun onReady() {
        status("Lade Daten vom Board …")
        nonce = Random.nextInt(1, Int.MAX_VALUE)
        ble.send(MeshProtocol.wantConfig(nonce))
        handler.postDelayed(configPoll, 2_000)
    }

    private val configPoll = object : Runnable {
        override fun run() { if (!configured) { ble.poll(); handler.postDelayed(this, 2_000) } }
    }

    private val keepAlive = object : Runnable {
        override fun run() { ble.send(MeshProtocol.heartbeat()); handler.postDelayed(this, 60_000) }
    }

    override fun onDisconnected(reason: String) {
        configured = false
        handler.removeCallbacks(keepAlive); handler.removeCallbacks(configPoll); handler.removeCallbacks(sender)
        if (stopped) return
        // Ob das Board den Text noch bekommen hat, ist offen. Eine spätere Bestätigung korrigiert das.
        for (p in pending.values) if (p.message.status == Status.SENT) p.message.status = Status.UNKNOWN
        status("$reason, neuer Versuch …")
        retry++
        handler.removeCallbacks(reconnect)
        handler.postDelayed(reconnect, minOf(2_000L * retry, 15_000L))
    }

    override fun onPacket(data: ByteArray) {
        val packet = try { MeshProtocol.parse(data) } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Defektes Paket", e); return
        }
        when (packet) {
            is FromRadio.MyInfo -> myNode = packet.nodeNum
            is FromRadio.Node -> {
                if (packet.nodeNum != myNode) {
                    nodes[packet.nodeNum] = packet.name ?: nodes[packet.nodeNum] ?: "!%08x".format(packet.nodeNum)
                    if (configured) onChange?.invoke()
                }
            }
            is FromRadio.ConfigComplete -> if (packet.nonce == nonce) {
                configured = true
                retry = 0
                nodes.remove(myNode)
                status("Verbunden mit ${device?.name ?: device?.address}")
                handler.postDelayed(keepAlive, 60_000)
                scheduleSend()
            }
            is FromRadio.Text -> if (packet.from != myNode && packet.text.isNotBlank()) {
                val who = nodes[packet.from] ?: "!%08x".format(packet.from)
                add(Message(who, packet.text, false, Status.RECEIVED))
                if (readAloud) speak(packet.text) else if (!visible) showSilently(who, packet.text)
            }
            is FromRadio.Ack -> acknowledge(packet)
            FromRadio.Rebooted -> onReady()
            FromRadio.Other -> {}
        }
    }

    // ---- Senden ----

    private val outbox = ArrayDeque<Part>()
    private val pending = HashMap<Int, Part>()
    private var lastSend = 0L

    fun sendText(text: String) {
        val parts = MeshProtocol.split(text)
        if (parts.isEmpty()) return
        val to = target
        val message = Message(if (to == MeshProtocol.BROADCAST) "Ich an alle" else "Ich an ${nodes[to] ?: "!%08x".format(to)}",
            parts.joinToString(" "), true, Status.WAITING)
        for (p in parts) {
            val part = Part(Random.nextInt(1, Int.MAX_VALUE), to, p, message)
            message.open += part.id
            outbox.addLast(part)
        }
        add(message)
        scheduleSend()
    }

    private fun scheduleSend() {
        handler.removeCallbacks(sender)
        if (configured && outbox.isNotEmpty())
            handler.postDelayed(sender, maxOf(0L, lastSend + SEND_GAP_MS - SystemClock.elapsedRealtime()))
    }

    private val sender = Runnable {
        val part = outbox.removeFirstOrNull() ?: return@Runnable
        lastSend = SystemClock.elapsedRealtime()
        pending[part.id] = part
        ble.send(MeshProtocol.textPacket(part.id, part.to, part.text))
        if (outbox.none { it.message === part.message } && part.message.status == Status.WAITING)
            part.message.status = Status.SENT
        onChange?.invoke()
        scheduleSend()
    }

    private fun acknowledge(ack: FromRadio.Ack) {
        val part = pending.remove(ack.requestId) ?: return
        val m = part.message
        if (ack.error != 0) m.status = Status.FAILED
        else {
            m.open -= part.id
            // Nur eine Bestätigung vom Ziel selbst heißt sicher zugestellt.
            if (m.open.isEmpty() && m.status != Status.FAILED)
                m.status = if (ack.from == part.to) Status.DELIVERED else Status.HEARD
        }
        onChange?.invoke()
    }

    private fun add(m: Message) {
        messages += m
        if (messages.size > MAX_MESSAGES) messages.removeAt(0)
        onChange?.invoke()
    }

    // ---- Vorlesen ----

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recording = false
    private val unspoken = LinkedHashMap<String, String>()
    private var utterance = 0
    var ttsProblem: String? = null; private set
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes).build()

    private fun initTts() {
        tts = TextToSpeech(this) { result -> handler.post { setupTts(result) } }
    }

    private fun setupTts(result: Int) {
        val t = tts ?: return
        if (result != TextToSpeech.SUCCESS || t.setLanguage(Locale.GERMANY) < TextToSpeech.LANG_AVAILABLE) {
            ttsProblem = "Deutsche Stimme fehlt: Einstellungen > Text-in-Sprache"
            onChange?.invoke()
            return
        }
        // Nur Stimmen verwenden, die ohne Internet funktionieren.
        if (t.voice?.isNetworkConnectionRequired == true) {
            val offline = t.voices?.firstOrNull {
                it.locale.language == "de" && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
            }
            if (offline != null) t.voice = offline else ttsProblem = "Deutsche Offline-Stimme bitte herunterladen"
        }
        t.setAudioAttributes(attributes)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { handler.post { spoken(id) } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) { handler.post { spoken(id) } }
        })
        ttsReady = true
        flushSpeech()
        onChange?.invoke()
    }

    /** Aus = reine Textausgabe: laufendes Vorlesen stoppen und nichts nachholen. */
    var readAloud: Boolean
        get() = prefs.getBoolean("readAloud", true)
        set(on) {
            prefs.edit().putBoolean("readAloud", on).apply()
            if (!on) { unspoken.clear(); tts?.stop(); audio.abandonAudioFocusRequest(focus) }
            onChange?.invoke()
        }

    /** Ist die App gerade sichtbar? Dann braucht es keine Benachrichtigung. */
    var visible = false
        set(v) { field = v; if (v) getSystemService(NotificationManager::class.java).cancel(2) }

    private fun showSilently(who: String, text: String) {
        val n = Notification.Builder(this, CHANNEL_TEXT)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(who).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            ).build()
        getSystemService(NotificationManager::class.java).notify(2, n)
    }

    private fun spoken(id: String) {
        unspoken.remove(id)
        if (unspoken.isEmpty()) audio.abandonAudioFocusRequest(focus)
    }

    private fun speak(text: String) {
        val id = "u${utterance++}"
        unspoken[id] = text
        if (ttsReady && !recording) say(id, text)
    }

    private fun say(id: String, text: String) {
        audio.requestAudioFocus(focus)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, id)
    }

    private fun flushSpeech() { for ((id, text) in unspoken) say(id, text) }

    /** Während der Aufnahme nicht vorlesen, sonst hört das Mikrofon mit. Danach wird nachgeholt. */
    fun setRecording(active: Boolean) {
        if (recording == active) return
        recording = active
        if (active) { tts?.stop(); audio.abandonAudioFocusRequest(focus) }
        else if (ttsReady) flushSpeech()
    }
}
