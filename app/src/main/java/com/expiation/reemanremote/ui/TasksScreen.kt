package com.expiation.reemanremote.ui

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.expiation.reemanremote.DisinfectionTask
import com.expiation.reemanremote.DriveController
import com.expiation.reemanremote.EStop
import com.expiation.reemanremote.Link
import com.expiation.reemanremote.Points
import com.expiation.reemanremote.R
import com.expiation.reemanremote.Repeat
import com.expiation.reemanremote.RepeatUnit
import com.expiation.reemanremote.RemoteState
import com.expiation.reemanremote.RobotAgent
import com.expiation.reemanremote.RobotSave
import com.expiation.reemanremote.RoutineSchedule
import com.expiation.reemanremote.StopOutcome
import com.expiation.reemanremote.TaskReport
import com.expiation.reemanremote.TaskRun
import com.expiation.reemanremote.TaskStage
import com.expiation.reemanremote.TaskStop
import com.expiation.reemanremote.Uv
import com.expiation.reemanremote.WhenDone

// ---------------------------------------------------------------------- Tasks tab: Right Now

/** How Right Now is coloured: the card's fill and the colour of its label and headline. */
internal enum class Tone { READY, BUSY, DANGER, OFFLINE }

/**
 * [report]: this is how the last routine went, and tapping the card opens its history. [retry]: a Retry button, to look for the Robot Controller again.
 * [pair]: a button that pairs this phone with the robot. [weakWifi]: WEAK WI-FI beside the RIGHT NOW label, no line of its own.
 */
internal data class Now(
    val tone: Tone, val headline: String, val detail: String?, val report: Boolean = false, val retry: Boolean = false,
    val pair: Boolean = false, val weakWifi: Boolean = false,
)

/**
 * What the robot is doing, in a few words, most urgent first: not connected, the e-stop, the UV
 * lamps (they may burn), a task, mapping, a trip or a move, then how the last routine went, then
 * at rest (charging, or ready). The notification of a run out of sight says the same.
 */
internal fun rightNow(state: RemoteState): Now {
    val left = state.uvLeftMs?.let { DriveController.clockText(it) } ?: ""
    val run = state.taskRun
    val uv = state.uv
    val step = state.running
    val goal = step?.goal
    val battery = state.battery
    val link = state.link
    val report = state.taskReport
    val agent = state.agent
    val said = agent?.takeIf { it.reachable }?.status
    val charge = said?.charge
    return when {
        !state.connected -> Now(
            Tone.OFFLINE,
            when {
                state.searching -> "Looking for the robot"
                link is Link.Disconnected && link.lastError != null -> "Not connected"
                else -> "Connecting …"
            },
            "Check power and Wi-Fi. Tap to open Settings.",
        )
        state.estop == EStop.PRESSED -> Now(Tone.DANGER, "E-stop pressed", null)
        uv is Uv.Countdown -> Now(
            Tone.DANGER,
            "UV lamps on in $left",
            (uv.point?.let { "At $it · " } ?: "") + "Leave the room",
        )
        uv is Uv.Starting -> Now(Tone.DANGER, "UV lamps switching on", "Stay out")
        uv is Uv.On -> Now(
            Tone.DANGER, uv.point?.let { "Disinfecting $it" } ?: "Disinfecting",
            "UV lamps on · $left left" + if (state.uvElsewhere && run == null) " · another phone's run" else "",
        )
        // Lamps off, but they come back by themselves: still a reason to stay out.
        uv is Uv.PersonSeen -> Now(
            Tone.DANGER,
            "UV paused · movement detected",
            // The robot's own sign, word for word (spec R9): no new full countdown either way.
            listOfNotNull(RobotAgent.domes(uv.domes).ifEmpty { null }, if (uv.warned) "UV starts when nothing moves" else "A spoken warning comes first").joinToString(" · "),
        )
        state.lampsOffOwed -> Now(Tone.DANGER, "UV lamps may still be on", "Stay out · still sending OFF")
        run != null -> {
            // A routine the robot runs: say so when it isn't simply this phone's.
            val where = "${run.task.name} · point ${run.number} of ${run.total}" + when {
                state.taskPhoneAway -> " · running with no phone"
                state.taskElsewhere -> if (state.taskFromRobot) " · started on the robot" else " · started on another phone"
                else -> ""
            }
            when (val stage = run.stage) {
                is TaskStage.Retrying -> Now(Tone.BUSY, "Trying to reach ${run.stop.point}", "Check the way is clear")
                TaskStage.Paused -> Now(Tone.BUSY, "Paused", where)
                TaskStage.Docking -> Now(Tone.BUSY, "Trying the charger", where)
                TaskStage.Travelling -> Now(Tone.BUSY, when {
                    state.undocking -> "Leaving the charger"
                    state.preparing -> "Preparing task"
                    else -> "On the way to ${run.stop.point}"
                }, where)
                TaskStage.LampsOff, TaskStage.Disinfecting -> Now(Tone.BUSY, "Switching the lamps off", where)
                else -> Now(Tone.BUSY, "Getting ready", where)
            }
        }
        state.mapping -> Now(Tone.BUSY, "Mapping", "Save it on the Map page")
        state.undocking -> Now(Tone.BUSY, "Leaving the charger", null)
        step?.label?.startsWith("Go to charger") == true -> Now(Tone.BUSY, "Going to the charger", null)
        goal != null -> Now(Tone.BUSY, "On the way to ${goal.name}", null)
        step != null -> Now(Tone.BUSY, "Moving", step.label)
        // R14: the Robot Controller sends it to charge by itself, after a warning.
        charge?.state == "going" -> Now(Tone.BUSY, "Going to charge", charge.reason?.takeIf { it != "Going to charge" })
        charge?.state == "warning" -> Now(Tone.BUSY, "About to go to charge", charge.reason)
        // A trip this phone didn't send (the robot's screen, Resume, another phone): where it's going, as the robot says.
        said?.trip?.toCharger == true -> Now(Tone.BUSY, "Going to the charger", NOT_THIS_PHONE)
        said?.trip?.goal != null -> Now(Tone.BUSY, "On the way to ${said.trip.goal}", NOT_THIS_PHONE)
        // The e-stop stopped it: the Trip paused pop-up asks, and resumes by itself if nobody answers.
        said?.trip?.stoppedByEstop != null -> Now(Tone.BUSY, "Trip stopped by the e-stop", "Was going to ${said.trip.stoppedByEstop}")
        // A phone's STOP stopped it: never resumed by itself. The robot's screen has Resume and Cancel.
        said?.trip?.stoppedByPhone != null -> Now(Tone.BUSY, "Trip stopped",
            "Was going to ${said.trip.stoppedByPhone} · Resume or cancel it on the robot")
        !state.still -> Now(Tone.BUSY, "Moving", NOT_THIS_PHONE)
        // Unknown controller state must not look ready while discovery retries.
        agent != null && agent.offline -> Now(Tone.OFFLINE, "Can't reach Robot Controller",
            "Check the robot screen and Wi-Fi, then tap Retry.", retry = true)
        agent == null || !agent.reachable -> Now(Tone.OFFLINE, "Connecting to Robot Controller",
            "Retrying automatically. Wait a moment.")
        state.uvProblem == DriveController.AGENT_WRONG_VERSION -> Now(Tone.BUSY, "App update needed",
            "Install the latest phone and Robot apps.")
        // At rest. E10's weak head-unit Wi-Fi is often true on site, so it's only a tag by the label.
        else -> atRest(state, report, battery).copy(
            weakWifi = said?.wifi?.weak == true, // its dBm is in Settings, Robot information
        )
    }
}

private const val NOT_THIS_PHONE = "Not from this phone"

/** Right Now with nothing going on: pairing first (nothing starts without it), then the last routine, the dock, the battery, ready. */
private fun atRest(state: RemoteState, report: TaskReport?, battery: Int?): Now {
    val agent = state.agent
    return when {
        agent != null && agent.reachable && agent.needsPairing ->
            Now(Tone.BUSY, "Pair with this robot", "Tap Pair now and enter the code on the robot screen.", pair = true)
        report != null -> Now(
            if (report.good) Tone.READY else Tone.BUSY,
            report.title,
            report.nextStep ?: "${report.detail} · ${RoutineSchedule.timeText(RoutineSchedule.minuteOfDay(report.at))}",
            report = true,
        )
        state.docked -> Now(Tone.READY, "Charging at the dock", null)
        battery != null && battery < state.taskMinBattery -> Now(
            Tone.BUSY, "Battery low", "UV needs ${state.taskMinBattery}%",
        )
        else -> Now(Tone.READY, state.atPoint?.let { "Ready at ${it.name}" } ?: "Ready", null)
    }
}

/**
 * Right Now, pinned at the top of the Tasks tab: a label with the battery beside it, what the
 * robot is doing, and a line on what that means. Green at rest, amber while it works, red for
 * the e-stop and the UV lamps; orange words while it isn't connected, and then it opens Settings.
 */
@Composable
internal fun RightNowCard(state: RemoteState, onOpenReport: () -> Unit, onRetryAgent: () -> Unit = {}, onPair: () -> Unit = {}) {
    val status = RemoteTheme.status
    val now = rightNow(state)
    val (fill, accent) = when (now.tone) {
        Tone.READY -> status.goodContainer to status.goodText
        Tone.BUSY -> status.warnContainer to status.warn
        Tone.DANGER -> status.dangerContainer to status.danger
        Tone.OFFLINE -> MaterialTheme.colorScheme.surface to status.offlineText
    }
    val open = LocalOpenSettings.current
    Panel(
        modifier = when {
            now.tone == Tone.OFFLINE && open != null -> Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClickLabel = "Open the robot's settings", onClick = open)
            now.report -> Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClickLabel = "Open the routine history", onClick = onOpenReport)
            else -> Modifier
        },
        color = fill,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "RIGHT NOW",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp,
                color = accent,
            )
            // Beside the label, its size: never a line of its own.
            if (now.weakWifi) {
                Text(
                    "  ·  WEAK WI-FI",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                    color = status.warn,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            // Stale while not connected, so it fades.
            Box(Modifier.alpha(if (state.connected) 1f else 0.45f)) { BatteryIcon(state.battery) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // One line always: a long headline shrinks to fit rather than wrap.
            OneLineHeadline(now.headline, accent)
            // A short second line only when it's needed, never more than two lines.
            now.detail?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (now.retry) {
            OutlinedButton(onRetryAgent, shape = RoundedCornerShape(10.dp)) { Text("Retry") }
        }
        if (now.pair) {
            Button(onPair, shape = RoundedCornerShape(10.dp)) { Text("Pair now") }
        }
    }
}

/** Right Now's headline on one line: steps the size down until it fits (Compose here has no auto-size). */
@Composable
private fun OneLineHeadline(text: String, color: androidx.compose.ui.graphics.Color) {
    val base = MaterialTheme.typography.headlineSmall
    var scale by remember(text) { mutableStateOf(1f) }
    Text(
        text,
        style = base.copy(fontSize = base.fontSize * scale, lineHeight = base.lineHeight * scale),
        fontWeight = FontWeight.Bold,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        onTextLayout = { if (it.hasVisualOverflow && scale > 0.6f) scale -= 0.06f },
    )
}

// ---------------------------------------------------------------------- Full route and default routine

/**
 * Run full route, beside New routine: the robot goes round every point on the map in
 * turn (see [DisinfectionTask.route]), then to the charger. It asks first, and the dialog says
 * how many points and for how long. Why it can't start is [SavedTasks]'s one note under the row.
 */
@Composable
private fun RunFullRoute(state: RemoteState, actions: RemoteActions, modifier: Modifier, onStarted: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Button(
        onClick = { confirming = true },
        enabled = state.routeProblem == null,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
    ) {
        Text("Run full route", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }

    if (confirming) {
        val route = state.route
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Run full route?") },
            text = {
                Text(
                    "UV-C light burns skin and eyes. Make sure nobody is in the rooms on the route and the doors are closed.\n\n" +
                        "The robot goes to all ${route.stops.size} points in turn. At each, the lamps come on " +
                        "${route.delaySeconds} s after it arrives and stay on for ${state.uvSettings.minutes} min. " +
                        "STOP or the e-stop ends it and switches them off.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    actions.onStartRoute()
                    onStarted()
                }) { Text("START", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The saved default is explicit: never fall back to a full route when none is selected.
 * Nothing goes under it: Right Now says when the robot can't start, and a routine's own fault
 * is on its card in Routines (the Routines row carries a caution triangle for it).
 */
@Composable
internal fun StartDefaultRoutine(state: RemoteState, actions: RemoteActions) {
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    val task = state.tasks.firstOrNull { it.id == state.defaultTaskId }
    Button(onClick = { confirming = task?.id }, enabled = task != null && state.taskProblem(task) == null,
        modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(14.dp)) {
        Text("START DEFAULT ROUTINE", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
    state.tasks.firstOrNull { it.id == confirming }?.let { selected ->
        RoutineStartDialog(state, actions, selected, onDismiss = { confirming = null })
    }
}

@Composable
private fun RoutineStartDialog(state: RemoteState, actions: RemoteActions, task: DisinfectionTask,
    onDismiss: () -> Unit, onStarted: () -> Unit = {}) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start ${task.name}?") },
        text = { Text("UV-C light burns skin and eyes. Make sure nobody is in the rooms on the route and the doors are closed.\n\n" +
            "${taskSummary(task)}. At each point the lamps come on ${task.delaySeconds} s after the robot arrives. " +
            "STOP or the e-stop ends it and switches them off.") },
        confirmButton = { TextButton(onClick = { onDismiss(); actions.onStartTask(task.id); onStarted() },
            enabled = state.taskProblem(task) == null) { Text("START", fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------------- Tasks tab: routines

/** "3 points · 2 rounds · 30 min UV" */
private fun taskSummary(task: DisinfectionTask): String =
    listOfNotNull(
        "${task.stops.size} point${if (task.stops.size == 1) "" else "s"}",
        if (task.rounds > 1) "${task.rounds} rounds" else null,
        "${task.uvMinutes} min UV",
    ).joinToString(" · ")

/**
 * Routines, off the Tasks tab: a new routine, the saved ones to pick and run, and the way to their
 * history. No readings,
 * and STOP only while the robot is doing something. Starting one goes back to Tasks, where Right
 * Now follows it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoutinesPage(state: RemoteState, actions: RemoteActions, onEditTask: (String) -> Unit, onOpenHistory: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    // Routines are checked against the points on the robot's map.
    LaunchedEffect(state.connected, state.points is Points.NotLoaded) {
        if (state.connected && state.points is Points.NotLoaded) actions.onLoadPoints()
    }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    expandedHeight = PAGE_BAR_HEIGHT,
                    navigationIcon = { PageNav(onBack) },
                    title = { PageTitle("Routines") },
                    actions = { TextButton(onClick = onOpenHistory) { Text("History") } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                StatusHeader(state, actions.onDismissAlert, readings = false)
            }
        },
        // Nothing here moves the robot, so STOP only comes up while it is doing something.
        bottomBar = { AnimatedVisibility(state.active) { StopBar(actions.onStop) } },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SavedTasks(state, actions, onEditTask, onStarted = onBack)
        }
    }
}

/**
 * New routine, at the top so a long list never hides it, then the saved routines (the robot's own
 * app calls them fixed-point tasks), each with START (it asks first). Tapping one opens the editor.
 * Why none can start goes once above the list; what is wrong with one, on its row.
 */
@Composable
internal fun SavedTasks(state: RemoteState, actions: RemoteActions, onEditTask: (String) -> Unit, onStarted: () -> Unit = {}) {
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var savingToRobot by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { onEditTask("") },
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("+  New routine", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
            RunFullRoute(state, actions, Modifier.weight(1f).height(52.dp), onStarted)
        }
        // One note for the row and the list: the full route's reason covers every routine's too.
        state.routeProblem?.let { TasksNote(it) }
    }
    if (state.tasks.any { it.startMinute != null }) NotificationsOffNote()
    if (state.tasks.isEmpty()) TasksNote("A routine is your own list of points, each with its UV time, run in order.")
    state.tasks.forEach { task ->
        TaskRow(
            task = task,
            fault = state.taskFault(task),
            canStart = state.taskProblem(task) == null,
            onStart = { confirming = task.id },
            onEdit = { onEditTask(task.id) },
            canDelete = state.taskRun?.task?.id != task.id,
            onDelete = { deleting = task.id },
            isDefault = state.defaultTaskId == task.id,
            onSetDefault = { actions.onSetDefaultTask(task.id) },
            onSaveToRobot = { savingToRobot = task.id }.takeIf { state.canSaveToRobot },
            robotSave = state.robotSave?.takeIf { it.taskId == task.id },
        )
    }

    state.tasks.firstOrNull { it.id == savingToRobot }?.let { task ->
        AlertDialog(
            onDismissRequest = { savingToRobot = null },
            title = { Text("Save ${task.name} to the robot?") },
            text = {
                Text(
                    "It stays on the robot after this phone disconnects, under \"Saved on this robot\", and can be started from the robot's screen. " +
                        "Saving it again updates it there. Deleting it on this phone leaves the robot's copy; deleting it on the robot deletes it here too.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    savingToRobot = null
                    actions.onSaveTaskToRobot(task.id)
                }) { Text("SAVE", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { savingToRobot = null }) { Text("Cancel") } },
        )
    }

    state.tasks.firstOrNull { it.id == deleting }?.let { task ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${task.name}?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        actions.onDeleteTask(task.id)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = RemoteTheme.status.danger),
                ) { Text("DELETE", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }

    state.tasks.firstOrNull { it.id == confirming }?.let { task ->
        RoutineStartDialog(state, actions, task, onDismiss = { confirming = null }, onStarted = onStarted)
    }
}

/** Reminders can't go up with the app's notifications off, and Android only asks once: this opens its settings. */
@Composable
private fun NotificationsOffNote() {
    val context = LocalContext.current
    var off by remember { mutableStateOf(false) }
    // Read again on coming back from the phone's settings.
    LifecycleResumeEffect(Unit) {
        off = !context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    if (off) {
        Panel(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClickLabel = "Open notification settings") {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    )
                },
            color = RemoteTheme.status.warnContainer,
        ) {
            Text(
                "Notifications are off, so routines can't remind you. Tap to turn them on.",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = RemoteTheme.status.warn,
            )
        }
    }
}

@Composable
private fun TaskRow(
    task: DisinfectionTask,
    fault: String?,
    canStart: Boolean,
    onStart: () -> Unit,
    onEdit: () -> Unit,
    canDelete: Boolean,
    onDelete: () -> Unit,
    isDefault: Boolean,
    onSetDefault: () -> Unit,
    /** Null: the robot can't keep it (not connected, or an older Robot Controller). */
    onSaveToRobot: (() -> Unit)? = null,
    robotSave: RobotSave? = null,
) {
    val status = RemoteTheme.status
    // Words on their own lines across the card, START under them: the name never has to squeeze.
    Panel {
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Top) {
            Column(
                Modifier
                    .weight(1f)
                    .clickable(onClickLabel = "Edit ${task.name}", onClick = onEdit),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(task.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                task.startMinute?.let {
                    Text(
                        "${task.repeat.text} at ${RoutineSchedule.timeText(it)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(taskSummary(task), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                fault?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = status.warn) }
                robotSave?.let {
                    Text(
                        it.text,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (it.sending) MaterialTheme.colorScheme.onSurfaceVariant else if (it.ok) status.goodText else status.warn,
                    )
                }
            }
            IconButton(onClick = onEdit) {
                Icon(painterResource(R.drawable.ic_tune), contentDescription = "Edit ${task.name}", modifier = Modifier.size(22.dp))
            }
            TextButton(onClick = onDelete, enabled = canDelete,
                colors = ButtonDefaults.textButtonColors(contentColor = status.danger)) {
                Text("Delete")
            }
        }
        // Default beside START, the same width on every card so the START buttons line up.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val slot = Modifier
                .width(DEFAULT_SLOT_WIDTH)
                .height(48.dp)
            if (isDefault) DefaultTag(slot) else OutlinedButton(
                onClick = onSetDefault,
                modifier = slot,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text("Set default", fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            Button(
                onClick = onStart,
                enabled = canStart,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("START", fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            }
        }
        if (onSaveToRobot != null) TextButton(
            onClick = onSaveToRobot,
            enabled = robotSave?.sending != true,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save to robot") }
    }
}

private val DEFAULT_SLOT_WIDTH = 124.dp

/** The default routine's mark, where the others have Set default: a state, so not a button. */
@Composable
private fun DefaultTag(modifier: Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_check),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "Default",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

// ---------------------------------------------------------------------- Tasks tab: the task under way

/**
 * The task under way: its name and how far along it is, the UV time at this stop, and its
 * controls: START NOW in a countdown, PAUSE or RESUME, and END TASK. What the robot is doing is
 * Right Now's, above, so it isn't said again here.
 */
@Composable
internal fun TaskRunCard(state: RemoteState, run: TaskRun, actions: RemoteActions) {
    val status = RemoteTheme.status
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    run.task.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    run.stop.point + if (run.task.rounds > 1) " · round ${run.round} of ${run.task.rounds}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("${run.number} of ${run.total}", style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace)
        }
        // How far along the whole task is, a step per stop.
        LinearProgressIndicator(
            progress = { (run.number - 1).toFloat() / run.total.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )

        val stage = run.stage
        when {
            stage == TaskStage.Disinfecting -> when (val uv = state.uv) {
                // The Robot Controller keeps its countdown whole: nothing to press here.
                is Uv.Countdown -> {}
                is Uv.On -> {
                    val total = (uv.until - uv.since).coerceAtLeast(1)
                    LinearProgressIndicator(
                        progress = { 1f - (state.uvLeftMs ?: 0L).toFloat() / total },
                        modifier = Modifier.fillMaxWidth(),
                        color = status.danger,
                        trackColor = status.dangerContainer,
                    )
                }
                else -> {}
            }
            else -> {}
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (stage == TaskStage.Paused) {
                Button(
                    onClick = actions.onResumeTask,
                    enabled = state.canResumeTask,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("RESUME", fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp) }
            } else {
                OutlinedButton(
                    onClick = actions.onPauseTask,
                    enabled = state.canPauseTask,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("PAUSE", fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp) }
            }
            Button(
                onClick = actions.onEndTask,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = status.stop, contentColor = Color.White),
            ) {
                Text("END TASK", fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            }
        }
    }
}

// ---------------------------------------------------------------------- Tasks tab: how the last one ended

/** How the last task ended, stop by stop, until dismissed. "Disinfected" means the planned time ran, nothing more. */
@Composable
private fun TaskReportCard(report: TaskReport) {
    val status = RemoteTheme.status
    val good = report.good
    Panel(color = if (good) status.goodContainer else status.warnContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(report.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${RoutineSchedule.dateText(RoutineSchedule.epochDay(report.at))}, ${RoutineSchedule.timeText(RoutineSchedule.minuteOfDay(report.at))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    report.detail,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (good) status.good else status.warn,
                )
                report.nextStep?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface) }
            }
        }
        val rounds = report.task.rounds > 1
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            report.results.forEach { r ->
                Row {
                    Text(
                        (if (rounds) "R${r.round}  " else "") + r.point + personPausesText(r.personPauses),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        when (r.outcome) {
                            StopOutcome.DONE -> if (report.task.lampsOff) "reached" else DriveController.clockText(r.uvMs)
                            StopOutcome.INTERRUPTED -> "stopped at ${DriveController.clockText(r.uvMs)}"
                            StopOutcome.SKIPPED -> "skipped"
                            StopOutcome.NOT_REACHED -> "not reached"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = if (r.outcome == StopOutcome.DONE) status.good else status.warn,
                    )
                }
            }
        }
    }
}

/** How the routines went, newest first: the points of each and what became of them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistoryPage(state: RemoteState, actions: RemoteActions, history: List<TaskReport>, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    expandedHeight = PAGE_BAR_HEIGHT,
                    navigationIcon = { PageNav(onBack) },
                    title = { PageTitle("Routine history") },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                StatusHeader(state, actions.onDismissAlert, readings = false)
            }
        },
        bottomBar = { AnimatedVisibility(state.active) { StopBar(actions.onStop) } },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (history.isEmpty()) TasksNote("No routines have run yet.")
            history.forEach { TaskReportCard(it) }
        }
    }
}

// ---------------------------------------------------------------------- the task editor

/**
 * A new routine ([original] null) or a saved one: its name, its points in order with the UV time
 * at each, the countdown, the rounds and what happens at the end. Points are the ones saved on
 * the robot's map (the Disinfection Points page adds them).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TaskEditorPage(
    state: RemoteState,
    actions: RemoteActions,
    original: DisinfectionTask?,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val status = RemoteTheme.status
    val others = state.tasks.filter { it.id != original?.id }.map { it.name }
    var name by rememberSaveable {
        mutableStateOf(original?.name ?: generateSequence(1) { it + 1 }.map { "Routine $it" }.first { it !in others })
    }
    var stops by rememberSaveable(stateSaver = StopsSaver) { mutableStateOf(original?.stops.orEmpty()) }
    var delay by rememberSaveable { mutableStateOf(original?.delaySeconds ?: state.uvSettings.delaySeconds) }
    var rounds by rememberSaveable { mutableStateOf(original?.rounds ?: 1) }
    var whenDone by rememberSaveable { mutableStateOf(original?.whenDone ?: WhenDone.CHARGER) }
    var startMinute by rememberSaveable { mutableStateOf(original?.startMinute) }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    var every by rememberSaveable { mutableStateOf(original?.repeat?.every ?: 1) }
    var unit by rememberSaveable { mutableStateOf(original?.repeat?.unit ?: RepeatUnit.DAYS) }
    var weekdays by rememberSaveable(stateSaver = WeekdaysSaver) { mutableStateOf(original?.repeat?.weekdays.orEmpty()) }
    // The day it counts from, once it has one: until then it follows the time picked (see firstDay).
    var chosenDay by rememberSaveable { mutableStateOf(original?.repeat?.startDay?.takeIf { it > 0 }) }
    var pickingDay by rememberSaveable { mutableStateOf(false) }
    val nowMs = System.currentTimeMillis()
    val startDay = chosenDay ?: RoutineSchedule.firstDay(startMinute ?: DEFAULT_START_MINUTE, nowMs)
    val repeat = Repeat(every, unit, weekdays, startDay).coerced()
    var deleting by rememberSaveable { mutableStateOf(false) }

    val points = state.points
    val loaded = (points as? Points.Loaded)?.list
    val clean = name.trim()
    val nameProblem = when {
        clean.isEmpty() -> "Enter a name."
        clean.length > DisinfectionTask.MAX_NAME -> "Use ${DisinfectionTask.MAX_NAME} characters or fewer."
        clean in others -> "A routine with this name already exists."
        else -> null
    }
    val canSave = nameProblem == null && stops.isNotEmpty()
    val running = original != null && state.taskRun?.task?.id == original.id

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    expandedHeight = PAGE_BAR_HEIGHT,
                    navigationIcon = { PageNav(onBack) },
                    title = { PageTitle(if (original == null) "New routine" else "Edit routine") },
                    actions = {
                        TextButton(
                            onClick = {
                                actions.onSaveTask(DisinfectionTask(original?.id ?: "", clean, stops, delay, rounds, whenDone, startMinute, repeat))
                                onBack()
                            },
                            enabled = canSave,
                        ) { Text("Save", fontWeight = FontWeight.Bold) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                StatusHeader(state, actions.onDismissAlert, readings = false)
            }
        },
        bottomBar = { AnimatedVisibility(state.active) { StopBar(actions.onStop) } },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Name") },
                singleLine = true,
                isError = nameProblem != null,
                supportingText = nameProblem?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )

            SectionLabel("Time of day")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = startMinute == null, onClick = { startMinute = null }, label = { Text("No set time") })
                FilterChip(
                    selected = startMinute != null,
                    onClick = { pickingTime = true },
                    label = { Text(startMinute?.let(RoutineSchedule::timeText) ?: "Set a time") },
                )
            }

            if (startMinute != null) {
                SectionLabel("Repeat")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = unit == RepeatUnit.DAYS && every == 1,
                        onClick = {
                            unit = RepeatUnit.DAYS
                            every = 1
                        },
                        label = { Text("Every day") },
                    )
                    FilterChip(
                        selected = unit == RepeatUnit.DAYS && every == 2,
                        onClick = {
                            unit = RepeatUnit.DAYS
                            every = 2
                        },
                        label = { Text("Every other day") },
                    )
                    FilterChip(
                        selected = unit == RepeatUnit.WEEKS && every == 1,
                        onClick = {
                            unit = RepeatUnit.WEEKS
                            every = 1
                            weekdays = repeat.copy(unit = RepeatUnit.WEEKS).coerced().weekdays
                        },
                        label = { Text("Every week") },
                    )
                }
                val most = if (unit == RepeatUnit.DAYS) Repeat.MAX_DAYS else Repeat.MAX_WEEKS
                val word = if (unit == RepeatUnit.DAYS) "day" else "week"
                Stepper(
                    text = if (every == 1) "Every $word" else "Every $every ${word}s",
                    onDown = { every-- },
                    downEnabled = every > 1,
                    onUp = { every++ },
                    upEnabled = every < most,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = unit == RepeatUnit.DAYS, onClick = {
                        unit = RepeatUnit.DAYS
                        every = every.coerceAtMost(Repeat.MAX_DAYS)
                    }, label = { Text("Days") })
                    FilterChip(selected = unit == RepeatUnit.WEEKS, onClick = {
                        unit = RepeatUnit.WEEKS
                        every = every.coerceAtMost(Repeat.MAX_WEEKS)
                        weekdays = repeat.copy(unit = RepeatUnit.WEEKS).coerced().weekdays
                    }, label = { Text("Weeks") })
                    AssistChip(onClick = { pickingDay = true }, label = { Text("From ${RoutineSchedule.dateText(startDay)}") })
                }
                if (unit == RepeatUnit.WEEKS) {
                    WeekdayPicker(repeat.weekdays) { weekdays = it }
                }
            }

            SectionLabel(
                if (stops.isEmpty()) "Points, in order"
                else "Points, in order · ${stops.sumOf { it.minutes } * rounds} min UV"
            )
            stops.forEachIndexed { i, stop ->
                StopRow(
                    number = i + 1,
                    stop = stop,
                    missing = loaded != null && loaded.none { it.name == stop.point },
                    onUp = if (i > 0) {
                        { stops = stops.toMutableList().also { it.add(i - 1, it.removeAt(i)) } }
                    } else null,
                    onRemove = { stops = stops.toMutableList().also { it.removeAt(i) } },
                    onMinutes = { m -> stops = stops.toMutableList().also { it[i] = stop.copy(minutes = m) } },
                )
            }

            SectionLabel("Add a point")
            when {
                loaded != null && loaded.isNotEmpty() -> FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    loaded.forEach { p ->
                        AssistChip(
                            onClick = { stops = stops + TaskStop(p.name, state.uvSettings.minutes) },
                            enabled = stops.size < DisinfectionTask.MAX_STOPS,
                            label = { Text("+ ${p.name}") },
                        )
                    }
                }
                loaded != null -> TasksNote("No points are saved on this robot's map yet.")
                points is Points.Failed -> TasksNote("Couldn't read the points. Check the robot is connected, then try again.")
                !state.connected -> TasksNote("Connect to the robot to see its points.")
                else -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            SectionLabel("Lamps come on after")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UV_DELAYS.forEach { d -> FilterChip(selected = delay == d, onClick = { delay = d }, label = { Text("$d s") }) }
            }

            SectionLabel("Rounds")
            Stepper(
                text = "$rounds",
                onDown = { rounds-- },
                downEnabled = rounds > 1,
                onUp = { rounds++ },
                upEnabled = rounds < DisinfectionTask.MAX_ROUNDS,
            )

            SectionLabel("When done")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WhenDone.entries.forEach { w -> FilterChip(selected = whenDone == w, onClick = { whenDone = w }, label = { Text(w.label) }) }
            }

            if (original != null) {
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { deleting = true },
                    enabled = !running,
                    colors = ButtonDefaults.textButtonColors(contentColor = status.danger),
                ) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Delete routine", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (pickingDay) {
        val today = RoutineSchedule.epochDay(nowMs)
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = startDay * DAY_MS,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis / DAY_MS >= today
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickingDay = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { chosenDay = (it / DAY_MS).toInt() }
                    pickingDay = false
                }) { Text("OK", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { pickingDay = false }) { Text("Cancel") } },
        ) { DatePicker(picker) }
    }

    if (pickingTime) {
        val picker = rememberTimePickerState(
            initialHour = (startMinute ?: DEFAULT_START_MINUTE) / 60,
            initialMinute = (startMinute ?: DEFAULT_START_MINUTE) % 60,
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            title = { Text("Time of day") },
            text = { TimePicker(picker) },
            confirmButton = {
                TextButton(onClick = {
                    startMinute = picker.hour * 60 + picker.minute
                    pickingTime = false
                }) { Text("OK", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("Cancel") } },
        )
    }

    if (deleting && original != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete ${original.name}?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        actions.onDeleteTask(original.id)
                        onBack()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = status.danger),
                ) { Text("DELETE", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}

private const val DEFAULT_START_MINUTE = 8 * 60
private const val DAY_MS = 24 * 60 * 60 * 1000L

private val WeekdaysSaver = Saver<Set<Int>, ArrayList<Int>>(save = { ArrayList(it) }, restore = { it.toSet() })

/** Monday to Sunday, as round buttons. At least one stays on: a week with no days never comes round. */
@Composable
private fun WeekdayPicker(selected: Set<Int>, onChange: (Set<Int>) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        RoutineSchedule.WEEKDAYS.forEachIndexed { i, day ->
            val on = i in selected
            Box(
                Modifier
                    .size(40.dp)
                    .background(
                        if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                        CircleShape,
                    )
                    .clip(CircleShape)
                    .selectable(selected = on, onClick = { if (!on) onChange(selected + i) else if (selected.size > 1) onChange(selected - i) })
                    .semantics { contentDescription = day },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    day.take(1),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * A routine's time has come. It only asks: the clock never starts UV, since someone has to say the
 * rooms are clear. Why it can't start right now shows here, and it can be started from Routines later.
 */
@Composable
internal fun RoutineDueDialog(state: RemoteState, task: DisinfectionTask, onAnswer: (Boolean) -> Unit) {
    val problem = state.taskProblem(task)
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Time for ${task.name}") },
        text = {
            Text(
                problem ?: "UV-C light burns skin and eyes. Make sure nobody is in the rooms on the route and the doors are closed.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }, enabled = problem == null) { Text("START", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text("Not now") } },
    )
}

/** Keeps the editor's unsaved stops across a dark-mode switch (the activity is recreated). */
private val StopsSaver = listSaver<List<TaskStop>, Any>(
    save = { list -> list.flatMap { listOf(it.point, it.minutes) } },
    restore = { flat -> flat.chunked(2).map { (point, minutes) -> TaskStop(point as String, minutes as Int) } },
)

/** One stop in the editor: its place, the point (flagged if the map lacks it), and its UV time. */
@Composable
private fun StopRow(
    number: Int,
    stop: TaskStop,
    missing: Boolean,
    onUp: (() -> Unit)?,
    onRemove: () -> Unit,
    onMinutes: (Int) -> Unit,
) {
    val status = RemoteTheme.status
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(28.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("$number", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stop.point, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (missing) Text("Not on this map", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = status.warn)
            }
            IconButton(onClick = { onUp?.invoke() }, enabled = onUp != null) {
                Text("↑", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = onRemove) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = "Remove ${stop.point}", modifier = Modifier.size(20.dp))
            }
        }
        Stepper(
            text = "${stop.minutes} min UV",
            onDown = { onMinutes(UV_MINUTE_STEPS.last { it < stop.minutes }) },
            downEnabled = stop.minutes > UV_MINUTE_STEPS.first(),
            onUp = { onMinutes(UV_MINUTE_STEPS.first { it > stop.minutes }) },
            upEnabled = stop.minutes < UV_MINUTE_STEPS.last(),
        )
    }
}

@Composable
private fun Stepper(text: String, onDown: () -> Unit, downEnabled: Boolean, onUp: () -> Unit, upEnabled: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onDown, enabled = downEnabled, shape = RoundedCornerShape(10.dp)) { Text("−", fontSize = 20.sp) }
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = onUp, enabled = upEnabled, shape = RoundedCornerShape(10.dp)) { Text("+", fontSize = 20.sp) }
    }
}

/** " · movement 2×" after a point whose lamps the robot paused; empty if it never did. */
internal fun personPausesText(n: Int): String = when (n) {
    0 -> ""
    1 -> " · movement seen"
    else -> " · movement $n×"
}
