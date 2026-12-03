package sk.glukoview.insulinlog.ui.export

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sk.glukoview.insulinlog.data.local.UserPreferences
import sk.glukoview.insulinlog.data.repository.CatalogRepository
import sk.glukoview.insulinlog.data.repository.DoctorExportFormat
import sk.glukoview.insulinlog.data.repository.DoctorExportMeta
import sk.glukoview.insulinlog.data.repository.DoseRepository
import sk.glukoview.insulinlog.data.repository.ExportRepository
import sk.glukoview.insulinlog.domain.ReportAnalytics
import sk.glukoview.insulinlog.ui.util.Formatters
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class DoctorShareUiState(
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val exportFile: File? = null,
    val presetDays: Long? = 14,
    val customFrom: LocalDate = LocalDate.now().minusDays(13),
    val customTo: LocalDate = LocalDate.now(),
    val useCustom: Boolean = false,
)

class DoctorShareViewModel(
    private val exportRepository: ExportRepository,
    private val catalogRepository: CatalogRepository,
    private val doseRepository: DoseRepository,
    private val preferences: UserPreferences,
) : ViewModel() {
    private val zone = ZoneId.systemDefault()
    private val _state = MutableStateFlow(DoctorShareUiState())
    val state: StateFlow<DoctorShareUiState> = _state.asStateFlow()

    fun selectPreset(days: Long) {
        _state.update {
            it.copy(
                presetDays = days,
                useCustom = false,
                customFrom = LocalDate.now(zone).minusDays(days - 1),
                customTo = LocalDate.now(zone),
                error = null,
                message = null,
            )
        }
    }

    fun enableCustom() {
        _state.update { it.copy(useCustom = true, presetDays = null, error = null) }
    }

    fun setCustomFrom(date: LocalDate) {
        _state.update { s ->
            val to = if (date.isAfter(s.customTo)) date else s.customTo
            s.copy(customFrom = date, customTo = to, useCustom = true, presetDays = null)
        }
    }

    fun setCustomTo(date: LocalDate) {
        _state.update { s ->
            val from = if (date.isBefore(s.customFrom)) date else s.customFrom
            s.copy(customTo = date, customFrom = from, useCustom = true, presetDays = null)
        }
    }

    /** Predvyplní rozsah (napr. aktuálny graf). */
    fun applyWindow(from: Instant, to: Instant) {
        val fromDay = from.atZone(zone).toLocalDate()
        val toDay = to.atZone(zone).toLocalDate()
        _state.update {
            it.copy(
                useCustom = true,
                presetDays = null,
                customFrom = fromDay,
                customTo = toDay,
            )
        }
    }

    fun export(format: DoctorExportFormat) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            runCatching {
                val s = _state.value
                val toDay = if (s.useCustom) s.customTo else LocalDate.now(zone)
                val fromDay = if (s.useCustom) {
                    s.customFrom
                } else {
                    LocalDate.now(zone).minusDays((s.presetDays ?: 14) - 1)
                }
                if (fromDay.isAfter(toDay)) {
                    error("Dátum od musí byť pred dátumom do.")
                }
                val from = Formatters.startOfDay(fromDay)
                val to = Formatters.endOfDay(toDay)
                val session = preferences.session.first()
                val profiles = catalogRepository.observeProfiles().first()
                val profileName = profiles.firstOrNull { it.id == session.profileId }?.name
                val doses = doseRepository.observeRecent(400).first()
                val insulins = catalogRepository.observeInsulins().first().associateBy { it.id }
                val routine = ReportAnalytics.routineBlurb(doses, insulins, zone)
                exportRepository.buildDoctorExport(
                    from = from,
                    to = to,
                    format = format,
                    meta = DoctorExportMeta(
                        profileName = profileName,
                        routineSummary = routine,
                    ),
                )
            }.onSuccess { result ->
                val nsPart = if (result.nightscoutOk) "CGM ${result.glucoseCount}" else "CGM nedostupné"
                val kind = if (format == DoctorExportFormat.PDF) "PDF" else "CSV"
                _state.update {
                    it.copy(
                        busy = false,
                        exportFile = result.file,
                        message = "$kind: ${result.doseCount} dávok, $nsPart — pripravené na zdieľanie.",
                    )
                }
            }.onFailure { e ->
                _state.update {
                    it.copy(busy = false, error = e.message ?: "Export zlyhal")
                }
            }
        }
    }

    fun clearExport() {
        _state.update { it.copy(exportFile = null) }
    }

    companion object {
        fun factory(
            exportRepository: ExportRepository,
            catalogRepository: CatalogRepository,
            doseRepository: DoseRepository,
            preferences: UserPreferences,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                DoctorShareViewModel(
                    exportRepository, catalogRepository, doseRepository, preferences,
                ) as T
        }
    }
}
