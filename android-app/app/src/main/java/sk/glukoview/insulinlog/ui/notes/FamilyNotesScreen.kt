package sk.glukoview.insulinlog.ui.notes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import sk.glukoview.insulinlog.data.repository.FamilyNotesRepository
import sk.glukoview.insulinlog.di.AppContainer
import sk.glukoview.insulinlog.domain.FamilyNote

data class FamilyNotesUiState(
    val notes: List<FamilyNote> = emptyList(),
)

class FamilyNotesViewModel(
    private val repo: FamilyNotesRepository,
) : ViewModel() {
    val state: StateFlow<FamilyNotesUiState> = repo.observeNotes()
        .map { FamilyNotesUiState(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FamilyNotesUiState())

    init {
        viewModelScope.launch { repo.ensureSeeded() }
    }

    fun save(note: FamilyNote) {
        viewModelScope.launch { repo.save(note) }
    }

    companion object {
        fun factory(repo: FamilyNotesRepository) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                FamilyNotesViewModel(repo) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FamilyNotesScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val vm: FamilyNotesViewModel = viewModel(
        factory = FamilyNotesViewModel.factory(container.familyNotesRepository),
    )
    val state by vm.state.collectAsStateWithLifecycle()
    var editingId by remember { mutableStateOf<Long?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Poznámky") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Späť")
                }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Rodinná ťaháčka — typické SJ / g podľa jedla (napr. pre dcéru). " +
                    "Jednoducho upraviteľné; nie je to denník jedál ani dávkovací poradca.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.notes.forEach { note ->
                if (editingId == note.localId) {
                    NoteEditor(
                        note = note,
                        onCancel = { editingId = null },
                        onSave = {
                            vm.save(it)
                            editingId = null
                        },
                    )
                } else {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { editingId = note.localId },
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(note.title, style = MaterialTheme.typography.titleMedium)
                            val carbs = listOfNotNull(
                                note.carbsSj?.let { "SJ $it" },
                                note.carbsGrams?.let { "${it}g" },
                            ).joinToString(" · ")
                            if (carbs.isNotBlank()) {
                                Text(carbs, style = MaterialTheme.typography.bodyLarge)
                            } else {
                                Text(
                                    "Ťukni a doplň SJ / g",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            note.bodyText?.takeIf { it.isNotBlank() }?.let {
                                Spacer(Modifier.height(4.dp))
                                Text(it, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun NoteEditor(
    note: FamilyNote,
    onCancel: () -> Unit,
    onSave: (FamilyNote) -> Unit,
) {
    var title by remember(note.localId) { mutableStateOf(note.title) }
    var sj by remember(note.localId) { mutableStateOf(note.carbsSj?.toString().orEmpty()) }
    var grams by remember(note.localId) { mutableStateOf(note.carbsGrams?.toString().orEmpty()) }
    var body by remember(note.localId) { mutableStateOf(note.bodyText.orEmpty()) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Názov") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = sj,
                    onValueChange = { sj = it },
                    label = { Text("SJ") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = grams,
                    onValueChange = { grams = it },
                    label = { Text("g") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            OutlinedTextField(
                value = body,
                onValueChange = { body = it },
                label = { Text("Poznámka (voliteľné)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onCancel) { Text("Zrušiť") }
                Button(
                    onClick = {
                        onSave(
                            note.copy(
                                title = title,
                                carbsSj = sj.replace(',', '.').toDoubleOrNull(),
                                carbsGrams = grams.replace(',', '.').toDoubleOrNull(),
                                bodyText = body,
                            ),
                        )
                    },
                ) { Text("Uložiť") }
            }
        }
    }
}
