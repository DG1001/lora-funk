package de.lorafunk

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.text.InputFilter
import android.text.InputType
import android.view.*
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {
    private var service: LinkService? = null
    private var bound = false
    private var dictation: Dictation? = null
    private var recording = false
    private var listening = false
    private var targets = listOf(MeshProtocol.BROADCAST)

    private lateinit var status: TextView
    private lateinit var hint: TextView
    private lateinit var recipient: Spinner
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var partial: TextView
    private lateinit var talk: Button
    private lateinit var aloud: Switch
    private lateinit var review: Switch
    private lateinit var input: EditText
    private val clock = SimpleDateFormat("HH:mm", Locale.GERMANY)

    private val permissions = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_COARSE_LOCATION); add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun missing() = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    // ---- Lebenszyklus ----

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(buildUi())
        if (missing().isEmpty()) begin() else {
            val extra = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
            requestPermissions((missing() + extra).toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        if (missing().isEmpty()) begin()
        else status.text = "Mikrofon und Bluetooth müssen erlaubt sein (App-Einstellungen)"
    }

    private fun begin() {
        if (bound) return
        dictation = Dictation(this, prefs().getBoolean("vosk", false), ::refresh, ::nowListening,
            { partial.text = it }, ::finishTalk)
        val intent = Intent(this, LinkService::class.java)
        startForegroundService(intent)
        bound = bindService(intent, connection, BIND_AUTO_CREATE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as LinkService.LocalBinder).service.also {
                it.onChange = ::refresh
                it.visible = started
                aloud.isChecked = it.readAloud
            }
            refresh()
            if (!prefs().contains("device")) chooseBoard()
        }
        override fun onServiceDisconnected(name: ComponentName) { service = null }
    }

    private var started = false
    private fun prefs() = getSharedPreferences("app", MODE_PRIVATE)

    override fun onStart() {
        super.onStart()
        started = true
        service?.visible = true
        dictation?.check()
    }

    override fun onStop() {
        started = false
        service?.visible = false
        if (recording) release()
        super.onStop()
    }

    override fun onDestroy() {
        stopScan()
        dictation?.close()
        service?.let { it.setRecording(false); it.visible = false; it.onChange = null }
        if (bound) unbindService(connection)
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Board wählen").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, 3, 1, "")
        menu.add(0, 4, 2, "Sprachpaket laden")
        menu.add(0, 2, 3, "Beenden")
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val vosk = prefs().getBoolean("vosk", false)
        menu.findItem(3).title = if (vosk) "Zu Android-Erkennung wechseln" else "Zu Vosk-Erkennung wechseln"
        menu.findItem(4).isVisible = dictation?.canDownload == true
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> if (service != null) chooseBoard()
            3 -> if (!recording) {
                val vosk = !prefs().getBoolean("vosk", false)
                prefs().edit().putBoolean("vosk", vosk).apply()
                dictation?.prefer(vosk)
            }
            4 -> dictation?.download()
            2 -> { stopService(Intent(this, LinkService::class.java)); finishAndRemoveTask() }
        }
        return true
    }

    // ---- Oberfläche ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        status = TextView(this).apply { textSize = 16f; typeface = Typeface.DEFAULT_BOLD; text = "Starte …" }
        hint = TextView(this).apply { textSize = 14f; setTextColor(Color.rgb(160, 60, 20)); visibility = View.GONE }
        recipient = Spinner(this).apply { contentDescription = "Empfänger" }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(list) }
        partial = TextView(this).apply { textSize = 18f; minLines = 2; setPadding(0, dp(8), 0, dp(8)) }
        talk = Button(this).apply {
            textSize = 20f; isAllCaps = false; setTextColor(Color.WHITE)
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> press()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
                }
                true
            }
        }
        aloud = Switch(this).apply {
            text = "Vorlesen"; textSize = 16f; isChecked = true
            setOnCheckedChangeListener { _, on -> service?.let { if (it.readAloud != on) it.readAloud = on } }
        }
        review = Switch(this).apply {
            text = "Erst prüfen"; textSize = 16f; isChecked = prefs().getBoolean("review", false)
            setOnCheckedChangeListener { _, on -> prefs().edit().putBoolean("review", on).apply() }
        }
        val switches = LinearLayout(this).apply {
            addView(aloud, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(24) })
            addView(review, LinearLayout.LayoutParams(0, -1, 1f))
        }
        input = EditText(this).apply {
            hint = "Nachricht tippen"; textSize = 16f; maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(InputFilter.LengthFilter(2000))
        }
        val send = Button(this).apply { text = "Senden"; isAllCaps = false; setOnClickListener { sendTyped() } }
        val typed = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(input, LinearLayout.LayoutParams(0, -2, 1f)); addView(send, -2, -2)
        }
        val wide = LinearLayout.LayoutParams.MATCH_PARENT
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        root.addView(status, wide, wrap)
        root.addView(hint, wide, wrap)
        root.addView(recipient, wide, dp(48))
        root.addView(switches, wide, dp(48))
        root.addView(scroll, LinearLayout.LayoutParams(wide, 0, 1f))
        root.addView(partial, wide, wrap)
        root.addView(typed, wide, wrap)
        root.addView(talk, wide, dp(110))
        recipient.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                targets.getOrNull(pos)?.let { if (service?.target != it) service?.target = it }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        refresh()
        return root
    }

    private var shownNodes: List<Pair<Int, String>>? = null

    private fun refresh() {
        val s = service
        if (s != null) {
            status.text = s.statusText
            val nodes = s.nodes.toList()
            if (nodes != shownNodes) {
                shownNodes = nodes
                // Gespeicherten Empfänger behalten, auch wenn das Board ihn noch nicht gemeldet hat.
                val saved = s.target
                val known = if (saved == MeshProtocol.BROADCAST || saved in s.nodes) emptyList()
                    else listOf(saved to "!%08x".format(saved))
                val all = listOf(MeshProtocol.BROADCAST to "An alle") + (nodes + known).map { it.first to "An ${it.second}" }
                targets = all.map { it.first }
                recipient.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, all.map { it.second })
                recipient.setSelection(maxOf(0, targets.indexOf(saved)))
            }
            showMessages(s.messages)
        }
        val note = dictation?.note ?: s?.ttsProblem?.takeIf { s.readAloud }
        hint.text = note.orEmpty()
        hint.visibility = if (note == null) View.GONE else View.VISIBLE
        styleTalk()
    }

    private fun showMessages(messages: List<Message>) {
        list.removeAllViews()
        for (m in messages) list.addView(TextView(this).apply {
            val state = if (m.status.label.isEmpty()) "" else "  (${m.status.label})"
            text = "${clock.format(Date(m.time))}  ${m.who}$state\n${m.text}"
            textSize = 16f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (m.mine) Color.rgb(222, 239, 231) else Color.rgb(228, 234, 240))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(6)
                if (m.mine) leftMargin = dp(32) else rightMargin = dp(32)
            }
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun styleTalk() {
        val usable = dictation?.ready == true && service?.connected == true
        talk.text = when {
            recording && listening -> "Sprich jetzt …"
            recording -> "Moment …"
            usable -> "Halten und sprechen\n(${dictation?.engine})"
            else -> "Noch nicht bereit"
        }
        talk.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(if (recording && listening) Color.rgb(178, 40, 30) else if (usable) Color.rgb(31, 122, 92) else Color.GRAY)
        }
    }

    // ---- Sprechen ----

    private fun press() {
        if (recording || dictation?.ready != true || service?.connected != true) return
        partial.text = ""
        listening = false
        service?.setRecording(true)
        recording = dictation?.start() == true
        if (!recording) service?.setRecording(false)
        styleTalk()
    }

    private fun nowListening() {
        if (!listening) talk.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        listening = true
        // Vosk meldet sich schon während start(), dann ist recording noch nicht gesetzt.
        talk.post { styleTalk() }
    }

    private fun sendTyped() {
        val text = input.text.toString()
        if (text.isBlank()) return
        val s = service ?: return
        s.sendText(text)
        input.text.clear()
        partial.text = ""
    }

    private fun release() {
        if (!recording) return
        recording = false
        dictation?.stop()
        styleTalk()
    }

    private fun finishTalk(text: String) {
        recording = false
        service?.setRecording(false)
        if (text.isBlank()) partial.text = "Nichts verstanden, bitte nochmal"
        else if (review.isChecked) {
            // Anhängen, damit man in mehreren Anläufen diktieren kann.
            input.setText(listOf(input.text.toString().trim(), text).filter { it.isNotEmpty() }.joinToString(" "))
            input.setSelection(input.text.length)
            partial.text = "Text prüfen, dann „Senden“ tippen"
        } else { partial.text = ""; service?.sendText(text) }
        styleTalk()
    }

    // ---- Board auswählen ----

    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null

    private fun stopScan() {
        scanCallback?.let { cb -> runCatching { scanner?.stopScan(cb) } }
        scanCallback = null
    }

    private fun chooseBoard() {
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        if (adapter?.isEnabled != true) {
            Toast.makeText(this, "Bitte Bluetooth einschalten", Toast.LENGTH_LONG).show()
            return
        }
        stopScan()
        val found = ArrayList<BluetoothDevice>()
        val names = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        fun offer(d: BluetoothDevice, name: String?) {
            if (found.any { it.address == d.address }) return
            found += d
            names.add("${name ?: "Board"}\n${d.address}")
        }
        scanCallback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) =
                offer(result.device, result.scanRecord?.deviceName ?: result.device.name)
            override fun onScanFailed(code: Int) {
                Toast.makeText(this@MainActivity, "Suche fehlgeschlagen ($code)", Toast.LENGTH_LONG).show()
            }
        }
        scanner = adapter.bluetoothLeScanner
        scanner?.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(MeshBle.SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback
        )
        AlertDialog.Builder(this).setTitle("Board suchen …")
            .setAdapter(names) { _, i -> stopScan(); service?.select(found[i]) }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { stopScan() }
            .show()
    }
}
