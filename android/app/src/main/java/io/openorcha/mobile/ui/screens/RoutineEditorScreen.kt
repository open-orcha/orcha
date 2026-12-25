package io.openorcha.mobile.ui.screens

/* Create / edit a routine (web pages/routines/RoutineDialog.tsx): task title, description,
   definition of done, assignee, priority, schedule presets or a custom cron validated live
   by the server preview (plain English + next runs), timezone, skip-if-open, enabled. */

import io.openorcha.mobile.ui.components.KeepInList
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.ui.semantics.contentDescription
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LEmptyState
import io.openorcha.mobile.ui.components.LRow
import io.openorcha.mobile.ui.icons.OrchaIcons
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.ProjectApi
import io.openorcha.mobile.data.RoutineDetailDto
import io.openorcha.mobile.data.SchedulePreviewResponse
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.RoutineCopy
import io.openorcha.mobile.domain.RoutineSchedule
import io.openorcha.mobile.domain.ScheduleForm
import io.openorcha.mobile.domain.SchedulePreset
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LChip
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSegmented
import io.openorcha.mobile.ui.components.LSize
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.OrchaField
import io.openorcha.mobile.ui.components.lPrimaryFill
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.TimeZone

/** Preset priority values offered as chips on the routine editor. */
/** The web's routine priority buckets (`PRIORITY_BUCKETS`; iPhone RoutineScheduleUx.priorities). */
internal val ROUTINE_PRIORITY_PRESETS: List<Pair<Int, String>> = listOf(
    1 to "Urgent",
    10 to "High",
    100 to "Normal",
    200 to "Low",
)

/** Returns [priority] when it is not one of the preset chips so the editor keeps and shows it as Custom. */
internal fun customRoutinePriority(priority: Int): Int? =
    priority.takeIf { v -> ROUTINE_PRIORITY_PRESETS.none { it.first == v } }

internal fun routinePrioritySummary(priority: Int): String =
    (ROUTINE_PRIORITY_PRESETS.firstOrNull { it.first == priority }?.second ?: "Custom") + " · P$priority"

/** An AI agent the routine can be assigned to (id + alias). */
data class RoutineAssignee(val id: String, val alias: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutineEditorScreen(
    container: StoredContainer,
    /** null = create; else the routine id being edited (its fields load from the server). */
    routineId: String?,
    agents: List<RoutineAssignee>,
    onClose: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val p = Orcha.palette
    val scope = rememberCoroutineScope()
    val deviceZone = remember { TimeZone.getDefault().id }
    var loaded by remember { mutableStateOf<RoutineDetailDto?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var dod by remember { mutableStateOf("") }
    var assignee by remember { mutableStateOf<String?>(null) }
    var priority by remember { mutableStateOf(100) }
    var savedCustomPriority by remember { mutableStateOf<Int?>(null) }
    var form by remember { mutableStateOf(ScheduleForm()) }
    var tz by remember { mutableStateOf(deviceZone) }
    var skipIfOpen by remember { mutableStateOf(true) }
    var enabled by remember { mutableStateOf(true) }
    var preview by remember { mutableStateOf<SchedulePreviewResponse?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onClose)

    var loadTick by remember { mutableStateOf(0) }
    LaunchedEffect(routineId, loadTick) {
        val rid = routineId ?: return@LaunchedEffect
        loadError = null
        runCatching { ProjectApi.routine(container.baseUrl, rid) }
            .onSuccess { r ->
                loaded = r
                title = r.title; description = r.description.orEmpty(); dod = r.definitionOfDone
                assignee = r.assigneeAgentId
                priority = r.priority
                savedCustomPriority = customRoutinePriority(r.priority)
                form = RoutineSchedule.fromCron(r.cron); tz = r.timezone
                skipIfOpen = r.skipIfOpen; enabled = r.enabled
            }
            .onFailure { loadError = routineErrorText(it) }
    }

    val cron = RoutineSchedule.toCron(form)
    // Server preview as the user edits (debounced); it's the authority on validity.
    LaunchedEffect(cron, tz) {
        delay(300)
        preview = if (!RoutineSchedule.looksLikeCron(cron)) {
            SchedulePreviewResponse(valid = false, error = "Use 5 fields: minute hour day-of-month month day-of-week.")
        } else {
            runCatching { ProjectApi.previewSchedule(container.baseUrl, container.id, cron, tz) }.getOrNull()
        }
    }

    val editing = routineId != null
    val ready = !editing || loaded != null
    val canSubmit = ready && !busy && title.isNotBlank() && dod.isNotBlank() && preview?.valid != false

    fun submit() {
        if (!canSubmit) return
        busy = true; error = null
        val body = buildJsonObject {
            put("title", title.trim())
            put("description", description.trim().ifBlank { null }?.let { JsonPrimitive(it) } ?: JsonNull)
            put("definition_of_done", dod.trim())
            put("assignee_agent_id", assignee?.let { JsonPrimitive(it) } ?: JsonNull)
            put("priority", priority)
            put("cron", cron)
            put("timezone", tz)
            put("enabled", enabled)
            put("skip_if_open", skipIfOpen)
        }
        scope.launch {
            runCatching {
                if (routineId == null) ProjectApi.createRoutine(container.baseUrl, container.id, container.humanAgentId, body)
                else ProjectApi.updateRoutine(container.baseUrl, routineId, container.humanAgentId, body)
            }.onSuccess {
                onSaved(if (editing) "Routine saved." else "Routine created.")
            }.onFailure {
                error = "Couldn't save the routine — " + routineErrorText(it) + "."
            }
            busy = false
        }
    }

    // At the largest text sizes the Save button moves to a bottom bar so it never covers the title (owed item).
    val bigText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
    val saveLabel = if (busy) "Saving…" else if (editing) "Save routine" else "Create routine"
    Scaffold(
        containerColor = p.bg,
        topBar = {
            LTopBar(title = if (editing) "Edit routine" else "New routine", onBack = onClose, backIsClose = true) {
                if (!bigText) {
                    LButton(
                        saveLabel, ::submit, kind = LButtonKind.Primary, size = LSize.Small, enabled = canSubmit,
                        modifier = Modifier.padding(end = LSpace.s),
                    )
                }
            }
        },
        bottomBar = {
            if (bigText) {
                Column(Modifier.background(p.bg).navigationBarsPadding().imePadding()) {
                    LDivider()
                    LButton(
                        saveLabel, ::submit, kind = LButtonKind.Primary, enabled = canSubmit,
                        modifier = Modifier.fillMaxWidth().padding(LSpace.l),
                    )
                }
            }
        },
    ) { padding ->
        // A routine that cannot load shows an error page with Try again, not an empty form (iPhone).
        if (routineId != null && loaded == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                val err = loadError
                if (err != null) {
                    LEmptyState(
                        icon = OrchaIcons.WarningAmber, title = "Couldn't load the routine",
                        message = err.replaceFirstChar { it.uppercase() } + ".",
                        actionTitle = "Try again", onAction = { loadTick++ },
                    )
                } else {
                    Text("Loading routine…", style = ltype(LType.Meta), color = p.muted)
                }
            }
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding(),
            contentPadding = PaddingValues(LSpace.l),
            verticalArrangement = Arrangement.spacedBy(LSpace.l),
        ) {
            item {
                OrchaField(
                    title, { title = it }, label = "Task title", placeholder = "Weekly dependency audit — {{date}}", maxLines = 2,
                    supporting = "Use {{date}}, {{time}} or {{weekday}} in the title, description or definition of done — they're filled in with the run's date in the routine's timezone.",
                )
            }
            item {
                OrchaField(description, { description = it }, label = "Description", placeholder = "What should happen each time", minLines = 2)
            }
            item {
                OrchaField(dod, { dod = it }, label = "Definition of done", placeholder = "How a reviewer knows it's finished", minLines = 2)
            }
            item {
                LSection("Assignee") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(LSpace.s), verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                        LChip("Unassigned", selected = assignee == null, onClick = { assignee = null })
                        agents.forEach { a -> LChip(a.alias, selected = assignee == a.id, onClick = { assignee = a.id }) }
                        val gone = assignee?.takeIf { id -> agents.none { it.id == id } }
                        if (gone != null) LChip((loaded?.assigneeAlias ?: "unknown agent") + " (retired)", selected = true, onClick = {})
                    }
                    if (assignee == null) Text("Unassigned — normal assignment", style = ltype(LType.Meta), color = p.muted)
                }
            }
            item {
                RoutinePrioritySelector(
                    priority = priority,
                    customPriority = savedCustomPriority,
                    onChange = { priority = it },
                )
            }
            item {
                LSection("Schedule") {
                    LSegmented(
                        options = SchedulePreset.entries.map { it to it.label },
                        selection = form.preset,
                        onSelect = { pr -> form = form.copy(preset = pr, cron = if (pr == SchedulePreset.Custom) RoutineSchedule.toCron(form) else form.cron) },
                    )
                    Column(Modifier.padding(top = LSpace.s), verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                        when (form.preset) {
                            SchedulePreset.Hourly -> MinuteStepper(form.minute) { form = form.copy(minute = it) }
                            SchedulePreset.Weekly -> ChipLine("On", listOf(1, 2, 3, 4, 5, 6, 0).map { it to RoutineSchedule.DAY_NAMES[it].take(3) }, form.weekday) { form = form.copy(weekday = it) }
                            SchedulePreset.Monthly -> ChipLine("On day", (1..28).map { it to it.toString() }, form.monthDay) { form = form.copy(monthDay = it) }
                            else -> Unit
                        }
                        if (form.preset != SchedulePreset.Hourly && form.preset != SchedulePreset.Custom) {
                            OrchaField(form.time, { form = form.copy(time = it) }, label = "At (24-hour, HH:MM)", placeholder = "09:00", maxLines = 1)
                        }
                        if (form.preset == SchedulePreset.Custom) {
                            OrchaField(
                                form.cron, { form = form.copy(cron = it) }, label = "Cron", placeholder = "minute hour day month weekday", maxLines = 1,
                                supporting = "5 fields on the local clock: minute hour day-of-month month day-of-week. At most one run every 15 minutes.",
                            )
                        }
                        // Every time zone the phone knows (iPhone TimeZone.knownTimeZoneIdentifiers), in a searchable list.
                        RoutineZonePicker(tz, deviceZone) { tz = it }
                        val pv = preview
                        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                            when {
                                pv == null -> Text("Checking schedule…", style = ltype(LType.Meta), color = p.muted)
                                !pv.valid -> Text(pv.error ?: "That schedule isn't valid.", style = ltype(LType.Meta), color = p.danger)
                                else -> {
                                    Text(pv.scheduleText ?: "", style = ltype(LType.BodyEmph), color = p.text)
                                    if (pv.nextRuns.isNotEmpty()) {
                                        Text(
                                            "Next: " + pv.nextRuns.mapNotNull { RoutineCopy.formatInZone(it, tz) }.joinToString(" · "),
                                            style = ltype(LType.Meta), color = p.text2,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { ProjectCheckRow("Skip a run while the previous task is still open", skipIfOpen) { skipIfOpen = it } }
            item { ProjectCheckRow("Enabled", enabled) { enabled = it } }
            item {
                Text(
                    "Each run creates a normal task as you — plan approval, verification and autonomy rules apply as usual.",
                    style = ltype(LType.Meta), color = p.muted,
                )
            }
            error?.let { item { Text(it, style = ltype(LType.Body), color = p.danger, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutinePrioritySelector(
    priority: Int,
    customPriority: Int?,
    onChange: (Int) -> Unit,
) {
    val p = Orcha.palette
    val shownCustom = customPriority ?: customRoutinePriority(priority)
    LSection("Priority", trailing = {
        Text(routinePrioritySummary(priority), style = ltype(LType.Meta), color = p.faint)
    }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(LSpace.s), verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
            ROUTINE_PRIORITY_PRESETS.forEach { (value, label) ->
                LChip(label, selected = priority == value, onClick = { onChange(value) })
            }
            if (shownCustom != null) {
                LChip("Custom ($shownCustom)", selected = priority == shownCustom, onClick = { onChange(shownCustom) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChipLine(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = ltype(LType.Meta), color = Orcha.palette.muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (v, t) -> LChip(t, selected = v == selected, onClick = { onSelect(v) }) }
        }
    }
}

@Composable
internal fun ProjectCheckRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = Orcha.palette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LSpace.s),
    ) {
        Checkbox(
            checked = checked, onCheckedChange = null, enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = p.lPrimaryFill, uncheckedColor = p.border2),
        )
        Text(label, style = ltype(LType.Body), color = if (enabled) p.text else p.muted)
    }
}

/** "At minute N" with minus and plus, every minute 0-59 (iPhone Stepper). */
@Composable
internal fun MinuteStepper(minute: Int, onChange: (Int) -> Unit) {
    val p = Orcha.palette
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
        Text("At minute $minute", style = ltype(LType.Body), color = p.text, modifier = Modifier.weight(1f))
        LButton("−", { onChange(minute - 1) }, kind = LButtonKind.Secondary, size = LSize.Small, enabled = minute > 0,
            modifier = Modifier.semantics { contentDescription = "One minute earlier" })
        LButton("+", { onChange(minute + 1) }, kind = LButtonKind.Secondary, size = LSize.Small, enabled = minute < 59,
            modifier = Modifier.semantics { contentDescription = "One minute later" })
    }
}

/** All zone ids the phone knows, UTC first, the saved zone kept even when unknown (iPhone `zones`). */
internal fun routineZones(saved: String, known: List<String> = TimeZone.getAvailableIDs().toList()): List<String> {
    val all = if ("UTC" in known) known else listOf("UTC") + known
    return if (saved in all) all else listOf(saved) + all
}

/** The zone as a field; a tap opens a searchable list of every zone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoutineZonePicker(zone: String, deviceZone: String, onPick: (String) -> Unit) {
    val p = Orcha.palette
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    LRow(
        title = zone.replace('_', ' '),
        subtitle = "Timezone" + if (zone == deviceZone) " · this phone" else "",
        onClick = { open = true },
        trailing = { Icon(OrchaIcons.ChevronRight, null, tint = p.faint, modifier = Modifier.size(16.dp)) },
    )
    if (open) {
        val zones = remember(zone) { routineZones(zone) }
        val shown = zones.filter { query.isBlank() || it.replace('_', ' ').contains(query.trim(), ignoreCase = true) }
        KeepInList()
        ModalBottomSheet(onDismissRequest = { open = false; query = "" }, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.raised) {
            Column(Modifier.padding(horizontal = LSpace.l)) {
                OrchaField(query, { query = it }, label = "Search time zones", placeholder = "Europe/Berlin", maxLines = 1)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    items(shown, key = { it }) { z ->
                        LRow(
                            title = z.replace('_', ' '),
                            subtitle = if (z == deviceZone) "This phone" else null,
                            onClick = { onPick(z); open = false; query = "" },
                            trailing = if (z == zone) ({ Icon(OrchaIcons.Check, "Selected", tint = p.accent, modifier = Modifier.size(16.dp)) }) else null,
                        )
                    }
                }
            }
        }
    }
}
