package cyou.rime.telemetry.collector.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.ActivityText
import cyou.rime.telemetry.collector.AppSuspender
import cyou.rime.telemetry.collector.Bedtime
import cyou.rime.telemetry.collector.BlockingSetup
import cyou.rime.telemetry.collector.BudgetFields
import cyou.rime.telemetry.collector.BudgetNumbers
import cyou.rime.telemetry.collector.BudgetText
import cyou.rime.telemetry.collector.Earn
import cyou.rime.telemetry.collector.Emergency
import cyou.rime.telemetry.collector.GuardRoot
import cyou.rime.telemetry.collector.LoadState
import cyou.rime.telemetry.collector.LockView
import cyou.rime.telemetry.collector.NowCache
import cyou.rime.telemetry.collector.PermissionGroup
import cyou.rime.telemetry.collector.SetupActivity
import cyou.rime.telemetry.collector.SetupPermissions
import cyou.rime.telemetry.collector.UninstallGuard
import cyou.rime.telemetry.collector.Showing
import cyou.rime.telemetry.collector.Shown
import cyou.rime.telemetry.collector.SettingsChange
import cyou.rime.telemetry.collector.SettingsData
import cyou.rime.telemetry.collector.SettingsPage
import cyou.rime.telemetry.collector.SettingsRules
import cyou.rime.telemetry.collector.SettingsSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** What the Settings place opens outside itself. */
class SettingsLinks(
    /** The list of permissions, each with its button. */
    val permissions: () -> Unit,
    val phone: (SettingsSection) -> Unit,
    /** The welcome pages again. */
    val welcome: () -> Unit,
    /** The setup from its first step. */
    val setup: () -> Unit,
    /** Goals and tasks, edited in place. */
    val tasks: () -> Unit,
)

/** Every setting in one grouped list, as the panel's Settings; each row shows its value and opens its page. */
@Composable
fun SettingsScreen(data: SettingsData, now: Instant, zone: ZoneId, setup: cyou.rime.telemetry.collector.SetupData, links: SettingsLinks) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val page = data.page
    if (page != null) {
        // The lock is opened from Extra security, so Back goes there.
        val back = { data.open(if (page == SettingsPage.LOCK) SettingsPage.SECURITY else null) }
        BackHandler { back() }
        AppPage(page.title, onBack = back) {
            when (page) {
                SettingsPage.BUDGET -> BudgetPage(data, now, zone)
                SettingsPage.TIMES -> TimesPage(data, now, zone)
                SettingsPage.DISTRACTIONS -> DistractionsPage(data, now, zone)
                SettingsPage.LOCK -> LockPage(data, now, zone)
                SettingsPage.SECURITY -> SecurityPage(data, now, zone)
                SettingsPage.DEVICES -> DevicesPage(data, now, zone)
                SettingsPage.SOURCES -> SourcesPage(data, now, zone)
                SettingsPage.EARNING -> EarningPage(data, setup, now, zone)
                SettingsPage.HABIT_LINKS -> HabitLinksPage(setup)
            }
        }
        return
    }
    AppPage("Settings") {
        // Unreachable or refused: said once, over the list.
        listOf(data.policy, data.lock).firstNotNullOfOrNull { staleLine(it, now, zone) }?.let {
            Small(it)
            Gap(8.dp)
        }
        val policy = data.policy.value
        val lock = data.lock.value
        Group("Blocking")
        // With earned distractions on, the budget is not shown (docs/tasks-and-pomodoro.md).
        val earnOn = policy?.raw?.optJSONObject("earn")?.optBoolean("enabled") == true
        Rows(
            listOfNotNull(
                Triple(SettingsPage.BUDGET.title, SettingsRules.budgetValue(policy, now)) { data.open(SettingsPage.BUDGET) }.takeIf { !earnOn },
                Triple(SettingsPage.TIMES.title, SettingsRules.timesValue(policy, lock)) { data.open(SettingsPage.TIMES) },
                Triple(SettingsPage.DISTRACTIONS.title, SettingsRules.distractionsValue(policy, data.labels.value)) { data.open(SettingsPage.DISTRACTIONS) },
                Triple(SettingsPage.SECURITY.title, securityValue(context, lock, now)) { data.open(SettingsPage.SECURITY) },
            ),
            waiting = listOfNotNull(waiting(data.policy).takeIf { !earnOn }, waiting(data.policy) || waiting(data.lock), waiting(data.policy) || waiting(data.labels), waiting(data.lock)),
        )
        if (data.waiting.isNotEmpty()) Small("${data.waiting.joinToString(", ") { it.label }}: waiting to be sent.", Modifier.padding(top = 6.dp))
        Group("Tasks and distractions")
        Rows(
            listOf(
                Triple(SettingsPage.EARNING.title, if (policy == null) "" else if (earnOn) "On" else "Off") { data.open(SettingsPage.EARNING) },
                Triple("Goals and tasks", setupCount(setup.goals.size, "goal", setup.tasks.size, "task")) { links.tasks() },
                Triple(SettingsPage.HABIT_LINKS.title, setup.groups.size.let { if (it == 0) "" else "$it ${if (it == 1) "group" else "groups"}" }) { data.open(SettingsPage.HABIT_LINKS) },
            ),
            waiting = listOf(waiting(data.policy)),
        )
        Group("This phone")
        Rows(
            listOf(
                Triple("Permissions", permissionsValue(context, now)) { links.permissions() },
                Triple("Collection", "") { links.phone(SettingsSection.COLLECTION) },
                Triple("Notifications", "") { links.phone(SettingsSection.NOTIFICATIONS) },
            ) + listOfNotNull(
                // The app as a bubble over other apps (Android 11+).
                Triple("Open as a bubble", "") { cyou.rime.telemetry.collector.Bubble.show(context) }.takeIf { cyou.rime.telemetry.collector.Bubble.available() },
                Triple("Focus mode", if (cyou.rime.telemetry.collector.FocusMode.granted(context)) "On during pomodoros" else "Not allowed") {
                    runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                },
            ),
        )
        Group("Look")
        LookCard()
        Group("System")
        val update = updateReady()
        Rows(
            listOfNotNull(
                update?.let { tag -> Triple("Update ready: $tag", "") { cyou.rime.telemetry.collector.AppUpdate.open(context, tag) } },
            ) + listOf(
                Triple(SettingsPage.DEVICES.title, SettingsRules.devicesValue(data.devices.value)) { data.open(SettingsPage.DEVICES) },
                Triple(SettingsPage.SOURCES.title, SettingsRules.sourcesValue(data.collection.value)) { data.open(SettingsPage.SOURCES) },
                Triple("What Telemetry does", "") { links.welcome() },
                Triple("Run setup again", "") { links.setup() },
            ),
            waiting = listOfNotNull(false.takeIf { update != null }, waiting(data.devices), waiting(data.collection)),
        )
    }
}

private fun setupCount(a: Int, aWord: String, b: Int, bWord: String): String =
    "$a $aWord${if (a == 1) "" else "s"} · $b $bWord${if (b == 1) "" else "s"}"

/** The look: Panel or Material You, and light, dark or as the phone is set. Applies at once. */
@Composable
private fun LookCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val look = LookStore.flow(context).collectAsState().value ?: LookStore.read(context)
    SettingsBox {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Segments(LookStyle.entries, look.style, { it.label }) { LookStore.save(context, look.copy(style = it)) }
            Segments(LookMode.entries, look.mode, { it.label }, small = true) { LookStore.save(context, look.copy(mode = it)) }
        }
    }
}

@Composable
private fun Group(title: String) {
    val panel = isPanel()
    Text(if (panel) title.uppercase() else title, Modifier.padding(start = if (panel) 0.dp else 4.dp, top = 18.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelMedium, color = if (panel) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
}

/** The box a group's rows sit in: the panel's 1dp box, or a filled card. */
@Composable
internal fun SettingsBox(content: @Composable ColumnScope.() -> Unit) {
    if (isPanel()) OutlinedCard(Modifier.fillMaxWidth(), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface), content = content)
    else Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), content = content)
}

/** Nothing saved for it yet and the answer still on its way. */
private fun <T> waiting(shown: Shown<T>): Boolean = LoadState.of(shown) is Showing.Placeholder

/** A grey bar where a card's lines go, while nothing is saved yet. */
@Composable
private fun PlaceholderCard(label: String, lines: Int = 3) = PanelCard(label) { PlaceholderLines(lines) }

@Composable
private fun Rows(rows: List<Triple<String, String, () -> Unit>>, waiting: List<Boolean> = emptyList()) {
    val colors = panelColors()
    SettingsBox {
        rows.forEachIndexed { index, (label, value, open) ->
            if (index > 0) HorizontalDivider(color = colors.line)
            ListItem(
                headlineContent = { PText(label, size = 14.5.sp) },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        // A grey bar where the value goes, while it is on its way.
                        if (value.isEmpty() && waiting.getOrElse(index) { false }) PlaceholderBar(1f, Modifier.width(56.dp))
                        if (value.isNotEmpty()) Text(value, Modifier.widthIn(max = 150.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                            style = MaterialTheme.typography.bodySmall, color = colors.muted)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colors.muted)
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.semantics { contentDescription = if (value.isEmpty()) label else "$label, $value" }.clickable(role = Role.Button, onClick = open),
            )
        }
    }
}

/** A field for a number or a clock time. */
@Composable
private fun Field(value: String, label: String, modifier: Modifier, keyboard: KeyboardType = KeyboardType.Number, secret: Boolean = false, onChange: (String) -> Unit) =
    LineField(value, label, modifier, keyboard = keyboard, secret = secret, onChange = onChange)

@Composable
private fun Check(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    SwitchRow(label, checked, enabled = enabled, onChange = onChange)

/** A labelled line of a form: the label on the left, the field on the right. */
@Composable
private fun Labeled(label: String, unit: String = "", content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Small(label, Modifier.weight(1f), color = panelColors().fg)
        Box(Modifier.width(96.dp)) { content() }
        Small(unit, Modifier.width(32.dp).padding(start = 6.dp))
    }
}

/** A change waiting on the phone, or what the server said to the last one. */
@Composable
private fun ChangeState(data: SettingsData, kind: String, zone: ZoneId) {
    data.waiting.firstOrNull { it.kind == kind }?.let {
        Small("Waiting to be sent: made at ${BudgetText.clock(it.madeAt, zone)}. Until the server takes it, the rules in force stay as they are.", Modifier.padding(top = 6.dp))
    }
    data.notices[kind]?.let { Small(it, Modifier.padding(top = 6.dp), color = panelColors().fg) }
}

/** A question before a save: why it needs a second look, and Save anyway or Cancel. */
@Composable
private fun Confirm(message: String, onYes: () -> Unit, onNo: () -> Unit) = ConfirmDialog(message, onYes = onYes, onNo = onNo)

/**
 * While the settings lock holds, the rules are not shown: only the PIN,
 * entered by the person who holds it (owner 2026-10-31), as in the panel.
 */
@Composable
private fun PinGate(data: SettingsData, lock: LockView, zone: ZoneId) {
    var pin by remember { mutableStateOf("") }
    PanelCard("These settings are locked") {
        lock.until?.let { Small("Locked until ${BudgetText.clock(it, zone)}.", Modifier.padding(top = 6.dp)) }
        if (lock.waitMinutes > 0) AskToOpen(data, lock, zone)
        // Without a PIN there is nothing to enter.
        if (!lock.pinSet) return@PanelCard
        Small("The person who holds the PIN enters it here; it opens the rules for ${lock.unlockMinutes} minutes, and changes made then apply at once.", Modifier.padding(top = 6.dp))
        if (!lock.pinOpen) Small("The PIN is accepted only at ${SettingsRules.formatWindows(lock.pinWindows)}.", Modifier.padding(top = 4.dp))
        val open = lock.pinOpen && lock.triesLeft > 0 && !data.busy
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(pin, "PIN", Modifier.weight(1f), KeyboardType.NumberPassword, secret = true) { pin = it.take(32) }
            ActWord("Unlock", enabled = open && pin.isNotEmpty(), bold = true) {
                data.unlock(pin)
                pin = ""
            }
        }
        Small("${lock.triesLeft} ${if (lock.triesLeft == 1) "try" else "tries"} left this hour")
        data.notices["pin"]?.let { Small(it, Modifier.padding(top = 4.dp), color = panelColors().fg) }
    }
}

private fun LockView.holds(): Boolean = enabled && locked

/** Asks the lock to open, or says when it does. */
@Composable
private fun AskToOpen(data: SettingsData, lock: LockView, zone: ZoneId) {
    val opens = lock.opensAt
    if (opens != null) Small("It opens at ${BudgetText.clock(opens, zone)}, for ${lock.unlockMinutes} minutes.", Modifier.padding(top = 6.dp), color = panelColors().fg)
    else {
        Small("It opens ${SettingsRules.budgetMinutes(lock.waitMinutes.toDouble())} after you ask, for ${lock.unlockMinutes} minutes.", Modifier.padding(top = 6.dp))
        ActWord("Ask to open", enabled = !data.busy, bold = true) { data.askToUnlock() }
    }
    data.notices["ask"]?.let { Small(it, Modifier.padding(top = 4.dp), color = panelColors().fg) }
}

/** Says that the lock is open now, and what that changes. */
private fun openLine(lock: LockView, zone: ZoneId): String? = lock.unlockedUntil?.let {
    if (lock.waited) "Open until ${BudgetText.clock(it, zone)}."
    else "Unlocked with the PIN until ${BudgetText.clock(it, zone)}. Changes made now apply at once."
}

/** How many of the extra securities are on. */
@Composable
private fun securityValue(context: Context, lock: LockView?, now: Instant): String {
    val here = remember(now) { listOf(UninstallGuard.on(context), AppSuspender.enabled(context) || GuardRoot.enabled(context)).count { it } }
    val on = here + if (lock?.enabled == true) 1 else 0
    return if (on == 0) "Off" else "$on on"
}

@Composable
private fun permissionsValue(context: Context, now: Instant): String {
    // Only what is needed: the extras may stay off without being called missing.
    val missing = remember(now) {
        val done = SetupActivity.syncDone(context)
        SetupPermissions.rows.count { it.group == PermissionGroup.NEEDED && it.step !in done }
    }
    return if (missing == 0) "All set" else "$missing missing"
}

/**
 * For the moments the owner would undo it all on reflex (owner 2026-12-30).
 * Everything here is off until it is switched on, and none of it is a trap:
 * uninstalling stays possible, and what is blocked can be opened for a few
 * minutes at the bottom, since a gray app never shows the block screen that
 * has that button.
 */
@Composable
private fun SecurityPage(data: SettingsData, now: Instant, zone: ZoneId) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lock = data.lock.value
    val locked = lock != null && lock.holds()
    var guard by remember { mutableStateOf(UninstallGuard.on(context)) }
    var root by remember { mutableStateOf<BlockingSetup.State?>(null) }
    var rootBusy by remember { mutableStateOf(false) }
    /** Root was refused; said until the switch is tapped again. */
    var rootRefused by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<String?>(null) }
    var turningOff by remember { mutableStateOf<String?>(null) }
    var openUntil by remember { mutableStateOf(Emergency.until(context)) }
    val android = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { guard = UninstallGuard.on(context) }
    // Follows what is changed in Android's settings or the root app meanwhile.
    LaunchedEffect(now, openUntil) {
        guard = UninstallGuard.on(context)
        if (!rootBusy) root = withContext(Dispatchers.IO) { BlockingSetup.state(context) }
    }
    fun setRoot(on: Boolean) {
        rootBusy = true
        rootRefused = false
        scope.launch {
            root = withContext(Dispatchers.IO) { if (on) BlockingSetup.turnOn(context) else BlockingSetup.turnOff(context) }
            rootRefused = on && root?.on != true
            rootBusy = false
        }
    }
    fun off(what: String) {
        if (locked) refused = what else turningOff = what
    }

    Small("All optional, and off until you switch it on.", Modifier.padding(bottom = 10.dp))
    Security {
        SwitchRow("Stop me before I uninstall", guard, detail = "Android asks once more, with a note from Telemetry. You can still go through with it.") { on ->
            refused = null
            if (on) runCatching { android.launch(UninstallGuard.ask(context)) } else off("guard")
        }
        if (refused == "guard") SecurityNote(LOCKED_NOTE, strong = true)
    }
    Security {
        val state = root
        SwitchRow("Gray out blocked apps", if (rootBusy) state?.on != true else state?.on == true, enabled = !rootBusy && state != null,
            detail = "Needs root. They can't be opened, and blocking comes back by itself if it's switched off in Android.") { on ->
            refused = null
            if (on) setRoot(true) else off("root")
        }
        if (refused == "root") SecurityNote(LOCKED_NOTE, strong = true)
        if (state != null && !rootBusy) {
            if (rootRefused) SecurityNote("Root was refused. Allow Telemetry in your root app, then switch this on again.", strong = true)
            if (state.problem.isNotEmpty()) SecurityNote(state.problem, strong = true)
            if (state.gray.isNotEmpty()) SecurityNote("Gray now: ${names(context, state.gray)}.")
            if (state.missing.isNotEmpty() && state.problem.isEmpty()) SecurityNote("Not gray yet: ${names(context, state.missing)}.", strong = true)
            if (state.on && state.gray.isEmpty() && state.missing.isEmpty()) SecurityNote("Nothing is blocked right now.")
        }
    }
    Security {
        when {
            lock == null -> Column(Modifier.padding(16.dp)) { if (waiting(data.lock)) PlaceholderLines(2) else Small("Wait an hour first: unknown, never saved on this phone.") }
            lock.enabled && lock.waitMinutes == 0 -> Small("The settings lock is on and opens only with the PIN, which is stronger than waiting an hour.", Modifier.padding(16.dp))
            else -> {
                val wait = SettingsRules.budgetMinutes((if (lock.waitMinutes > 0) lock.waitMinutes else 60).toDouble())
                SwitchRow("Wait before changes", lock.waitMinutes > 0 && lock.enabled,
                    detail = "To let a distraction in, you ask first and the rules open $wait later. Switching things off here waits too." +
                        if (lock.windows.isEmpty()) "" else " Only at ${SettingsRules.formatWindows(lock.windows)}.") { on ->
                    refused = null
                    if (on) data.saveLock(lock.withWait(60)) else if (locked) refused = "wait" else data.saveLock(lock.withWait(0))
                }
                if (refused == "wait") SecurityNote(LOCKED_NOTE, strong = true)
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = if (lock.enabled || data.waiting.any { it.kind == SettingsChange.LOCK } || SettingsChange.LOCK in data.notices) 10.dp else 0.dp)) {
                    if (lock.enabled && lock.waitMinutes in 1 until 24 * 60) {
                        ActWord("Wait a whole day instead", enabled = !data.busy) { data.saveLock(lock.withWait(24 * 60)) }
                    }
                    if (locked) AskToOpen(data, lock, zone) else if (lock.enabled) openLine(lock, zone)?.let { Small(it) }
                    ChangeState(data, SettingsChange.LOCK, zone)
                }
            }
        }
    }
    Rows(listOf(Triple("Settings lock with a PIN", if (lock?.enabled == true && lock.pinSet) SettingsRules.lockValue(lock, zone) else "Off") { data.open(SettingsPage.LOCK) }))
    Gap(12.dp)
    NeedIt(context, now, zone, openUntil) {
        scope.launch {
            withContext(Dispatchers.IO) { Emergency.start(context) }
            openUntil = Emergency.until(context)
        }
    }

    turningOff?.let { what ->
        ConfirmDialog(
            if (what == "guard") "Turn this off? Telemetry can then be uninstalled without the extra step."
            else "Turn this off? Blocked apps stop being gray, and blocking can be switched off in Android's settings.",
            yes = "Turn it off",
            onYes = {
                turningOff = null
                if (what == "guard") {
                    UninstallGuard.turnOff(context)
                    guard = false
                } else setRoot(false)
            },
            onNo = { turningOff = null },
        )
    }
}

/** One of the extra securities: its switch and, under it, how it stands. */
@Composable
private fun Security(content: @Composable ColumnScope.() -> Unit) {
    SettingsBox(content)
    Gap(12.dp)
}

@Composable
private fun SecurityNote(text: String, strong: Boolean = false) =
    Small(text, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp), color = if (strong) panelColors().fg else panelColors().muted)

private const val LOCKED_NOTE = "The settings lock is on, so this stays on until it opens."

/** The names of these apps as the phone shows them. */
private fun names(context: Context, packages: Set<String>): String = packages.map { pkg ->
    runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)
}.sorted().joinToString(", ")

/** The way out while something is blocked: the block screen's own emergency button, reachable when apps are gray. */
@Composable
private fun NeedIt(context: Context, now: Instant, zone: ZoneId, openUntil: Instant?, onOpen: () -> Unit) {
    if (openUntil != null && openUntil.isAfter(now)) {
        PanelCard("Something you need is blocked?") { Small("Everything is open until ${BudgetText.clock(openUntil, zone)}.", Modifier.padding(top = 6.dp), color = panelColors().fg) }
        return
    }
    val saved = remember(now) { NowCache.read(context)?.json }
    val decision = BlockingSetup.decision(context)
    if (saved == null || decision?.active != true) return
    PanelCard("Something you need is blocked?") {
        // With the budget or earned distractions on, the app's own screen is the way, as before.
        if (Earn.enabled(saved) || NowCache.budget(context)?.enabled == true) Small("Open the app: its screen shows how to open it. If it's gray, switch off the graying above first.", Modifier.padding(top = 6.dp))
        else if (decision.holdMinutes > 0) Small("Ask the settings lock to open, above. Calls, messages and everything that isn't a distraction stay open meanwhile.", Modifier.padding(top = 6.dp))
        else {
            Small("Opens it without uninstalling anything.", Modifier.padding(top = 6.dp, bottom = 6.dp))
            BigButton("Open everything for ${Emergency.LENGTH.toMinutes()} minutes", filled = false, onClick = onOpen)
        }
    }
}

@Composable
private fun BudgetPage(data: SettingsData, now: Instant, zone: ZoneId) {
    staleLine(data.policy, now, zone)?.let { Small(it); Gap(8.dp) }
    val lock = data.lock.value
    if (lock != null && lock.holds()) {
        PinGate(data, lock, zone)
        return
    }
    val policy = data.policy.value ?: run {
        if (waiting(data.policy)) PlaceholderCard("Distraction budget", 6)
        return
    }
    val current = policy.budgetInForce(now)
    lock?.let { openLine(it, zone) }?.let { Small(it, Modifier.padding(bottom = 8.dp)) }
    var enabled by remember { mutableStateOf(current?.enabled ?: false) }
    val fields = remember { mutableStateOf(BudgetFields.all.associate { it.key to number(current?.get(it.key) ?: 0.0) }) }
    var problem by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<BudgetNumbers?>(null) }
    PanelCard("Distraction budget") {
        Small(SettingsRules.budgetSummary(current), Modifier.padding(top = 6.dp))
        val waiting = policy.budgetNext?.takeIf { policy.budgetNextFrom != null && !SettingsRules.started(policy.budgetNextFrom, now, policy.zone) }
        if (waiting != null) Small("From ${SettingsRules.waitStart(policy.budgetNextFrom, zone)}: ${SettingsRules.budgetSummary(waiting)}", Modifier.padding(top = 4.dp))
        Small("1× hours are the distraction times" + (if (policy.distractionTimes.isNotEmpty()) ": ${SettingsRules.formatWindows(policy.distractionTimes)}" else ", none set") +
            ". Habits earn the rest of the day's budget up to the maximum.", Modifier.padding(top = 4.dp))
        Gap(6.dp)
        Check("On", enabled) { enabled = it }
        if (enabled && !policy.closedByDefault) Small("The budget needs distractions closed by default, which is off now.")
        for ((title, group) in BudgetFields.groups) {
            Small(title, Modifier.padding(top = 10.dp), color = panelColors().fg)
            for (field in group) {
                Labeled(field.label, field.unit) {
                    Field(fields.value[field.key].orEmpty(), field.label, Modifier.fillMaxWidth(), if (field.whole) KeyboardType.Number else KeyboardType.Decimal) { text ->
                        fields.value = fields.value + (field.key to text.filter { it.isDigit() || (!field.whole && it == '.') }.take(7))
                    }
                }
            }
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            ActWord("Save", bold = true) {
                problem = null
                val values = mutableMapOf<String, Double>()
                for (field in BudgetFields.all) {
                    val value = fields.value[field.key]?.toDoubleOrNull()
                    val min = if (enabled) field.min else 0.0
                    if (value == null || value < min || value > field.max) {
                        problem = "${field.label}: from ${number(min)} to ${number(field.max)}."
                        return@ActWord
                    }
                    values[field.key] = value
                }
                val next = BudgetNumbers(enabled, values)
                if (SettingsRules.budgetAsksLess(current, next)) confirming = next else data.saveBudget(next)
            }
            Small("Asking less starts after the next bedtime. Asking more applies at once.", Modifier.weight(1f))
        }
        problem?.let { Small(it, color = panelColors().fg) }
        confirming?.let { next ->
            Confirm("This asks less than now, so it only starts when the next bedtime ends; until then the budget stays as it is. It is recorded as a loosening.",
                onYes = { confirming = null; data.saveBudget(next) }, onNo = { confirming = null })
        }
        ChangeState(data, SettingsChange.BUDGET, zone)
    }
}

private fun number(value: Double): String = if (value == Math.floor(value)) value.toLong().toString() else value.toString()

@Composable
private fun TimesPage(data: SettingsData, now: Instant, zone: ZoneId) {
    staleLine(data.lock, now, zone)?.let { Small(it); Gap(8.dp) }
    val policy = data.policy.value
    val lock = data.lock.value
    if (lock != null && lock.holds()) PinGate(data, lock, zone)
    else if (lock != null) BedtimeCard(data, lock, zone)
    else if (waiting(data.lock)) PlaceholderCard("Bedtime", 4)
    PanelCard("Distraction times") {
        val times = policy?.distractionTimes.orEmpty()
        if (policy == null && waiting(data.policy)) PlaceholderLines(1)
        else Small(if (policy == null) "Unknown: never saved on this phone." else if (times.isEmpty()) "None set." else SettingsRules.formatWindows(times), Modifier.padding(top = 6.dp), color = panelColors().fg)
        Small("Distraction times themselves are set through the assistant.", Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun BedtimeCard(data: SettingsData, lock: LockView, zone: ZoneId) {
    val current = lock.bedtime
    var enabled by remember { mutableStateOf(current.enabled) }
    var start by remember { mutableStateOf(current.start) }
    var end by remember { mutableStateOf(current.end) }
    var gray by remember { mutableStateOf(current.windDownMinutes.toString()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<Pair<Bedtime, String>?>(null) }
    lock.unlockedUntil?.let { Small("Unlocked with the PIN until ${BudgetText.clock(it, zone)}. Changes made now apply at once.", Modifier.padding(bottom = 8.dp)) }
    PanelCard("Bedtime") {
        Small((if (current.enabled) "On, ${current.start}–${current.end}" + (if (current.windDownMinutes > 0) ", screens gray from ${current.windDownMinutes} min before." else ".") else "Off.") +
            " Only distractions close; everything else stays usable.", Modifier.padding(top = 6.dp))
        lock.bedtimeNext?.let { next ->
            Small("From ${SettingsRules.waitStart(lock.bedtimeNextFrom, zone)}: ${if (next.enabled) "${next.start}–${next.end}" else "off"}.", Modifier.padding(top = 4.dp))
        }
        Check("On", enabled) { enabled = it }
        Labeled("From") { Field(start, "Bedtime from, HH:MM", Modifier.fillMaxWidth(), KeyboardType.Ascii) { start = it.take(5) } }
        Labeled("to") { Field(end, "Bedtime to, HH:MM", Modifier.fillMaxWidth(), KeyboardType.Ascii) { end = it.take(5) } }
        Labeled("gray from", "min") { Field(gray, "Gray from minutes before", Modifier.fillMaxWidth()) { gray = it.filter(Char::isDigit).take(3) } }
        ActWord("Save", bold = true) {
            problem = null
            val clock = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
            val minutes = gray.toIntOrNull()
            if (!clock.matches(start) || !clock.matches(end) || start == end) { problem = "Write times as 23:00 and 08:00."; return@ActWord }
            if (minutes == null || minutes > 180) { problem = "Gray from: 0 to 180 minutes."; return@ActWord }
            val next = Bedtime(enabled, start, end, minutes)
            val parts = buildList {
                val hours = SettingsRules.bedtimeHours(start, end)
                if (enabled && hours > 12) add("Bedtime would last ${number(hours)} hours, from $start to $end.")
                if (SettingsRules.bedtimeAsksLess(current, next)) add("This asks less than now, so it only starts when the next bedtime ends; until then it stays as it is.")
            }
            if (parts.isEmpty()) data.saveBedtime(next) else confirming = next to parts.joinToString(" ")
        }
        problem?.let { Small(it, color = panelColors().fg) }
        confirming?.let { (next, message) -> Confirm(message, onYes = { confirming = null; data.saveBedtime(next) }, onNo = { confirming = null }) }
        ChangeState(data, SettingsChange.BEDTIME, zone)
    }
}

@Composable
private fun DistractionsPage(data: SettingsData, now: Instant, zone: ZoneId) {
    val colors = panelColors()
    staleLine(data.policy, now, zone)?.let { Small(it); Gap(8.dp) }
    val policy = data.policy.value
    PanelCard("Blocked apps and sites") {
        when {
            policy == null && waiting(data.policy) -> PlaceholderLines(3)
            policy == null -> Small("Unknown: never saved on this phone.", Modifier.padding(top = 6.dp))
            policy.groups.isEmpty() -> Small("No blocked groups.", Modifier.padding(top = 6.dp))
            else -> policy.groups.forEach { group ->
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    PText(group.name, size = 14.sp, weight = FontWeight.Bold)
                    if (group.apps.isNotEmpty()) Small("Apps: ${group.apps.joinToString(", ")}")
                    if (group.sites.isNotEmpty()) Small("Sites: ${group.sites.joinToString(", ")}")
                }
            }
        }
    }
    PanelCard("Labels") {
        val labels = data.labels.value
        staleLine(data.labels, now, zone)?.takeIf { labels == null }?.let { Small(it, Modifier.padding(top = 6.dp)) }
        when {
            labels == null && waiting(data.labels) -> PlaceholderLines(4)
            labels == null -> Unit
            labels.isEmpty() -> Small("No labels yet.", Modifier.padding(top = 6.dp))
            else -> labels.sortedWith(compareBy({ it.label }, { it.match })).forEach { label ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    PText(label.match, Modifier.weight(1f), size = 13.5.sp, maxLines = 1)
                    Small("${if (label.kind == "site") "site" else "app"} · ${label.label}")
                }
                RowRule()
            }
        }
        Small("Labels change through the assistant: it shows the exact change, and you approve it.", Modifier.padding(top = 6.dp))
    }
    val lock = data.lock.value
    if (lock != null) PanelCard("Browser extension") {
        Small((if (lock.extensionEnabled) "On: a browser without a running extension is hidden after ${lock.extensionQuietSeconds} s while sites are blocked." else "Off.") +
            " Hidden, never quit; its Extensions page stays usable. Once on, it stays on.", Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun LockPage(data: SettingsData, now: Instant, zone: ZoneId) {
    staleLine(data.lock, now, zone)?.let { Small(it); Gap(8.dp) }
    val lock = data.lock.value ?: run {
        if (waiting(data.lock)) PlaceholderCard("Settings lock")
        return
    }
    PanelCard("Settings lock", SettingsRules.lockValue(lock, zone)) {
        Small(
            if (!lock.enabled) "Off. Blocking settings can be changed at any time; loosening still waits for the next day."
            else "Locked at ${SettingsRules.formatWindows(lock.windows).ifEmpty { "all times" }}." + if (!lock.pinSet) "" else " The PIN is accepted at ${SettingsRules.formatWindows(lock.pinWindows).ifEmpty { "any time" }}; it opens the rules for ${lock.unlockMinutes} minutes.",
            Modifier.padding(top = 6.dp),
        )
        if (!lock.pinSet) Small("No PIN is set.", Modifier.padding(top = 4.dp))
        Small("The lock itself is changed in the panel.", Modifier.padding(top = 4.dp))
    }
    if (lock.holds()) PinGate(data, lock, zone)
    else openLine(lock, zone)?.let { Small(it) }
}

@Composable
private fun DevicesPage(data: SettingsData, now: Instant, zone: ZoneId) {
    val colors = panelColors()
    PanelCard("Add a device") {
        Small("A setup code connects a new device at once. It is used once.", Modifier.padding(top = 6.dp))
        ActWord("Make a setup code", enabled = !data.busy, bold = true) { data.addDevice() }
        data.notices["devices"]?.let { Small(it, color = colors.fg) }
        data.setupCode?.let { code ->
            code.qrPng?.let { png ->
                val bitmap = remember(png) { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }
                if (bitmap != null) Image(bitmap, "Setup code as a QR code", Modifier.padding(top = 6.dp).size(220.dp).background(androidx.compose.ui.graphics.Color.White), filterQuality = FilterQuality.None)
            }
            SelectionContainer {
                Column {
                    if (code.code.isNotBlank()) PText("Code: ${code.code}", Modifier.padding(top = 6.dp), size = 14.sp)
                    Small("Phone: ${code.setupLink}", Modifier.padding(top = 4.dp))
                    Small("Other devices: ${code.joinUrl}", Modifier.padding(top = 4.dp))
                }
            }
            code.expiresAt?.let { Small("Good until ${BudgetText.clock(it, zone)}.", Modifier.padding(top = 4.dp)) }
        }
    }
    PanelCard("Connected devices") {
        staleLine(data.devices, now, zone)?.let { Small(it, Modifier.padding(top = 6.dp)) }
        val devices = data.devices.value
        when {
            devices == null && waiting(data.devices) -> PlaceholderLines(4)
            devices == null -> Unit
            devices.isEmpty() -> Small("No devices", Modifier.padding(top = 6.dp))
            else -> devices.forEach { device ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    PText(device.name, size = 14.sp, weight = FontWeight.Bold, color = if (device.revoked) colors.muted else colors.fg)
                    Small(device.id)
                    if (device.revoked) Small("Removed · add it again with a setup code")
                }
                RowRule()
            }
        }
        Small("Removing a device is done in the panel.", Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun SourcesPage(data: SettingsData, now: Instant, zone: ZoneId) {
    val colors = panelColors()
    staleLine(data.collection, now, zone)?.let { Small(it); Gap(8.dp) }
    val collection = data.collection.value ?: run {
        if (waiting(data.collection)) {
            PlaceholderCard("Devices", 3)
            PlaceholderCard("Sources", 6)
        }
        return
    }
    fun ago(at: Instant?): String = at?.let {
        val minutes = java.time.Duration.between(it, now).toMinutes().coerceAtLeast(0)
        "${BudgetText.clock(it, zone)}" + if (minutes < 24 * 60) " · ${ActivityText.minutes(minutes.toDouble())} ago" else " · ${SettingsRules.waitStart(it.atZone(zone).toLocalDate().toString(), zone)}"
    } ?: "never"
    PanelCard("Devices", collection.checkedAt?.let { "checked ${BudgetText.clock(it, zone)}" }.orEmpty()) {
        if (collection.devices.isEmpty()) Small("No devices have sent anything.", Modifier.padding(top = 6.dp))
        collection.devices.forEach { (device, last) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                PText(device, Modifier.weight(1f), size = 13.5.sp, maxLines = 1)
                Small("last sent ${ago(last)}")
            }
        }
    }
    PanelCard("Sources", "${collection.sources.size}") {
        collection.sources.sortedByDescending { it.lastCollected }.forEach { source ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                PText(source.kind, size = 13.5.sp)
                Small("${source.device} · ${"%,d".format(java.util.Locale.UK, source.count)} records · last ${ago(source.lastCollected)}")
            }
            RowRule()
        }
    }
}

/**
 * Earned distractions, as setup sets them: the suggestions, the calm things
 * and every number, and On. The server decides: a looser change waits for
 * the next day and the settings lock asks for the PIN.
 */
@Composable
private fun EarningPage(data: SettingsData, setup: cyou.rime.telemetry.collector.SetupData, now: Instant, zone: ZoneId) {
    staleLine(data.policy, now, zone)?.let { Small(it); Gap(8.dp) }
    val lock = data.lock.value
    if (lock != null && lock.holds()) {
        PinGate(data, lock, zone)
        return
    }
    val policy = data.policy.value ?: run {
        if (waiting(data.policy)) PlaceholderCard("Earned distractions", 6)
        return
    }
    val current = remember(policy) { cyou.rime.telemetry.collector.EarnDraft.of(policy.earn) }
    var draft by remember(policy) { mutableStateOf(current) }
    var anyHabit by remember(policy) { mutableStateOf(false) }
    lock?.let { openLine(it, zone) }?.let { Small(it, Modifier.padding(bottom = 8.dp)) }
    val waitingNext = policy.earnNext?.takeIf { policy.earnNextFrom != null && !SettingsRules.started(policy.earnNextFrom, now, policy.zone) }
    if (waitingNext != null) Small("A change waits until ${SettingsRules.waitStart(policy.earnNextFrom, zone)}.", Modifier.padding(bottom = 8.dp))
    PanelCard("Earned distractions") {
        SwitchRow("On", draft.enabled, detail = if (draft.enabled) "Distractions open only with earned time." else "The budget and everything before apply.") { draft = draft.copy(enabled = it) }
    }
    EarningEditor(draft, anyHabit, setup, onAnyHabit = { anyHabit = it }) { draft = it }
    BigButton("Save", enabled = draft != current) { data.saveEarn(draft.toJson()) }
    ChangeState(data, SettingsChange.EARN, zone)
}

/** The habits with their groups, goals and tasks, linked by tapping; and a new habit. */
@Composable
private fun HabitLinksPage(setup: cyou.rime.telemetry.collector.SetupData) {
    Small("Group your habits, or tie them to a goal or a task. A group can open distractions.", Modifier.padding(bottom = 8.dp))
    HabitLinks(setup)
}
