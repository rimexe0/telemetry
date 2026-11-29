package cyou.rime.telemetry.collector

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import cyou.rime.telemetry.collector.ui.ConnectContent
import cyou.rime.telemetry.collector.ui.ConnectState
import cyou.rime.telemetry.collector.ui.EarningEditor
import cyou.rime.telemetry.collector.ui.GoalsContent
import cyou.rime.telemetry.collector.ui.HabitLinks
import cyou.rime.telemetry.collector.ui.LocalNotices
import cyou.rime.telemetry.collector.ui.Notice
import cyou.rime.telemetry.collector.ui.PermissionsContent
import cyou.rime.telemetry.collector.ui.ReadyContent
import cyou.rime.telemetry.collector.ui.SendingButton
import cyou.rime.telemetry.collector.ui.SetupPage
import cyou.rime.telemetry.collector.ui.SkipNext
import cyou.rime.telemetry.collector.ui.Small
import cyou.rime.telemetry.collector.ui.TasksContent
import cyou.rime.telemetry.collector.ui.TelemetryTheme
import cyou.rime.telemetry.collector.ui.WelcomePager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The welcome and the setup, drawn natively (owner 2026-11-29): three
 * welcome pages, then Connect, Permissions, Goals, Tasks, Your habits,
 * Earning and Ready. Each step is kept, so setup goes on where it was left,
 * and Back goes one step back. Nothing is made or switched on without a
 * tap. The app opens it on first run and while a required step is missing;
 * Settings opens the welcome again and runs it again.
 */
class SetupActivity : ComponentActivity() {
    companion object {
        private const val PREFS = "telemetry-setup"
        private const val KEY_SCREEN = "screen"
        private const val KEY_DRAFT = "earn_draft"
        private const val KEY_ANY_HABIT = "any_habit"
        private const val KEY_WELCOMED = "welcomed"
        private const val KEY_FINISHED = "finished"
        /** Opens setup at this step (a [SetupStep] name), even one skipped before. */
        const val EXTRA_STEP = "step"
        /** Opens the welcome pages alone (Settings → What Telemetry does). */
        const val EXTRA_WELCOME = "welcome"
        /** Runs setup from its first step (Settings → Run setup again). */
        const val EXTRA_AGAIN = "again"
        /** Debug builds: shows this screen ([SetupScreen] name, or WELCOME) whatever the phone's state, to look at it. */
        const val EXTRA_DEBUG_SCREEN = "debug_screen"

        fun intent(context: Context, step: SetupStep? = null) = Intent(context, SetupActivity::class.java).apply {
            step?.let { putExtra(EXTRA_STEP, it.name) }
        }

        fun welcome(context: Context) = Intent(context, SetupActivity::class.java).putExtra(EXTRA_WELCOME, true)

        fun again(context: Context) = Intent(context, SetupActivity::class.java).putExtra(EXTRA_AGAIN, true)

        const val KEY_STARTED = "collection_started"
        private const val HEALTH_CONNECT_PACKAGE = "com.google.android.apps.healthdata"

        private val healthPermissions = setOf(
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(HeartRateRecord::class),
            HealthPermission.getReadPermission(SleepSessionRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        )

        /** Steps that can be checked without asynchronous calls. */
        fun syncDone(context: Context): Set<SetupStep> {
            val done = mutableSetOf<SetupStep>()
            if (DeliveryConfig(context).token() != null) done += SetupStep.PAIR
            if (Build.VERSION.SDK_INT < 33 || granted(context, Manifest.permission.POST_NOTIFICATIONS)) done += SetupStep.NOTIFICATIONS
            if (usageAccess(context)) done += SetupStep.USAGE_ACCESS
            if (granted(context, Manifest.permission.ACCESS_FINE_LOCATION) || granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)) done += SetupStep.LOCATION
            if (granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)) done += SetupStep.BACKGROUND_LOCATION
            if (granted(context, Manifest.permission.READ_CALENDAR)) done += SetupStep.CALENDAR
            // Only asked where Samsung Health is installed and the reader is built in.
            if (!SamsungHealthSource.SUPPORTED || !SamsungHealthSource.installed(context) || SamsungHealthSource.grantedLastTime(context)) done += SetupStep.SAMSUNG_HEALTH
            if (context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) done += SetupStep.BATTERY
            if (PolicyEvents.blockingEnabled(context)) done += SetupStep.BLOCKING
            if (NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)) done += SetupStep.NOTIFICATION_ACCESS
            if (FocusMode.granted(context)) done += SetupStep.FOCUS_ACCESS
            if (Settings.canDrawOverlays(context)) done += SetupStep.BREAK_OVERLAY
            if (preferences(context).getBoolean(KEY_STARTED, false)) done += SetupStep.START
            return done
        }

        /** True when a required step is still missing; the app then opens setup first. */
        fun needsSetup(context: Context): Boolean = SetupStep.remainingRequired(syncDone(context) + SetupStep.HEALTH) > 0

        /**
         * True on the first run of a new phone: the welcome shows. A phone
         * that was set up before this welcome existed never sees it unasked.
         */
        fun firstRun(context: Context): Boolean {
            val preferences = preferences(context)
            if (preferences.getBoolean(KEY_WELCOMED, false)) return false
            val setUpBefore = DeliveryConfig(context).token() != null || preferences.getBoolean(KEY_STARTED, false)
            if (setUpBefore) preferences.edit().putBoolean(KEY_WELCOMED, true).apply()
            return !setUpBefore
        }

        private fun preferences(context: Context) = context.getSharedPreferences(PREFS, MODE_PRIVATE)

        private fun granted(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        private fun usageAccess(context: Context): Boolean {
            val appOps = context.getSystemService(AppOpsManager::class.java)
            return appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
        }

        /** Whether the app may show as a bubble: its notifications on and bubbles allowed for it. */
        fun bubbleAllowed(context: Context): Boolean {
            if (!Bubble.available()) return true
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return false
            return if (Build.VERSION.SDK_INT >= 31) manager.bubblePreference != NotificationManager.BUBBLE_PREFERENCE_NONE
            else @Suppress("DEPRECATION") manager.areBubblesAllowed()
        }
    }

    private lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var healthLauncher: ActivityResultLauncher<Set<String>>
    private val notices = SnackbarHostState()

    private var welcome by mutableStateOf(false)
    /** Opened for the welcome alone: its last button closes it. */
    private var welcomeOnly = false
    private var screen by mutableStateOf(SetupScreen.CONNECT)
    /** Opened to put one thing right: Continue goes back to the app. */
    private var single = false
    /** Debug builds: the screen shown whatever the phone's state. */
    private var debugScreen: String? = null
    /** The welcome led here, so Back from the first step goes back to it. */
    private var cameFromWelcome = false

    private var done by mutableStateOf<Set<String>>(emptySet())
    private var paired by mutableStateOf(false)
    private var healthDone = false
    private var server by mutableStateOf("")
    private var code by mutableStateOf("")
    private var codeTried = ""
    private var status by mutableStateOf("")
    private var approveHere by mutableStateOf(false)

    private lateinit var settings: SettingsData
    private lateinit var setup: SetupData
    private var draft by mutableStateOf(EarnDraft())
    private var draftTouched = false
    private var anyHabit by mutableStateOf(false)
    /** Set once Ready's button was tapped; the server's answer shows under it. */
    private var saving by mutableStateOf(false)

    private val pairingFlow: PairingFlow by lazy {
        PairingFlow(this, lifecycleScope, onStatus = {
            status = it
            approveHere = pairingFlow.approvalUrl != null
        }, onPaired = {
            refresh()
            // Connected: on to the next step by itself, as before.
            if (screen == SetupScreen.CONNECT && debugScreen == null) move(SetupScreen.PERMISSIONS)
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT), SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
        healthLauncher = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { refresh() }
        settings = SettingsData(applicationContext, lifecycleScope)
        setup = SetupData(applicationContext, lifecycleScope)
        val preferences = preferences(this)
        preferences.getString(KEY_DRAFT, null)?.let { saved ->
            draft = EarnDraft.of(runCatching { org.json.JSONObject(saved) }.getOrNull())
            draftTouched = true
        }
        anyHabit = preferences.getBoolean(KEY_ANY_HABIT, false)
        server = DeliveryConfig(this).serverUrl
        open(intent, savedInstanceState?.getString(KEY_SCREEN), savedInstanceState?.getBoolean("welcome"))
        setContent {
            TelemetryTheme {
                CompositionLocalProvider(LocalNotices provides notices) {
                    androidx.compose.material3.Scaffold(snackbarHost = { SnackbarHost(notices) }, contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0)) { padding ->
                        androidx.compose.foundation.layout.Box(Modifier.padding(padding)) { Screen() }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SCREEN, screen.name)
        outState.putBoolean("welcome", welcome)
    }

    /** Where to open: what was asked for, else the welcome on a first run, else where setup was left. */
    private fun open(intent: Intent, restoredScreen: String?, restoredWelcome: Boolean?) {
        val preferences = preferences(this)
        debugScreen = if (BuildConfig.DEBUG) intent.getStringExtra(EXTRA_DEBUG_SCREEN) else null
        welcomeOnly = intent.getBooleanExtra(EXTRA_WELCOME, false)
        val asked = intent.getStringExtra(EXTRA_STEP)?.let { name -> SetupStep.entries.firstOrNull { it.name == name } }
        val finished = preferences.getBoolean(KEY_FINISHED, false)
        single = asked != null && (finished || DeliveryConfig(this).token() != null && asked != SetupStep.PAIR)
        val debug = debugScreen
        when {
            restoredScreen != null -> {
                screen = SetupScreen.of(restoredScreen) ?: SetupScreen.CONNECT
                welcome = restoredWelcome == true
            }
            debug != null -> {
                welcome = debug == "WELCOME"
                screen = SetupScreen.of(debug) ?: SetupScreen.CONNECT
            }
            welcomeOnly -> welcome = true
            asked != null -> screen = SetupScreen.of(asked)
            intent.getBooleanExtra(EXTRA_AGAIN, false) -> {
                screen = SetupScreen.CONNECT
                preferences.edit().putString(KEY_SCREEN, screen.name).apply()
            }
            firstRun(this) -> welcome = true
            DeliveryConfig(this).token() == null -> screen = SetupScreen.CONNECT
            else -> screen = SetupScreen.of(preferences.getString(KEY_SCREEN, null)) ?: SetupScreen.PERMISSIONS
        }
    }

    override fun onResume() {
        super.onResume()
        pairingFlow.resume()
        refresh()
        settings.show()
        setup.refresh()
    }

    // A setup link opened while setup is showing.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (SetupLink.apply(this, intent)) {
            server = DeliveryConfig(this).serverUrl
            refresh()
        } else open(intent, null, null)
    }

    private fun move(next: SetupScreen) {
        screen = next
        if (debugScreen == null) preferences(this).edit().putString(KEY_SCREEN, next.name).apply()
    }

    private fun forward() {
        if (single && debugScreen == null) {
            finish()
            return
        }
        screen.next()?.let(::move)
    }

    private fun back() {
        val previous = screen.previous()
        when {
            previous != null && !single -> move(previous)
            cameFromWelcome -> welcome = true
            else -> finish()
        }
    }

    private fun changeDraft(next: EarnDraft) {
        draft = next
        draftTouched = true
        preferences(this).edit().putString(KEY_DRAFT, next.toJson().toString()).apply()
    }

    private fun changeAnyHabit(on: Boolean) {
        anyHabit = on
        preferences(this).edit().putBoolean(KEY_ANY_HABIT, on).apply()
    }

    @Composable
    private fun Screen() {
        // The saved earn settings fill the draft until it is changed here.
        val policy = settings.policy.value
        androidx.compose.runtime.LaunchedEffect(policy) {
            if (!draftTouched && policy != null) draft = EarnDraft.of(policy.earn)
        }
        if (welcome) {
            WelcomePager(
                lastLabel = if (welcomeOnly) "Done" else "Set it up",
                onDone = {
                    preferences(this).edit().putBoolean(KEY_WELCOMED, true).apply()
                    if (welcomeOnly && debugScreen == null) finish() else {
                        welcome = false
                        cameFromWelcome = true
                    }
                },
                onClose = if (welcomeOnly || debugScreen != null) ({ finish() }) else null,
            )
            return
        }
        BackHandler { back() }
        AnimatedContent(screen, transitionSpec = { fadeIn(tween(450)) togetherWith fadeOut(tween(250)) }, label = "step") { shown ->
            Step(shown)
        }
    }

    @Composable
    private fun Step(shown: SetupScreen) {
        val onBack = { back() }
        when (shown) {
            SetupScreen.CONNECT -> {
                val connected = paired && debugScreen == null
                SetupPage(shown, onBack, buttons = {
                    if (connected) SkipNext(null) { forward() }
                    else SkipNext(null, next = "Connect", nextEnabled = server.isNotBlank()) { connect() }
                }) {
                    ConnectContent(ConnectState(server, code, status, approveHere, connected), onServer = { server = it }, onCode = { code = it.uppercase().take(20) },
                        onScan = ::scanQr, onApproveHere = { pairingFlow.approvalUrl?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }, onConnect = ::connect)
                }
            }
            SetupScreen.PERMISSIONS -> SetupPage(shown, onBack, buttons = {
                SkipNext(null, next = if (single) "Done" else "Continue", nextEnabled = SetupPermissions.required(done) || debugScreen != null) { forward() }
            }) {
                PermissionsContent(done, shownRows(), ::allow)
            }
            SetupScreen.GOALS -> SetupPage(shown, onBack, buttons = { SkipNext(if (setup.goals.isEmpty()) ({ forward() }) else null) { forward() } }) {
                Notice(setup.notice)
                GoalsContent(setup)
            }
            SetupScreen.TASKS -> SetupPage(shown, onBack, buttons = { SkipNext(if (setup.tasks.isEmpty()) ({ forward() }) else null) { forward() } }) {
                Notice(setup.notice)
                TasksContent(setup)
            }
            SetupScreen.HABITS -> SetupPage(shown, onBack, buttons = { SkipNext({ forward() }) { forward() } }) {
                Small("Group them, or tie them to a task.", Modifier.padding(bottom = 8.dp))
                Notice(setup.notice)
                HabitLinks(setup)
            }
            SetupScreen.EARNING -> SetupPage(shown, onBack, buttons = { SkipNext(null, next = "Review") { forward() } }) {
                Small("When they open. Only what you switch on is saved.", Modifier.padding(bottom = 8.dp))
                EarningEditor(draft, anyHabit, setup, onAnyHabit = ::changeAnyHabit, onChange = ::changeDraft)
            }
            SetupScreen.READY -> {
                val alreadyOn = settings.policy.value?.earn?.optBoolean("enabled") == true
                val answer = settings.notices[SettingsChange.EARN]
                val queued = settings.waiting.any { it.kind == SettingsChange.EARN }
                val sending = saving && answer == null && (settings.sendingNow || !queued)
                SetupPage(shown, onBack, buttons = {
                    when {
                        saving && !sending -> SkipNext(null, next = "Done") { finishSetup() }
                        alreadyOn -> SendingButton("Save", sending) { save(enabled = true) }
                        else -> androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                            SendingButton("Not yet", sending, Modifier.weight(1f), filled = false) { save(enabled = false) }
                            SendingButton("Turn on earned distractions", sending, Modifier.weight(1f)) { save(enabled = true) }
                        }
                    }
                }) {
                    ReadyContent(draft, setup, alreadyOn)
                    if (saving && !sending) Small(answer ?: "Waiting to be sent. It goes once the server can be reached; until then nothing changes.",
                        Modifier.padding(top = 4.dp), color = androidx.compose.material3.MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }

    /**
     * Ready's buttons: the earn settings go to the server as Settings sends
     * them (PUT /v1/policy/config with this phone's panel session), with
     * earning on or off. Nothing changed and off: nothing is sent.
     */
    private fun save(enabled: Boolean) {
        if (debugScreen != null) return
        val next = draft.copy(enabled = enabled)
        val current = EarnDraft.of(settings.policy.value?.earn)
        if (next == current) {
            finishSetup()
            return
        }
        saving = true
        settings.saveEarn(next.toJson())
    }

    private fun finishSetup() {
        preferences(this).edit().putBoolean(KEY_FINISHED, true).putBoolean(KEY_WELCOMED, true).remove(KEY_SCREEN).remove(KEY_DRAFT).apply()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    /** The rows that apply on this phone now. */
    private fun shownRows(): List<PermissionRow> = SetupPermissions.rows.filter { row ->
        when (row.step) {
            SetupStep.SAMSUNG_HEALTH -> SamsungHealthSource.SUPPORTED && SamsungHealthSource.installed(this)
            SetupStep.BACKGROUND_LOCATION -> "location" in done
            SetupStep.NOTIFICATIONS -> Build.VERSION.SDK_INT >= 33
            null -> Bubble.available()
            else -> true
        }
    }

    private fun refresh() {
        lifecycleScope.launch {
            healthDone = healthStepDone()
            val steps = syncDone(this@SetupActivity) + if (healthDone) setOf(SetupStep.HEALTH) else emptySet()
            paired = SetupStep.PAIR in steps
            // Accessibility is on: start the root paths that keep it on.
            if (SetupStep.BLOCKING in steps && (!AppSuspender.enabled(this@SetupActivity) || !GuardRoot.enabled(this@SetupActivity))) {
                withContext(Dispatchers.IO) { BlockingSetup.ensure(this@SetupActivity) }
            }
            done = SetupPermissions.rows.filter { row -> row.step?.let { it in steps } ?: bubbleAllowed(this@SetupActivity) }.map { it.key }.toSet()
            val config = DeliveryConfig(this@SetupActivity)
            if (server.isBlank()) server = config.serverUrl
            if (screen == SetupScreen.CONNECT && !paired && config.removed && status.isBlank()) {
                status = "This phone was removed from Telemetry in the panel. Connect it again with a new setup code; what it recorded meanwhile is still here."
            }
            // Opened from the panel's QR: connect with its code straight away, once.
            val pending = config.setupCode
            if (screen == SetupScreen.CONNECT && !paired && debugScreen == null && pending.isNotBlank() && pending != codeTried) {
                code = pending
                codeTried = pending
                connect()
            }
        }
    }

    private fun connect() {
        // The whole setup link pasted into the address field works too.
        SetupLink.parse(server)?.let { link ->
            SetupLink.applyLink(this, server)
            server = link.server
            if (link.code.isNotBlank()) code = link.code
        }
        val address = server.trim().trimEnd('/')
        if (!address.startsWith("https://")) {
            status = "Enter your Telemetry server's address, starting with https://. The panel shows it under Settings → Devices → Add a device."
            return
        }
        DeliveryConfig(this).serverUrl = address
        pairingFlow.start(address, openBrowser = false, code = code)
    }

    private fun allow(row: PermissionRow) {
        when (row.step) {
            null -> openSetting(
                Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
            )
            SetupStep.PAIR -> move(SetupScreen.CONNECT)
            SetupStep.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            SetupStep.USAGE_ACCESS -> openSetting(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
            )
            SetupStep.HEALTH -> requestHealth()
            SetupStep.SAMSUNG_HEALTH -> SamsungHealthSource.request(this) { refresh() }
            SetupStep.LOCATION -> permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            SetupStep.BACKGROUND_LOCATION -> permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            SetupStep.CALENDAR -> permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
            SetupStep.BATTERY -> openSetting(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            )
            SetupStep.BLOCKING -> openSetting(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS))
            SetupStep.NOTIFICATION_ACCESS -> openSetting(
                if (Build.VERSION.SDK_INT >= 30) {
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        ComponentName(this, TelemetryNotificationListenerService::class.java).flattenToString(),
                    )
                } else {
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                },
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            )
            SetupStep.FOCUS_ACCESS -> openSetting(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
            SetupStep.BREAK_OVERLAY -> openSetting(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            )
            SetupStep.START -> startCollection()
        }
    }

    private fun say(text: String) {
        lifecycleScope.launch {
            notices.currentSnackbarData?.dismiss()
            notices.showSnackbar(text)
        }
    }

    /** Reads the panel's setup QR: the server's address and the one-time code. */
    private fun scanQr() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { barcode ->
                val text = barcode.rawValue
                val link = SetupLink.parse(text)
                if (link == null) {
                    status = "That QR isn't a Telemetry setup code. In the panel, open Settings → Devices → Add a device and scan the QR it shows."
                    return@addOnSuccessListener
                }
                SetupLink.applyLink(this, text)
                server = link.server
                code = link.code
                codeTried = link.code
                connect()
            }
            .addOnFailureListener { error ->
                // The first scan on a phone can come while Play services is
                // still fetching the scanner.
                status = if (error is com.google.mlkit.common.MlKitException && error.errorCode == com.google.mlkit.common.MlKitException.UNAVAILABLE) {
                    "The scanner is still being set up on this phone. Try again in a few seconds."
                } else {
                    "The scanner couldn't start here; it needs Google Play services. Scan the QR with the camera app instead, or type the address and code below."
                }
            }
    }

    private fun openSetting(preferred: Intent, fallback: Intent) {
        try {
            startActivity(preferred)
        } catch (error: Exception) {
            try {
                startActivity(fallback)
            } catch (again: Exception) {
                say("This setting could not be opened on this phone.")
            }
        }
    }

    private suspend fun healthStepDone(): Boolean {
        if (HealthConnectClient.getSdkStatus(this, HEALTH_CONNECT_PACKAGE) != HealthConnectClient.SDK_AVAILABLE) return false
        return try {
            val granted = HealthConnectClient.getOrCreate(this, HEALTH_CONNECT_PACKAGE).permissionController.getGrantedPermissions()
            granted.containsAll(healthPermissions)
        } catch (error: Exception) {
            false
        }
    }

    private fun requestHealth() {
        when (HealthConnectClient.getSdkStatus(this, HEALTH_CONNECT_PACKAGE)) {
            HealthConnectClient.SDK_AVAILABLE -> {
                val client = HealthConnectClient.getOrCreate(this, HEALTH_CONNECT_PACKAGE)
                val background = if (client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
                    HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
                ) setOf(HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND) else emptySet()
                healthLauncher.launch(healthPermissions + background)
            }
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                openSetting(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$HEALTH_CONNECT_PACKAGE")), Intent(Settings.ACTION_SETTINGS))
            else -> say("Health Connect is not available on this phone. You can skip it.")
        }
    }

    private fun startCollection() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, TelemetryCollectionService::class.java))
            if (granted(this, Manifest.permission.ACCESS_FINE_LOCATION) || granted(this, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                ContextCompat.startForegroundService(this, Intent(this, TelemetryLocationService::class.java))
            }
            BackgroundJobs.scheduleDelivery(this)
            preferences(this).edit().putBoolean(KEY_STARTED, true).apply()
            refresh()
        } catch (error: Exception) {
            say("Could not start collection: ${error.javaClass.simpleName}")
        }
    }
}
