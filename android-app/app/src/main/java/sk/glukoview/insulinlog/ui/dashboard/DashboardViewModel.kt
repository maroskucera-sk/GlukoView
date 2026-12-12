package sk.glukoview.insulinlog.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import sk.glukoview.insulinlog.data.local.RoutineDismissState
import sk.glukoview.insulinlog.data.local.SessionPrefs
import sk.glukoview.insulinlog.data.local.UserPreferences
import sk.glukoview.insulinlog.data.nightscout.NightscoutClient
import sk.glukoview.insulinlog.data.repository.CatalogRepository
import sk.glukoview.insulinlog.data.repository.DoseRepository
import sk.glukoview.insulinlog.data.repository.SyncRepository
import sk.glukoview.insulinlog.domain.ChartMetrics
import sk.glukoview.insulinlog.domain.DoseRecord
import sk.glukoview.insulinlog.domain.FamilySettings
import sk.glukoview.insulinlog.domain.GlucoseDropHints
import sk.glukoview.insulinlog.domain.GlucoseUnit
import sk.glukoview.insulinlog.domain.GlucoseUnits
import sk.glukoview.insulinlog.domain.InsulinCategory
import sk.glukoview.insulinlog.domain.InsulinType
import sk.glukoview.insulinlog.domain.IobCalculator
import sk.glukoview.insulinlog.domain.NightscoutReading
import sk.glukoview.insulinlog.domain.Profile
import sk.glukoview.insulinlog.domain.ReportAnalytics
import sk.glukoview.insulinlog.domain.RoutinePatterns
import sk.glukoview.insulinlog.domain.RoutineSuggestion
import sk.glukoview.insulinlog.domain.Scene
import sk.glukoview.insulinlog.domain.UnloggedDropHint
import sk.glukoview.insulinlog.ui.util.Formatters
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

data class GlucoseUi(
    val valueLabel: String,
    val unitLabel: String,
    val trendArrow: String,
    val trendLabel: String,
    val ageLabel: String,
    val deltaLabel: String?,
)

data class DashboardUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val glucose: GlucoseUi? = null,
    val iob: Double = 0.0,
    val lastDose: DoseRecord? = null,
    val todayDoses: List<DoseRecord> = emptyList(),
    val todayBolus: Double = 0.0,
    val todayBasal: Double = 0.0,
    val todayTir: ChartMetrics? = null,
    val weekTir: ChartMetrics? = null,
    val routineBlurb: String? = null,
    val profiles: Map<Long, Profile> = emptyMap(),
    val insulins: Map<Long, InsulinType> = emptyMap(),
    val scenes: Map<Long, Scene> = emptyMap(),
    val settings: FamilySettings? = null,
    val basalReminder: Boolean = false,
    /** Soft „chýba obvyklá dávka“ podľa histórie (nie push notifikácia). */
    val missingRoutines: List<RoutineSuggestion> = emptyList(),
    /** Soft tip pri veľkom poklese G bez bolusu v okolí. */
    val unloggedDrop: UnloggedDropHint? = null,
    val profileName: String? = null,
)

class DashboardViewModel(
    private val doseRepository: DoseRepository,
    private val catalogRepository: CatalogRepository,
    private val syncRepository: SyncRepository,
    private val nightscout: NightscoutClient,
    private val preferences: UserPreferences,
) : ViewModel() {
    private val zone = ZoneId.systemDefault()
    private val _glucose = MutableStateFlow<GlucoseUi?>(null)
    private val _refreshing = MutableStateFlow(false)
    private val _nsError = MutableStateFlow<String?>(null)
    private val _cgm7d = MutableStateFlow<List<NightscoutReading>>(emptyList())

    private val dosesAndCatalog = combine(
        doseRepository.observeRecent(400),
        catalogRepository.observeInsulins(),
        catalogRepository.observeScenes(),
        catalogRepository.observeProfiles(),
        catalogRepository.observeSettings(),
    ) { doses, insulins, scenes, profiles, settings ->
        DosesCatalog(doses, insulins, scenes, profiles, settings)
    }

    private val sessionAndNs = combine(
        preferences.session,
        _glucose,
        _refreshing,
        _nsError,
        preferences.routineDismiss,
    ) { session, glucose, refreshing, nsError, dismiss ->
        SessionNs(session, glucose, refreshing, nsError, dismiss)
    }

    val state: StateFlow<DashboardUiState> = combine(
        dosesAndCatalog,
        sessionAndNs,
        _cgm7d,
    ) { catalog, sessionNs, cgm7d ->
        val insulinMap = catalog.insulins.associateBy { it.id }
        val today = LocalDate.now(zone)
        val from = Formatters.startOfDay(today)
        val to = Formatters.endOfDay(today)
        val weekFrom = Formatters.startOfDay(today.minusDays(6))
        val todayDoses = catalog.doses.filter {
            it.deletedAt == null && !it.administeredAt.isBefore(from) && it.administeredAt.isBefore(to)
        }.sortedByDescending { it.administeredAt }
        val weekDoses = catalog.doses.filter {
            it.deletedAt == null &&
                !it.administeredAt.isBefore(weekFrom) &&
                it.administeredAt.isBefore(to)
        }

        val last = catalog.doses.firstOrNull { it.deletedAt == null }
        val iob = IobCalculator.activeBolusIob(catalog.doses, insulinMap)
        var todayBolus = 0.0
        var todayBasal = 0.0
        for (d in todayDoses) {
            when (insulinMap[d.insulinId]?.category) {
                InsulinCategory.BASAL -> todayBasal += d.units
                else -> todayBolus += d.units
            }
        }
        todayBolus = (todayBolus * 100).toInt() / 100.0
        todayBasal = (todayBasal * 100).toInt() / 100.0

        val basalGiven = todayDoses.any { insulinMap[it.insulinId]?.category == InsulinCategory.BASAL }
        val reminderTime = catalog.settings?.basalReminderTime
        val showBasalReminder = if (reminderTime.isNullOrBlank() || basalGiven) {
            false
        } else {
            runCatching {
                val parts = reminderTime.split(":")
                val reminder = LocalTime.of(parts[0].toInt(), parts[1].toInt())
                !LocalTime.now(zone).isBefore(reminder)
            }.getOrDefault(false)
        }

        val dismiss = sessionNs.dismiss
        val dismissActiveToday = dismiss.date == today
        val softDismissed = if (dismissActiveToday) dismiss.keys else emptySet()
        val missingRoutines = when {
            dismissActiveToday && dismiss.dismissAll -> emptyList()
            else -> RoutinePatterns.missingUsualDoses(
                doses = catalog.doses,
                zone = zone,
                now = Instant.now(),
                dismissedKeys = softDismissed,
            )
        }

        val unit = catalog.settings?.glucoseUnit ?: GlucoseUnit.MMOL
        val todayCgm = cgm7d.filter { !it.date.isBefore(from) }
        val todayTir = if (todayCgm.isEmpty()) {
            null
        } else {
            ChartMetrics.compute(todayCgm, todayDoses, insulinMap, unit)
        }
        val weekTir = if (cgm7d.isEmpty()) {
            null
        } else {
            ChartMetrics.compute(cgm7d, weekDoses, insulinMap, unit)
        }
        val routineBlurb = ReportAnalytics.routineBlurb(catalog.doses, insulinMap, zone)
        val unloggedDrop = if (dismissActiveToday && dismiss.dismissAll) {
            null
        } else {
            GlucoseDropHints.findUnloggedRapidDrop(
                glucose = cgm7d,
                doses = catalog.doses,
                insulins = insulinMap,
                unit = unit,
                now = Instant.now(),
                dismissedKeys = softDismissed,
            )
        }

        DashboardUiState(
            loading = false,
            refreshing = sessionNs.refreshing,
            error = sessionNs.nsError,
            glucose = sessionNs.glucose,
            iob = iob,
            lastDose = last,
            todayDoses = todayDoses,
            todayBolus = todayBolus,
            todayBasal = todayBasal,
            todayTir = todayTir,
            weekTir = weekTir,
            routineBlurb = routineBlurb,
            profiles = catalog.profiles.associateBy { it.id },
            insulins = insulinMap,
            scenes = catalog.scenes.associateBy { it.id },
            settings = catalog.settings,
            basalReminder = showBasalReminder,
            missingRoutines = missingRoutines,
            unloggedDrop = unloggedDrop,
            profileName = catalog.profiles.firstOrNull { it.id == sessionNs.session.profileId }?.name,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUiState())

    init {
        refresh()
        viewModelScope.launch {
            var ticks = 0
            while (isActive) {
                delay(AUTO_NS_REFRESH_MS)
                fetchNightscoutLatest()
                ticks++
                if (ticks % TIR_EVERY_N_TICKS == 0) {
                    fetchCgmWindow()
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _refreshing.value = true
            syncRepository.syncNow()
            fetchNightscoutLatest()
            fetchCgmWindow()
            _refreshing.value = false
        }
    }

    fun refreshGlucose() {
        viewModelScope.launch {
            fetchNightscoutLatest()
            fetchCgmWindow()
        }
    }

    fun dismissMissingRoutine(key: String) {
        viewModelScope.launch {
            preferences.dismissRoutineKey(key, LocalDate.now(zone))
        }
    }

    fun dismissAllMissingRoutinesToday() {
        viewModelScope.launch {
            preferences.dismissAllRoutinesToday(LocalDate.now(zone))
        }
    }

    fun dismissUnloggedDrop(key: String) {
        viewModelScope.launch {
            preferences.dismissRoutineKey(key, LocalDate.now(zone))
        }
    }

    private suspend fun fetchNightscoutLatest() {
        val settings = catalogRepository.getSettings()
        val url = settings?.nightscoutUrl
        if (url.isNullOrBlank()) {
            _glucose.value = null
            _nsError.value = null
            return
        }
        nightscout.fetchLatest(url, settings.nightscoutToken)
            .onSuccess { (latest, previous) ->
                val unit = settings.glucoseUnit
                val value = GlucoseUnits.convert(latest.sgvMgdl, GlucoseUnit.MGDL, unit)
                _glucose.value = GlucoseUi(
                    valueLabel = GlucoseUnits.format(value, unit),
                    unitLabel = if (unit == GlucoseUnit.MMOL) "mmol/L" else "mg/dL",
                    trendArrow = latest.trend.arrow,
                    trendLabel = latest.trend.labelSk,
                    ageLabel = nightscout.formatAge(latest),
                    deltaLabel = nightscout.formatDelta(latest, previous, unit),
                )
                _nsError.value = null
            }
            .onFailure { e ->
                _nsError.value = e.message ?: "Nightscout nedostupný"
            }
    }

    private suspend fun fetchCgmWindow() {
        val settings = catalogRepository.getSettings() ?: return
        val url = settings.nightscoutUrl
        if (url.isNullOrBlank()) {
            _cgm7d.value = emptyList()
            return
        }
        val today = LocalDate.now(zone)
        val from = Formatters.startOfDay(today.minusDays(6))
        val to = Instant.now()
        nightscout.fetchRange(url, settings.nightscoutToken, from, to)
            .onSuccess { _cgm7d.value = it }
            .onFailure { /* TIR ostane prázdne; latest error už môže byť v _nsError */ }
    }

    private data class DosesCatalog(
        val doses: List<DoseRecord>,
        val insulins: List<InsulinType>,
        val scenes: List<Scene>,
        val profiles: List<Profile>,
        val settings: FamilySettings?,
    )

    private data class SessionNs(
        val session: SessionPrefs,
        val glucose: GlucoseUi?,
        val refreshing: Boolean,
        val nsError: String?,
        val dismiss: RoutineDismissState,
    )

    companion object {
        private const val AUTO_NS_REFRESH_MS = 60_000L
        private const val TIR_EVERY_N_TICKS = 15

        fun factory(
            doseRepository: DoseRepository,
            catalogRepository: CatalogRepository,
            syncRepository: SyncRepository,
            nightscout: NightscoutClient,
            preferences: UserPreferences,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                DashboardViewModel(
                    doseRepository, catalogRepository, syncRepository, nightscout, preferences,
                ) as T
        }
    }
}
