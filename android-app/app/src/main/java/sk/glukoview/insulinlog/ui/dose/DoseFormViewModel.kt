package sk.glukoview.insulinlog.ui.dose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sk.glukoview.insulinlog.data.local.UserPreferences
import sk.glukoview.insulinlog.data.nightscout.NightscoutClient
import sk.glukoview.insulinlog.data.repository.CatalogRepository
import sk.glukoview.insulinlog.data.repository.DoseRepository
import sk.glukoview.insulinlog.data.repository.FamilyNotesRepository
import sk.glukoview.insulinlog.data.repository.SyncRepository
import sk.glukoview.insulinlog.domain.DoseRecord
import sk.glukoview.insulinlog.domain.DuplicateBolusChecker
import sk.glukoview.insulinlog.domain.DuplicateBolusWarning
import sk.glukoview.insulinlog.domain.FamilyNote
import sk.glukoview.insulinlog.domain.GlucoseUnit
import sk.glukoview.insulinlog.domain.GlucoseUnits
import sk.glukoview.insulinlog.domain.InjectionSite
import sk.glukoview.insulinlog.domain.InsulinType
import sk.glukoview.insulinlog.domain.NightscoutGlucosePicker
import sk.glukoview.insulinlog.domain.NightscoutReading
import sk.glukoview.insulinlog.domain.Profile
import sk.glukoview.insulinlog.domain.RoutinePatterns
import sk.glukoview.insulinlog.domain.RoutineSuggestion
import sk.glukoview.insulinlog.domain.Scene
import sk.glukoview.insulinlog.domain.SceneSelection
import sk.glukoview.insulinlog.ui.util.Formatters
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class DoseFormUiState(
    val loading: Boolean = true,
    val saving: Boolean = false,
    val isEdit: Boolean = false,
    val uuid: String = "",
    val insulins: List<InsulinType> = emptyList(),
    val scenes: List<Scene> = emptyList(),
    val injectionSites: List<InjectionSite> = emptyList(),
    val profiles: Map<Long, Profile> = emptyMap(),
    val selectedInsulinId: Long? = null,
    val selectedSceneId: Long? = null,
    /** true = používateľ / load / repeat už nastavil scénu (aj na null = Bez scény). */
    val sceneUserSet: Boolean = false,
    val unitsText: String = "1",
    val administeredAt: Instant = Instant.now(),
    val glucoseText: String = "",
    val glucoseUnit: GlucoseUnit = GlucoseUnit.MMOL,
    val glucoseTrend: String? = null,
    /** Popis zdroja G z NS (aktuálne / spätne k času dávky). */
    val glucoseSourceHint: String? = null,
    val carbsSjText: String = "",
    val carbsGramsText: String = "",
    val injectionSite: String? = null,
    val currentInjectionSite: String? = null,
    val note: String = "",
    val profileId: Long? = null,
    val warning: DuplicateBolusWarning? = null,
    val pendingSaveAfterWarning: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
    val existingDoses: List<DoseRecord> = emptyList(),
    /** Posledných 10 dávok (celá rodina) na rýchle opakovanie. */
    val recentForRepeat: List<DoseRecord> = emptyList(),
    /** Návrhy podľa histórie (pracovný deň / víkend + čas). */
    val routineSuggestions: List<RoutineSuggestion> = emptyList(),
    /** Poznámky s vyplnenými SJ/g — rýchle predvyplnenie sacharidov. */
    val familyNoteTips: List<FamilyNote> = emptyList(),
    val glucoseRefreshing: Boolean = false,
)

class DoseFormViewModel(
    private val editUuid: String?,
    private val doseRepository: DoseRepository,
    private val catalogRepository: CatalogRepository,
    private val syncRepository: SyncRepository,
    private val nightscout: NightscoutClient,
    private val preferences: UserPreferences,
    private val familyNotesRepository: FamilyNotesRepository,
) : ViewModel() {
    private val _form = MutableStateFlow(DoseFormUiState(uuid = editUuid ?: UUID.randomUUID().toString(), isEdit = editUuid != null))

    private data class CatalogBundle(
        val insulins: List<InsulinType>,
        val scenes: List<Scene>,
        val sites: List<InjectionSite>,
        val profiles: List<Profile>,
        val doses: List<DoseRecord>,
        val currentSite: String?,
    )

    private val zone = ZoneId.systemDefault()

    val state: StateFlow<DoseFormUiState> = combine(
        _form,
        combine(
            catalogRepository.observeInsulins(),
            catalogRepository.observeScenes(),
            catalogRepository.observeInjectionSites(),
            catalogRepository.observeProfiles(),
            combine(
                // Viac histórie = spoľahlivejšie rutinné vzory (±56 dní).
                doseRepository.observeRecent(600),
                catalogRepository.observeSettings(),
                familyNotesRepository.observeNotes(),
            ) { doses, settings, notes -> Triple(doses, settings?.currentInjectionSite, notes) },
        ) { insulins, scenes, sites, profiles, doseSiteNotes ->
            CatalogBundle(
                insulins, scenes, sites, profiles, doseSiteNotes.first, doseSiteNotes.second,
            ) to doseSiteNotes.third
        },
    ) { form, catalogAndNotes ->
        val (catalog, notes) = catalogAndNotes
        val sceneId = SceneSelection.resolve(
            selectedSceneId = form.selectedSceneId,
            sceneUserSet = form.sceneUserSet,
            isEdit = form.isEdit,
            firstSceneId = catalog.scenes.firstOrNull()?.id,
        )
        val routine = if (form.isEdit) {
            emptyList()
        } else {
            RoutinePatterns.suggestionsForTime(
                doses = catalog.doses,
                at = form.administeredAt,
                zone = zone,
            )
        }
        val noteTips = notes.filter { it.carbsSj != null || it.carbsGrams != null }

        form.copy(
            insulins = catalog.insulins,
            scenes = catalog.scenes,
            injectionSites = catalog.sites,
            profiles = catalog.profiles.associateBy { it.id },
            existingDoses = catalog.doses,
            recentForRepeat = if (form.isEdit) emptyList() else catalog.doses.take(10),
            routineSuggestions = routine,
            familyNoteTips = noteTips,
            selectedInsulinId = form.selectedInsulinId ?: catalog.insulins.firstOrNull()?.id,
            selectedSceneId = sceneId,
            currentInjectionSite = catalog.currentSite,
            loading = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DoseFormUiState())

    init {
        viewModelScope.launch {
            familyNotesRepository.ensureSeeded()
            val session = preferences.session.first()
            val settings = catalogRepository.getSettings()
            _form.update {
                it.copy(
                    profileId = session.profileId,
                    glucoseUnit = settings?.glucoseUnit ?: GlucoseUnit.MMOL,
                )
            }
            if (editUuid != null) {
                loadExisting(editUuid)
            } else {
                _form.update { it.copy(injectionSite = settings?.currentInjectionSite) }
                // Nová dávka s časom „teraz“ → aktuálna G z NS
                fillGlucoseFromNightscout(at = Instant.now(), forceLatest = true)
            }
        }
    }

    private suspend fun loadExisting(uuid: String) {
        val dose = doseRepository.getByUuid(uuid) ?: return
        _form.update {
            it.copy(
                uuid = dose.uuid,
                selectedInsulinId = dose.insulinId,
                selectedSceneId = dose.sceneId,
                sceneUserSet = true,
                unitsText = dose.units.toString(),
                administeredAt = dose.administeredAt,
                glucoseText = dose.glucoseValue?.toString().orEmpty(),
                glucoseUnit = dose.glucoseUnit ?: it.glucoseUnit,
                glucoseTrend = dose.glucoseTrend,
                carbsSjText = dose.carbsSj?.toString().orEmpty(),
                carbsGramsText = dose.carbsGrams?.toString().orEmpty(),
                injectionSite = dose.injectionSite,
                note = dose.note.orEmpty(),
                profileId = dose.profileId,
            )
        }
    }

    /**
     * Glykémiu z NS: pri [forceLatest] / čase blízko teraz → aktuálne;
     * inak najbližší bod k [at] (spätný zápis).
     */
    private suspend fun fillGlucoseFromNightscout(at: Instant, forceLatest: Boolean) {
        val settings = catalogRepository.getSettings() ?: return
        val url = settings.nightscoutUrl ?: return
        _form.update { it.copy(glucoseRefreshing = true, glucoseSourceHint = null) }
        val useLatest = forceLatest || NightscoutGlucosePicker.isNearNow(at)
        val result: Result<NightscoutReading> = if (useLatest) {
            nightscout.fetchLatest(url, settings.nightscoutToken).map { it.first }
        } else {
            nightscout.fetchClosestTo(url, settings.nightscoutToken, at)
        }
        result
            .onSuccess { reading ->
                val value = GlucoseUnits.convert(reading.sgvMgdl, GlucoseUnit.MGDL, settings.glucoseUnit)
                val hint = if (useLatest) {
                    "NS aktuálne (${Formatters.localTime(reading.date)})"
                } else {
                    "NS k času dávky (${Formatters.localDateTime(reading.date)})"
                }
                _form.update {
                    it.copy(
                        glucoseText = GlucoseUnits.format(value, settings.glucoseUnit),
                        glucoseUnit = settings.glucoseUnit,
                        glucoseTrend = reading.directionRaw,
                        glucoseSourceHint = hint,
                        glucoseRefreshing = false,
                    )
                }
            }
            .onFailure { e ->
                _form.update {
                    it.copy(
                        glucoseRefreshing = false,
                        glucoseSourceHint = e.message ?: "Nightscout nedostupný",
                    )
                }
            }
    }

    /** Tlačidlo NS — vždy aktuálna glykémia (nie k času dávky). */
    fun refreshGlucoseFromNightscout() {
        viewModelScope.launch { fillGlucoseFromNightscout(at = Instant.now(), forceLatest = true) }
    }

    /** Doplní G z NS podľa času dávky na formulári (spätne alebo teraz). */
    fun refreshGlucoseForAdministeredAt() {
        viewModelScope.launch {
            fillGlucoseFromNightscout(at = state.value.administeredAt, forceLatest = false)
        }
    }

    fun selectInsulin(id: Long) = _form.update { it.copy(selectedInsulinId = id, error = null) }
    fun selectScene(id: Long?) = _form.update { it.copy(selectedSceneId = id, sceneUserSet = true) }
    fun setUnits(text: String) = _form.update { it.copy(unitsText = text.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }) }
    fun nudgeUnits(delta: Double) {
        val current = _form.value.unitsText.replace(',', '.').toDoubleOrNull() ?: 0.0
        val next = ((current + delta).coerceAtLeast(0.0) * 100).toInt() / 100.0
        _form.update { it.copy(unitsText = if (next == next.toLong().toDouble()) next.toLong().toString() else next.toString()) }
    }
    fun setGlucose(text: String) = _form.update { it.copy(glucoseText = text.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }) }
    fun setCarbsSj(text: String) = _form.update { it.copy(carbsSjText = text.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }) }
    fun setCarbsGrams(text: String) = _form.update { it.copy(carbsGramsText = text.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }) }
    fun applyFamilyNoteCarbs(note: FamilyNote) {
        _form.update {
            it.copy(
                carbsSjText = note.carbsSj?.let { v ->
                    if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
                }.orEmpty().ifBlank { it.carbsSjText },
                carbsGramsText = note.carbsGrams?.let { v ->
                    if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
                }.orEmpty().ifBlank { it.carbsGramsText },
            )
        }
    }
    fun setNote(text: String) = _form.update { it.copy(note = text.take(280)) }
    fun setSite(site: String?) = _form.update { it.copy(injectionSite = site) }
    fun useCurrentSite() {
        val site = state.value.currentInjectionSite
        _form.update { it.copy(injectionSite = site) }
    }
    fun setAdministeredAt(instant: Instant) {
        _form.update { it.copy(administeredAt = instant) }
        // Spätný zápis → G z NS k tomu času; blízko teraz → aktuálna
        viewModelScope.launch {
            fillGlucoseFromNightscout(at = instant, forceLatest = false)
        }
    }

    fun setNow() {
        val now = Instant.now()
        _form.update { it.copy(administeredAt = now) }
        viewModelScope.launch {
            fillGlucoseFromNightscout(at = now, forceLatest = true)
        }
    }

    fun dismissWarning() = _form.update { it.copy(warning = null, pendingSaveAfterWarning = false) }

    fun markSelectedAsCurrent() {
        val site = state.value.injectionSite ?: return
        viewModelScope.launch {
            catalogRepository.setCurrentInjectionSite(site)
                .onSuccess { saved ->
                    _form.update { it.copy(currentInjectionSite = saved.currentInjectionSite) }
                }
        }
    }

    /** Predvyplní inzulín, dávku, scénu, SJ/g, miesto a poznámku. Čas = teraz; G z aktuálneho NS. */
    fun applyFromRecent(dose: DoseRecord) {
        val now = Instant.now()
        _form.update {
            it.copy(
                selectedInsulinId = dose.insulinId,
                selectedSceneId = dose.sceneId,
                sceneUserSet = true,
                unitsText = formatUnitsField(dose.units),
                administeredAt = now,
                carbsSjText = dose.carbsSj?.let { v -> formatUnitsField(v) }.orEmpty(),
                carbsGramsText = dose.carbsGrams?.let { v -> formatUnitsField(v) }.orEmpty(),
                injectionSite = dose.injectionSite,
                note = dose.note.orEmpty(),
                error = null,
            )
        }
        viewModelScope.launch {
            fillGlucoseFromNightscout(at = now, forceLatest = true)
        }
    }

    /** Predvyplní typický inzulín + dávku (+ scénu) z rutiny; čas formulára sa nemení. */
    fun applyFromRoutine(tip: RoutineSuggestion) {
        _form.update {
            it.copy(
                selectedInsulinId = tip.insulinId,
                selectedSceneId = tip.sceneId,
                sceneUserSet = true,
                unitsText = formatUnitsField(tip.typicalUnits),
                error = null,
            )
        }
    }

    private fun formatUnitsField(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

    fun save(force: Boolean = false) {
        viewModelScope.launch {
            val form = state.value
            val units = form.unitsText.replace(',', '.').toDoubleOrNull()
            val insulinId = form.selectedInsulinId
            val profileId = form.profileId
            if (units == null || units <= 0.0) {
                _form.update { it.copy(error = "Zadajte platné množstvo jednotiek.") }
                return@launch
            }
            if (insulinId == null || profileId == null) {
                _form.update { it.copy(error = "Vyberte inzulín a profil.") }
                return@launch
            }
            val insulin = form.insulins.firstOrNull { it.id == insulinId }
            if (insulin == null) {
                _form.update { it.copy(error = "Inzulín neexistuje.") }
                return@launch
            }

            if (!force) {
                val settings = catalogRepository.getSettings()
                val warning = DuplicateBolusChecker.findRecentBolus(
                    candidateInsulin = insulin,
                    candidateAt = form.administeredAt,
                    candidateUuid = form.uuid,
                    existingDoses = form.existingDoses,
                    insulins = form.insulins.associateBy { it.id },
                    minutesThreshold = settings?.duplicateBolusMinutes ?: 20,
                )
                if (warning != null) {
                    _form.update { it.copy(warning = warning, pendingSaveAfterWarning = true) }
                    return@launch
                }
            }

            _form.update { it.copy(saving = true, error = null, warning = null) }
            val dose = DoseRecord(
                uuid = form.uuid,
                profileId = profileId,
                insulinId = insulinId,
                sceneId = form.selectedSceneId,
                units = units,
                administeredAt = form.administeredAt,
                glucoseValue = form.glucoseText.replace(',', '.').toDoubleOrNull(),
                glucoseUnit = form.glucoseUnit,
                glucoseTrend = form.glucoseTrend,
                carbsSj = form.carbsSjText.replace(',', '.').toDoubleOrNull(),
                carbsGrams = form.carbsGramsText.replace(',', '.').toDoubleOrNull(),
                injectionSite = form.injectionSite,
                note = form.note.ifBlank { null },
                syncPending = true,
            )
            doseRepository.saveLocal(dose)
            syncRepository.syncNow()
            _form.update { it.copy(saving = false, saved = true) }
        }
    }

    fun confirmWarningAndSave() = save(force = true)

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            doseRepository.softDeleteLocal(state.value.uuid)
            syncRepository.syncNow()
            onDone()
        }
    }

    companion object {
        fun factory(
            editUuid: String?,
            doseRepository: DoseRepository,
            catalogRepository: CatalogRepository,
            syncRepository: SyncRepository,
            nightscout: NightscoutClient,
            preferences: UserPreferences,
            familyNotesRepository: FamilyNotesRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                DoseFormViewModel(
                    editUuid,
                    doseRepository,
                    catalogRepository,
                    syncRepository,
                    nightscout,
                    preferences,
                    familyNotesRepository,
                ) as T
        }
    }
}
