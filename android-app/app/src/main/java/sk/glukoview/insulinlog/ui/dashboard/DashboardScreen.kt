package sk.glukoview.insulinlog.ui.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import sk.glukoview.insulinlog.R
import sk.glukoview.insulinlog.di.AppContainer
import sk.glukoview.insulinlog.domain.ChartMetrics
import sk.glukoview.insulinlog.domain.GlucoseUnits
import sk.glukoview.insulinlog.domain.RoutinePatterns
import sk.glukoview.insulinlog.domain.RoutineSuggestion
import sk.glukoview.insulinlog.domain.UnloggedDropHint
import sk.glukoview.insulinlog.ui.components.DoseRow
import sk.glukoview.insulinlog.ui.export.DoctorShareSheet
import sk.glukoview.insulinlog.ui.util.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    container: AppContainer,
    onOpenDose: (String) -> Unit,
    onAddDose: () -> Unit = {},
    onOpenChart: () -> Unit = {},
    onOpenFamilyNotes: () -> Unit = {},
    onOpenBodyMap: () -> Unit = {},
) {
    val vm: DashboardViewModel = viewModel(
        factory = DashboardViewModel.factory(
            container.doseRepository,
            container.catalogRepository,
            container.syncRepository,
            container.nightscout,
            container.preferences,
        ),
    )
    val state by vm.state.collectAsStateWithLifecycle()
    var showShare by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshGlucose()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DoctorShareSheet(
        container = container,
        visible = showShare,
        onDismiss = { showShare = false },
    )

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text("GlukoView Inzulín")
                    state.profileName?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            actions = {
                IconButton(onClick = onOpenFamilyNotes) {
                    Icon(
                        Icons.Default.EditNote,
                        contentDescription = stringResource(R.string.family_notes),
                    )
                }
                IconButton(onClick = onOpenBodyMap) {
                    Icon(
                        Icons.Default.Map,
                        contentDescription = stringResource(R.string.body_map),
                    )
                }
                IconButton(onClick = { showShare = true }) {
                    Icon(Icons.Default.Share, contentDescription = stringResource(R.string.share_with_doctor))
                }
                IconButton(onClick = vm::refresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Obnoviť")
                }
            },
        )

        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = vm::refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        HomeShortcutsRow(
                            onOpenFamilyNotes = onOpenFamilyNotes,
                            onOpenBodyMap = onOpenBodyMap,
                        )
                    }
                    item {
                        GlucoseIobCard(state)
                    }
                    item {
                        TodaySummaryCard(state, onOpenChart, onShare = { showShare = true })
                    }
                    if (state.todayTir != null || state.weekTir != null) {
                        item { TirSummaryCard(state) }
                    }
                    state.routineBlurb?.let { blurb ->
                        item {
                            Text(
                                text = blurb,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (state.basalReminder) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                            ) {
                                Text(
                                    text = stringResource(R.string.basal_reminder),
                                    modifier = Modifier.padding(14.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                    state.unloggedDrop?.let { drop ->
                        item {
                            UnloggedDropCard(
                                hint = drop,
                                onLog = onAddDose,
                                onDismiss = { vm.dismissUnloggedDrop(drop.key) },
                            )
                        }
                    }
                    if (state.missingRoutines.isNotEmpty()) {
                        item {
                            MissingRoutineCard(
                                tips = state.missingRoutines,
                                insulins = state.insulins,
                                onLog = onAddDose,
                                onDismissOne = vm::dismissMissingRoutine,
                                onDismissAllToday = vm::dismissAllMissingRoutinesToday,
                            )
                        }
                    }
                    state.lastDose?.let { last ->
                        item {
                            LastDoseCard(state, last)
                        }
                    }
                    item {
                        Text(
                            text = stringResource(R.string.today_doses),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    if (state.todayDoses.isEmpty()) {
                        item {
                            Text(
                                text = "Dnes zatiaľ žiadny záznam.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(state.todayDoses, key = { it.uuid }) { dose ->
                            DoseRow(
                                dose = dose,
                                insulin = state.insulins[dose.insulinId],
                                scene = dose.sceneId?.let { state.scenes[it] },
                                profile = state.profiles[dose.profileId],
                                onClick = { onOpenDose(dose.uuid) },
                            )
                        }
                    }
                    item { Box(Modifier.height(72.dp)) }
                }
            }
        }
    }
}

@Composable
private fun GlucoseIobCard(state: DashboardUiState) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = stringResource(R.string.glucose),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            val g = state.glucose
            if (g != null) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = g.valueLabel,
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = g.trendArrow,
                        fontSize = 32.sp,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Column(modifier = Modifier.padding(bottom = 10.dp)) {
                        Text(g.unitLabel, style = MaterialTheme.typography.bodyMedium)
                        Text(g.ageLabel, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                val delta = g.deltaLabel
                if (delta != null) {
                    Text(
                        text = "$delta · ${g.trendLabel}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                }
            } else {
                Text(
                    text = state.error ?: "Nightscout nie je nastavený",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Box(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                        RoundedCornerShape(12.dp),
                    )
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.iob), style = MaterialTheme.typography.titleMedium)
                Text(
                    text = Formatters.units(state.iob),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun HomeShortcutsRow(
    onOpenFamilyNotes: () -> Unit,
    onOpenBodyMap: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.home_shortcuts),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onOpenFamilyNotes,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Default.EditNote, contentDescription = null)
                Text(
                    text = "  ${stringResource(R.string.family_notes)}",
                    maxLines = 1,
                )
            }
            Button(
                onClick = onOpenBodyMap,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Default.Map, contentDescription = null)
                Text(
                    text = "  ${stringResource(R.string.body_map)}",
                    maxLines = 1,
                )
            }
        }
        Text(
            text = stringResource(R.string.home_shortcuts_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TodaySummaryCard(
    state: DashboardUiState,
    onOpenChart: () -> Unit,
    onShare: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.today_summary), style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("Bolus", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        Formatters.units(state.todayBolus),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Bazál", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        Formatters.units(state.todayBasal),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            OutlinedButton(
                onClick = onOpenChart,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ShowChart, contentDescription = null)
                Text(
                    text = stringResource(R.string.open_chart),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            OutlinedButton(
                onClick = onShare,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                Icon(Icons.Default.Share, contentDescription = null)
                Text(
                    text = stringResource(R.string.share_with_doctor),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun TirSummaryCard(state: DashboardUiState) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.tir_summary), style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TirColumn("Dnes", state.todayTir)
                TirColumn("7 dní", state.weekTir)
            }
        }
    }
}

@Composable
private fun TirColumn(title: String, metrics: ChartMetrics?) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = metrics?.timeInRangePct?.let { String.format("%.0f%%", it) } ?: "—",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        val below = metrics?.belowPct
        val above = metrics?.abovePct
        if (below != null && above != null) {
            Text(
                text = "pod ${String.format("%.0f%%", below)} · nad ${String.format("%.0f%%", above)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UnloggedDropCard(
    hint: UnloggedDropHint,
    onLog: () -> Unit,
    onDismiss: () -> Unit,
) {
    val unitLabel = if (hint.unit.name == "MMOL") "mmol/L" else "mg/dL"
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.unlogged_drop_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(
                    R.string.unlogged_drop_body,
                    GlucoseUnits.format(hint.dropAmount, hint.unit),
                    unitLabel,
                    Formatters.localTime(hint.toAt),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onLog, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(R.string.unlogged_drop_log))
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.unlogged_drop_dismiss))
                }
            }
        }
    }
}

@Composable
private fun MissingRoutineCard(
    tips: List<RoutineSuggestion>,
    insulins: Map<Long, sk.glukoview.insulinlog.domain.InsulinType>,
    onLog: () -> Unit,
    onDismissOne: (String) -> Unit,
    onDismissAllToday: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.routine_missing_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = stringResource(R.string.routine_missing_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
            )
            tips.forEach { tip ->
                val insulinName = insulins[tip.insulinId]?.name ?: "inzulín"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.routine_missing_line,
                            RoutinePatterns.formatClock(tip.typicalMinuteOfDay),
                            Formatters.units(tip.typicalUnits),
                            insulinName,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onDismissOne(tip.key) }) {
                        Text(stringResource(R.string.routine_dismiss_one))
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onLog,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(stringResource(R.string.routine_log_now))
                }
                TextButton(onClick = onDismissAllToday) {
                    Text(stringResource(R.string.routine_not_today))
                }
            }
        }
    }
}

@Composable
private fun LastDoseCard(state: DashboardUiState, last: sk.glukoview.insulinlog.domain.DoseRecord) {
    val insulin = state.insulins[last.insulinId]
    val scene = last.sceneId?.let { state.scenes[it] }
    val profile = state.profiles[last.profileId]
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(stringResource(R.string.last_dose), style = MaterialTheme.typography.labelLarge)
            Text(
                text = buildString {
                    append(Formatters.units(last.units))
                    append(" ")
                    append(insulin?.name ?: "inzulín")
                    scene?.let { append(" – "); append(it.name) }
                    append(", ")
                    append(Formatters.relative(last.administeredAt))
                    profile?.let { append(", podal: "); append(it.name) }
                },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
