package sk.glukoview.insulinlog.ui.export

import android.app.DatePickerDialog
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import sk.glukoview.insulinlog.data.repository.DoctorExportFormat
import sk.glukoview.insulinlog.di.AppContainer
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun DoctorShareSheet(
    container: AppContainer,
    visible: Boolean,
    onDismiss: () -> Unit,
    presetFrom: Instant? = null,
    presetTo: Instant? = null,
) {
    if (!visible) return

    val vm: DoctorShareViewModel = viewModel(
        factory = DoctorShareViewModel.factory(
            container.exportRepository,
            container.catalogRepository,
            container.doseRepository,
            container.preferences,
        ),
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val dayFmt = DateTimeFormatter.ofPattern("d. M. yyyy")

    LaunchedEffect(presetFrom, presetTo, visible) {
        if (visible && presetFrom != null && presetTo != null) {
            vm.applyWindow(presetFrom, presetTo)
        }
    }

    LaunchedEffect(state.exportFile) {
        val file = state.exportFile ?: return@LaunchedEffect
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val mime = when {
            file.name.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
            else -> "text/csv"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export pre lekára"))
        vm.clearExport()
        onDismiss()
    }

    fun pickDate(current: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(
            context,
            { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
            current.year,
            current.monthValue - 1,
            current.dayOfMonth,
        ).show()
    }

    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        title = { Text("Zdieľať s lekárom") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "CGM sa stiahne z Nightscoutu on-demand a zlúči s dávkami. " +
                        "PDF obsahuje TIR, dennú tabuľku a hypo epizódy.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(7L, 14L, 30L).forEach { days ->
                        FilterChip(
                            selected = !state.useCustom && state.presetDays == days,
                            onClick = { vm.selectPreset(days) },
                            label = { Text("${days}d") },
                            enabled = !state.busy,
                        )
                    }
                    FilterChip(
                        selected = state.useCustom,
                        onClick = { vm.enableCustom() },
                        label = { Text("Vlastné") },
                        enabled = !state.busy,
                    )
                }
                if (state.useCustom) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { pickDate(state.customFrom, vm::setCustomFrom) },
                            enabled = !state.busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                        ) { Text("Od ${state.customFrom.format(dayFmt)}") }
                        OutlinedButton(
                            onClick = { pickDate(state.customTo, vm::setCustomTo) },
                            enabled = !state.busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                        ) { Text("Do ${state.customTo.format(dayFmt)}") }
                    }
                }
                state.message?.let {
                    Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.export(DoctorExportFormat.PDF) },
                enabled = !state.busy,
            ) { Text(if (state.busy) "Pripravujem…" else "PDF") }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = { vm.export(DoctorExportFormat.CSV) },
                    enabled = !state.busy,
                ) { Text("CSV") }
                TextButton(
                    onClick = onDismiss,
                    enabled = !state.busy,
                    modifier = Modifier.padding(start = 4.dp),
                ) { Text("Zrušiť") }
            }
        },
    )
}
