package com.example.updatedpulsarapp

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var service: BikeBluetoothService? = null
    private var bound = false
    private var pendingAction: String? = null

    private lateinit var statusText: TextView
    private lateinit var statusDot: View
    private lateinit var inputText: EditText
    private lateinit var charCountText: TextView
    private lateinit var connectButton: Button
    private lateinit var sendButton: Button
    private lateinit var stopButton: Button
    private lateinit var selectDeviceButton: Button
    private lateinit var selectedDeviceText: TextView

    private lateinit var toggleLogMenuButton: Button
    private lateinit var logMenuPanel: LinearLayout
    private lateinit var logText: TextView
    private lateinit var logScrollView: ScrollView

    private var uiReady = false
    private val logBuilder = StringBuilder()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val colorBgCream = Color.parseColor("#FAF7F2")
    private val colorCardPaper = Color.parseColor("#F3EFE6")
    private val colorCardBorder = Color.parseColor("#D6CFC2")
    private val colorInk = Color.parseColor("#2C3034")
    private val colorInkMuted = Color.parseColor("#5E646B")

    private val colorSageFill = Color.parseColor("#DCE8DF")
    private val colorSageEdge = Color.parseColor("#B5C7BA")
    private val colorClayFill = Color.parseColor("#EBD0C5")
    private val colorClayEdge = Color.parseColor("#CAA597")
    private val colorCreamFill = Color.parseColor("#F5F1E8")
    private val colorCreamEdge = Color.parseColor("#CEC7B7")
    private val colorDisabledFill = Color.parseColor("#EAE6DD")
    private val colorDisabledEdge = Color.parseColor("#CFC9BC")

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!uiReady) return
            val msg = intent?.getStringExtra(BikeBluetoothService.EXTRA_STATUS) ?: return
            updateStatusUi(msg, service?.isCurrentlyConnected() == true)
            appendLog("ACTIVITY", msg)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun popButton(view: View) {
        val scaleDownX = PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 0.92f, 1f)
        val scaleDownY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.92f, 1f)
        ObjectAnimator.ofPropertyValuesHolder(view, scaleDownX, scaleDownY).apply {
            duration = 220L
            interpolator = OvershootInterpolator(2.5f)
            start()
        }
    }

    private fun createPaperButtonDrawable(fillColor: Int, edgeColor: Int): StateListDrawable {
        fun buildLayer(pressed: Boolean, enabled: Boolean): LayerDrawable {
            val fill = if (!enabled) colorDisabledFill else fillColor
            val edge = if (!enabled) colorDisabledEdge else edgeColor
            val border = if (!enabled) Color.parseColor("#9E9A91") else colorInk

            val bottomShadow = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(edge)
            }
            val topSheet = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(fill)
                setStroke(dp(1), border)
            }
            val paperGrainStitch = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(7).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), Color.argb(35, 44, 48, 52), dp(2).toFloat(), dp(5).toFloat())
            }

            return LayerDrawable(arrayOf(bottomShadow, topSheet, paperGrainStitch)).apply {
                if (pressed) {
                    setLayerInset(0, 0, dp(3), 0, 0)
                    setLayerInset(1, 0, dp(2), 0, dp(1))
                    setLayerInset(2, dp(5), dp(7), dp(5), dp(6))
                } else {
                    setLayerInset(0, 0, dp(3), 0, 0)
                    setLayerInset(1, 0, 0, 0, dp(3))
                    setLayerInset(2, dp(5), dp(5), dp(5), dp(8))
                }
            }
        }

        return StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), buildLayer(pressed = false, enabled = false))
            addState(intArrayOf(android.R.attr.state_pressed), buildLayer(pressed = true, enabled = true))
            addState(intArrayOf(), buildLayer(pressed = false, enabled = true))
        }
    }

    private fun createPaperCardDrawable(bgColor: Int = colorCardPaper, borderColor: Int = colorCardBorder): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(bgColor)
            setStroke(dp(1), borderColor)
        }
    }

    private fun stylePaperButton(btn: Button, label: String, fillColor: Int, edgeColor: Int) {
        btn.text = label
        btn.isAllCaps = false
        btn.setTextColor(colorInk)
        btn.textSize = 14f
        btn.typeface = Typeface.DEFAULT_BOLD
        btn.background = createPaperButtonDrawable(fillColor, edgeColor)
        btn.setPadding(dp(12), dp(10), dp(12), dp(12))
    }

    private fun updateStatusUi(message: String, connected: Boolean) {
        statusText.text = message
        sendButton.isEnabled = connected
        stopButton.isEnabled = connected && (service?.isDisplayingText() == true)

        val busy = connected || service?.isReconnecting() == true
        if (busy) {
            stylePaperButton(connectButton, "Disconnect", colorClayFill, colorClayEdge)
        } else {
            stylePaperButton(connectButton, "Connect", colorSageFill, colorSageEdge)
        }

        val dotColor = if (connected) Color.parseColor("#5B9A72") else Color.parseColor("#9A958C")
        (statusDot.background as? GradientDrawable)?.setColor(dotColor)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val localBinder = binder as BikeBluetoothService.LocalBinder
            service = localBinder.getService()
            bound = true
            appendLog("ACTIVITY", "Bluetooth service bound.")
            syncStatusFromService()
            when (pendingAction) {
                "connect" -> service?.connect()
                "picker" -> showDevicePicker()
            }
            pendingAction = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            appendLog("ACTIVITY", "Bluetooth service disconnected.")
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val allGranted = hasAllBtPermissions()
        appendLog("ACTIVITY", "Bluetooth permissions granted=$allGranted")
        if (allGranted) {
            if (bound) {
                when (pendingAction) {
                    "connect" -> service?.connect()
                    "picker" -> showDevicePicker()
                }
                pendingAction = null
            } else {
                startAndBindService()
            }
        } else {
            statusText.text = "Bluetooth permissions are required."
            appendLog("WARNING", "Permissions denied by user.")
            pendingAction = null
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = colorBgCream
        window.navigationBarColor = colorBgCream
        installGlobalCrashLogger()
        try {
            buildUiProgrammatically()
            loadPreviousCrashReportIfAny()
        } catch (t: Throwable) {
            recordCrash(t)
        }
    }

    private fun installGlobalCrashLogger() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            val prefs = getSharedPreferences("pulsar_crash_logs", Context.MODE_PRIVATE)
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            prefs.edit().putString("last_crash", "[$stamp] CRASH on ${thread.name}:\n$sw").apply()
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun loadPreviousCrashReportIfAny() {
        val prefs = getSharedPreferences("pulsar_crash_logs", Context.MODE_PRIVATE)
        val savedCrash = prefs.getString("last_crash", null)
        if (!savedCrash.isNullOrEmpty()) {
            appendLog("CRASH", "Recovered previous crash:\n$savedCrash")
            prefs.edit().remove("last_crash").apply()
            logMenuPanel.visibility = View.VISIBLE
            toggleLogMenuButton.text = "Hide Log"
        }
    }

    private fun buildUiProgrammatically() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colorBgCream)
            setPadding(dp(18), dp(22), dp(18), dp(18))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val titleView = TextView(this).apply {
            text = "Pulsar Cluster"
            setTextColor(colorInk)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        toggleLogMenuButton = Button(this).apply {
            stylePaperButton(this, "Activity & Crash Log", colorCreamFill, colorCreamEdge)
            textSize = 12f
        }
        topBar.addView(titleView)
        topBar.addView(toggleLogMenuButton)
        root.addView(topBar)

        val connectionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = createPaperCardDrawable()
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#9A958C"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(10) }
        }
        statusText = TextView(this).apply {
            text = "Not connected"
            setTextColor(colorInk)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusRow.addView(statusDot)
        statusRow.addView(statusText)

        selectedDeviceText = TextView(this).apply {
            text = "Bike: Auto-detect Pulsar"
            setTextColor(colorInkMuted)
            textSize = 13f
            setPadding(0, 0, 0, dp(12))
        }

        val connButtonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        selectDeviceButton = Button(this).apply {
            stylePaperButton(this, "Select Bike", colorCreamFill, colorCreamEdge)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(10) }
        }
        connectButton = Button(this).apply {
            stylePaperButton(this, "Connect", colorSageFill, colorSageEdge)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        connButtonRow.addView(selectDeviceButton)
        connButtonRow.addView(connectButton)

        connectionCard.addView(statusRow)
        connectionCard.addView(selectedDeviceText)
        connectionCard.addView(connButtonRow)
        root.addView(connectionCard)

        val messageCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = createPaperCardDrawable()
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

        val inputHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        val inputLabel = TextView(this).apply {
            text = "Cluster Display Text"
            setTextColor(colorInk)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        charCountText = TextView(this).apply {
            text = "0/30"
            setTextColor(colorInkMuted)
            textSize = 12f
        }
        inputHeaderRow.addView(inputLabel)
        inputHeaderRow.addView(charCountText)

        inputText = EditText(this).apply {
            hint = "Type up to 30 characters"
            setTextColor(colorInk)
            setHintTextColor(Color.parseColor("#8A8F94"))
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(InputFilter.LengthFilter(BikeBluetoothService.MAX_MESSAGE_LENGTH))
            background = createPaperCardDrawable(colorBgCream, colorCardBorder)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { bottomMargin = dp(12) }
        }

        val actionButtonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        sendButton = Button(this).apply {
            stylePaperButton(this, "Send Text", colorSageFill, colorSageEdge)
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(10) }
        }
        stopButton = Button(this).apply {
            stylePaperButton(this, "Stop Text", colorClayFill, colorClayEdge)
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        actionButtonRow.addView(sendButton)
        actionButtonRow.addView(stopButton)

        messageCard.addView(inputHeaderRow)
        messageCard.addView(inputText)
        messageCard.addView(actionButtonRow)
        root.addView(messageCard)

        logMenuPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = createPaperCardDrawable()
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        val logHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val logTitle = TextView(this).apply {
            text = "Activities & Crash Reports"
            setTextColor(colorInk)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearLogBtn = Button(this).apply {
            stylePaperButton(this, "Clear", colorCreamFill, colorCreamEdge)
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)
            ).apply { rightMargin = dp(8) }
        }
        val copyLogBtn = Button(this).apply {
            stylePaperButton(this, "Copy", colorCreamFill, colorCreamEdge)
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)
            )
        }
        logHeaderRow.addView(logTitle)
        logHeaderRow.addView(clearLogBtn)
        logHeaderRow.addView(copyLogBtn)

        logScrollView = ScrollView(this).apply {
            background = createPaperCardDrawable(colorBgCream, colorCardBorder)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        logText = TextView(this).apply {
            text = "Log initialized.\n"
            setTextColor(colorInk)
            textSize = 11f
            typeface = Typeface.MONOSPACE
        }
        logScrollView.addView(logText)

        logMenuPanel.addView(logHeaderRow)
        logMenuPanel.addView(logScrollView)
        root.addView(logMenuPanel)

        setContentView(root)

        inputText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                charCountText.text = "${s?.length ?: 0}/${BikeBluetoothService.MAX_MESSAGE_LENGTH}"
            }
        })

        toggleLogMenuButton.setOnClickListener {
            popButton(it)
            val isVisible = logMenuPanel.visibility == View.VISIBLE
            logMenuPanel.visibility = if (isVisible) View.GONE else View.VISIBLE
            toggleLogMenuButton.text = if (isVisible) "Activity & Crash Log" else "Hide Log"
        }

        connectButton.setOnClickListener {
            popButton(it)
            try {
                val svc = service
                if (svc != null && (svc.isCurrentlyConnected() || svc.isReconnecting())) {
                    appendLog("ACTIVITY", "Disconnect tapped")
                    svc.disconnect()
                } else {
                    appendLog("ACTIVITY", "Connect tapped")
                    runWithPermissions("connect")
                }
            } catch (t: Throwable) {
                recordCrash(t)
            }
        }

        sendButton.setOnClickListener {
            popButton(it)
            try {
                val text = inputText.text.toString().trim()
                if (text.isEmpty()) {
                    statusText.text = "Type some text first."
                    return@setOnClickListener
                }
                appendLog("ACTIVITY", "Send tapped: \"$text\"")
                service?.sendCustomText(text)
            } catch (t: Throwable) {
                recordCrash(t)
            }
        }

        stopButton.setOnClickListener {
            popButton(it)
            try {
                appendLog("ACTIVITY", "Stop Text tapped")
                service?.stopTextDisplay()
            } catch (t: Throwable) {
                recordCrash(t)
            }
        }

        selectDeviceButton.setOnClickListener {
            popButton(it)
            try {
                appendLog("ACTIVITY", "Select Bike tapped")
                runWithPermissions("picker")
            } catch (t: Throwable) {
                recordCrash(t)
            }
        }

        copyLogBtn.setOnClickListener {
            popButton(it)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Pulsar Log", logBuilder.toString()))
            Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
        }

        clearLogBtn.setOnClickListener {
            popButton(it)
            logBuilder.clear()
            logText.text = "Log cleared.\n"
        }

        uiReady = true
        appendLog("ACTIVITY", "App opened.")
    }

    private fun recordCrash(t: Throwable) {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        appendLog("CRASH", sw.toString())
        if (::logMenuPanel.isInitialized) {
            logMenuPanel.visibility = View.VISIBLE
            toggleLogMenuButton.text = "Hide Log"
        }
        Toast.makeText(this, "Error recorded in Log Menu", Toast.LENGTH_SHORT).show()
    }

    private fun runWithPermissions(action: String) {
        if (!hasAllBtPermissions()) {
            pendingAction = action
            requestPermissions()
            return
        }
        if (!bound) {
            pendingAction = action
            startAndBindService()
            return
        }
        when (action) {
            "connect" -> service?.connect()
            "picker" -> showDevicePicker()
        }
    }

    private fun hasAllBtPermissions(): Boolean {
        return requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requiredPermissions(): List<String> {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
            needed += Manifest.permission.BLUETOOTH_SCAN
        } else {
            needed += Manifest.permission.ACCESS_FINE_LOCATION
        }
        return needed
    }

    private fun requestPermissions() {
        val toAsk = requiredPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            toAsk += Manifest.permission.POST_NOTIFICATIONS
        }
        permissionLauncher.launch(toAsk.toTypedArray())
    }

    private fun showDevicePicker() {
        val svc = service ?: return
        val devices = svc.getBondedDeviceList()
        if (devices.isEmpty()) {
            appendLog("ACTIVITY", "No paired Bluetooth devices found.")
            AlertDialog.Builder(this)
                .setTitle("No paired devices")
                .setMessage("Pair your Pulsar in phone Bluetooth settings first.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val displayNames = devices.map { it.substringBefore("|") + " (" + it.substringAfter("|") + ")" }.toTypedArray()
        val addresses = devices.map { it.substringAfter("|") }

        AlertDialog.Builder(this)
            .setTitle("Select Bike")
            .setItems(displayNames) { _, which ->
                val address = addresses[which]
                val name = displayNames[which]
                svc.setTargetDevice(address)
                selectedDeviceText.text = "Bike: $name"
                appendLog("ACTIVITY", "Selected device: $name")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun syncStatusFromService() {
        val svc = service ?: return
        val status = svc.getLastStatus()
        updateStatusUi(status, svc.isCurrentlyConnected())
        appendLog("ACTIVITY", "Synced status: $status")
    }

    private fun appendLog(type: String, msg: String) {
        if (!uiReady && !::logText.isInitialized) return
        val time = timeFormat.format(Date())
        logBuilder.append("[$time] [$type] $msg\n")
        if (logBuilder.length > 25000) logBuilder.delete(0, logBuilder.length - 18000)
        logText.text = logBuilder.toString()
        logScrollView.post { logScrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun startAndBindService() {
        val intent = Intent(this, BikeBluetoothService::class.java)
        startForegroundService(intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onStart() {
        super.onStart()
        try {
            registerReceiver(
                statusReceiver,
                IntentFilter(BikeBluetoothService.ACTION_STATUS),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) RECEIVER_NOT_EXPORTED else 0
            )
            if (bound && uiReady) syncStatusFromService()
        } catch (t: Throwable) {
            recordCrash(t)
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (bound) {
            try {
                unbindService(serviceConnection)
            } catch (_: Throwable) {
            }
            bound = false
        }
    }
}