package sk.glukoview.insulinlog.ui.sites

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import sk.glukoview.insulinlog.R
import sk.glukoview.insulinlog.data.repository.CatalogRepository
import sk.glukoview.insulinlog.data.repository.SitePlacementRepository
import sk.glukoview.insulinlog.di.AppContainer
import sk.glukoview.insulinlog.domain.BodyRegion
import sk.glukoview.insulinlog.domain.BodySide
import sk.glukoview.insulinlog.domain.SiteKind
import sk.glukoview.insulinlog.domain.SitePlacement
import sk.glukoview.insulinlog.domain.SiteRegionStats
import sk.glukoview.insulinlog.domain.SiteRotation
import sk.glukoview.insulinlog.ui.util.Formatters
import kotlin.math.hypot

data class BodyMapUiState(
    val kind: SiteKind = SiteKind.IPORT,
    val side: BodySide = BodySide.FRONT,
    val placements: List<SitePlacement> = emptyList(),
    val stats: List<SiteRegionStats> = emptyList(),
    val active: SitePlacement? = null,
    val currentDoseSite: String? = null,
    val message: String? = null,
)

class BodyMapViewModel(
    private val sites: SitePlacementRepository,
    private val catalog: CatalogRepository,
) : ViewModel() {
    private val kindFlow = kotlinx.coroutines.flow.MutableStateFlow(SiteKind.IPORT)
    private val sideFlow = kotlinx.coroutines.flow.MutableStateFlow(BodySide.FRONT)
    private val messageFlow = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    val state: StateFlow<BodyMapUiState> = combine(
        kindFlow,
        sideFlow,
        sites.observePlacements(),
        catalog.observeSettings(),
        messageFlow,
    ) { kind, side, placements, settings, message ->
        BodyMapUiState(
            kind = kind,
            side = side,
            placements = placements,
            stats = SiteRotation.statsForKind(placements, kind),
            active = SiteRotation.activePlacement(placements, kind),
            currentDoseSite = settings?.currentInjectionSite,
            message = message,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BodyMapUiState())

    fun setKind(kind: SiteKind) {
        kindFlow.value = kind
        messageFlow.value = null
    }

    fun setSide(side: BodySide) {
        sideFlow.value = side
        messageFlow.value = null
    }

    fun place(region: BodyRegion) {
        viewModelScope.launch {
            val kind = kindFlow.value
            sites.place(kind = kind, region = region)
            sideFlow.value = region.side
            messageFlow.value = when (kind) {
                SiteKind.IPORT ->
                    "iPort: ${region.labelSk} (${region.side.labelSk()}). Predvyplní sa do zápisu dávky."
                SiteKind.CGM ->
                    "CGM senzor: ${region.labelSk} (${region.side.labelSk()})."
                SiteKind.INJECTION ->
                    "Vpich: ${region.labelSk} (${region.side.labelSk()})."
            }
        }
    }

    fun removeActive() {
        viewModelScope.launch {
            val kind = kindFlow.value
            sites.removeActive(kind)
            messageFlow.value = "${kind.labelSk()} — aktuálne miesto zrušené."
        }
    }

    companion object {
        fun factory(
            sites: SitePlacementRepository,
            catalog: CatalogRepository,
        ) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                BodyMapViewModel(sites, catalog) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BodyMapScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val vm: BodyMapViewModel = viewModel(
        factory = BodyMapViewModel.factory(
            container.sitePlacementRepository,
            container.catalogRepository,
        ),
    )
    val state by vm.state.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<BodyRegion?>(null) }

    LaunchedEffect(state.side) {
        if (selected != null && selected?.side != state.side) {
            selected = null
        }
    }
    // Pri zmene typu iPort/CGM/vpich raz skoč na stranu aktívneho miesta (ak existuje).
    LaunchedEffect(state.kind) {
        state.active?.region?.side?.let { vm.setSide(it) }
        selected = null
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.body_map)) },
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
                text = stringResource(R.string.body_map_front_back_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SiteKind.entries.forEach { kind ->
                    FilterChip(
                        selected = state.kind == kind,
                        onClick = {
                            vm.setKind(kind)
                            selected = null
                        },
                        label = { Text(kind.labelSk()) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BodySide.entries.forEach { side ->
                    FilterChip(
                        selected = state.side == side,
                        onClick = {
                            vm.setSide(side)
                            selected = null
                        },
                        label = { Text(side.labelSk()) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            state.active?.let { active ->
                val sideHint = active.region?.side?.labelSk()?.let { " · $it" }.orEmpty()
                Text(
                    text = "Aktuálne (${state.kind.labelSk()}): ${active.displayLabel()}$sideHint · " +
                        Formatters.localDateTime(active.placedAt),
                    style = MaterialTheme.typography.titleSmall,
                )
            } ?: Text(
                text = "Žiadne aktívne ${state.kind.labelSk().lowercase()} miesto.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.kind == SiteKind.IPORT && !state.currentDoseSite.isNullOrBlank()) {
                Text(
                    text = "Do dávky sa predvyplní: ${Formatters.siteLabel(state.currentDoseSite)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Text(
                text = if (state.side == BodySide.FRONT) {
                    stringResource(R.string.body_side_front_caption)
                } else {
                    stringResource(R.string.body_side_back_caption)
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )

            BodySilhouetteMap(
                side = state.side,
                kind = state.kind,
                stats = state.stats,
                activeRegionId = state.active?.regionId,
                selected = selected,
                onSelect = { selected = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp),
            )

            selected?.let { region ->
                val stat = state.stats.firstOrNull { it.region == region }
                Text(
                    "${region.labelSk} · ${region.side.labelSk()}",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (stat?.lastPlacedAt != null) {
                    val reuse = if (stat.reuseOk) {
                        "soft OK znova (≥${stat.reuseAfterDays} dní)"
                    } else {
                        "ešte počkať (cieľ ≥${stat.reuseAfterDays} dní)"
                    }
                    Text(
                        "Naposledy pred ${stat.daysSinceLast} d · ${stat.placementCount}× · $reuse",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        "Zatiaľ bez záznamu pre ${state.kind.labelSk()}.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.place(region) }) {
                        Text("Označiť tu")
                    }
                }
            }

            if (state.active != null) {
                OutlinedButton(onClick = vm::removeActive) {
                    Text("Zrušiť aktuálne ${state.kind.labelSk()}")
                }
            }

            state.message?.let {
                Text(it, color = MaterialTheme.colorScheme.primary)
            }

            Text("História / rotácia", style = MaterialTheme.typography.titleMedium)
            val used = state.stats.filter { it.placementCount > 0 }
            if (used.isEmpty()) {
                Text(
                    "Zatiaľ žiadne záznamy tohto typu.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                used.forEach { s ->
                    val mark = if (s.reuseOk) "✓" else "…"
                    Text(
                        "$mark ${s.region.side.labelSk()} · ${s.region.labelSk} — pred ${s.daysSinceLast ?: "—"} d " +
                            "(${s.placementCount}×, cieľ ${s.reuseAfterDays}d)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun BodySilhouetteMap(
    side: BodySide,
    kind: SiteKind,
    stats: List<SiteRegionStats>,
    activeRegionId: String?,
    selected: BodyRegion?,
    onSelect: (BodyRegion) -> Unit,
    modifier: Modifier = Modifier,
) {
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
    val fill = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val okColor = Color(0xFF2E7D32)
    val waitColor = Color(0xFFEF6C00)
    val activeColor = MaterialTheme.colorScheme.primary
    val selectedColor = MaterialTheme.colorScheme.tertiary
    val kindTint = when (kind) {
        SiteKind.IPORT -> Color(0xFFD84315)
        SiteKind.CGM -> Color(0xFF1565C0)
        SiteKind.INJECTION -> Color(0xFF6A1B9A)
    }
    val regions = remember(side) { BodyRegion.onSide(side) }
    val textMeasurer = rememberTextMeasurer()
    val leftLabel = stringResource(R.string.body_side_left)
    val rightLabel = stringResource(R.string.body_side_right)

    Canvas(
        modifier = modifier.pointerInput(side, stats, kind) {
            detectTapGestures { offset ->
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                val hit = regions.minByOrNull { region ->
                    hypot(
                        (region.mapX * w) - offset.x,
                        (region.mapY * h) - offset.y,
                    )
                }
                if (hit != null) {
                    val dx = hypot((hit.mapX * w) - offset.x, (hit.mapY * h) - offset.y)
                    if (dx < w * 0.11f) onSelect(hit)
                }
            }
        },
    ) {
        val w = size.width
        val h = size.height
        drawBodySilhouette(side = side, fill = fill, outline = outline, w = w, h = h)

        val sideStyle = TextStyle(
            color = labelColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
        )
        val leftLayout = textMeasurer.measure(leftLabel, style = sideStyle)
        val rightLayout = textMeasurer.measure(rightLabel, style = sideStyle)
        drawText(
            textLayoutResult = leftLayout,
            topLeft = Offset(w * 0.04f, h * 0.48f - leftLayout.size.height / 2f),
        )
        drawText(
            textLayoutResult = rightLayout,
            topLeft = Offset(
                w * 0.96f - rightLayout.size.width,
                h * 0.48f - rightLayout.size.height / 2f,
            ),
        )

        for (region in regions) {
            val stat = stats.firstOrNull { it.region == region }
            val cx = region.mapX * w
            val cy = region.mapY * h
            val color = when {
                region.id == activeRegionId -> activeColor
                region == selected -> selectedColor
                stat?.lastPlacedAt == null -> kindTint.copy(alpha = 0.35f)
                stat.reuseOk -> okColor
                else -> waitColor
            }
            val radius = if (region == selected || region.id == activeRegionId) 17f else 13f
            drawCircle(color = color.copy(alpha = 0.88f), radius = radius, center = Offset(cx, cy))
            drawCircle(color = Color.White.copy(alpha = 0.92f), radius = 3.5f, center = Offset(cx, cy))
        }
    }
}

/**
 * Realistickejšia ľudská silueta (hlava → krk → ramená/deltoid → trup → stehná).
 * Ľavá strana canvasu = pacientova ľavá (self-injection mapa).
 */
private fun DrawScope.drawBodySilhouette(
    side: BodySide,
    fill: Color,
    outline: Color,
    w: Float,
    h: Float,
) {
    val path = Path().apply {
        // Temeno
        moveTo(w * 0.50f, h * 0.035f)
        // Pravá strana hlavy
        cubicTo(w * 0.575f, h * 0.035f, w * 0.605f, h * 0.075f, w * 0.605f, h * 0.115f)
        cubicTo(w * 0.605f, h * 0.145f, w * 0.575f, h * 0.165f, w * 0.545f, h * 0.172f)
        // Krk → pravé rameno
        lineTo(w * 0.535f, h * 0.195f)
        cubicTo(w * 0.58f, h * 0.198f, w * 0.66f, h * 0.205f, w * 0.72f, h * 0.225f)
        // Pravá ruka von (deltoid → lakeť → zápästie)
        cubicTo(w * 0.78f, h * 0.245f, w * 0.84f, h * 0.30f, w * 0.86f, h * 0.36f)
        cubicTo(w * 0.87f, h * 0.385f, w * 0.855f, h * 0.405f, w * 0.83f, h * 0.41f)
        // Vnútro pravej ruky späť k podpazušiu
        cubicTo(w * 0.80f, h * 0.37f, w * 0.76f, h * 0.31f, w * 0.705f, h * 0.275f)
        lineTo(w * 0.655f, h * 0.255f)
        // Pravý bok trupu
        cubicTo(w * 0.65f, h * 0.32f, w * 0.645f, h * 0.40f, w * 0.64f, h * 0.48f)
        cubicTo(w * 0.635f, h * 0.54f, w * 0.645f, h * 0.575f, w * 0.655f, h * 0.595f)
        // Pravé stehno
        cubicTo(w * 0.68f, h * 0.66f, w * 0.695f, h * 0.78f, w * 0.70f, h * 0.90f)
        cubicTo(w * 0.702f, h * 0.93f, w * 0.685f, h * 0.945f, w * 0.655f, h * 0.945f)
        cubicTo(w * 0.62f, h * 0.945f, w * 0.60f, h * 0.925f, w * 0.595f, h * 0.88f)
        // Medzi stehná
        cubicTo(w * 0.58f, h * 0.72f, w * 0.55f, h * 0.62f, w * 0.50f, h * 0.595f)
        cubicTo(w * 0.45f, h * 0.62f, w * 0.42f, h * 0.72f, w * 0.405f, h * 0.88f)
        // Ľavé stehno
        cubicTo(w * 0.40f, h * 0.925f, w * 0.38f, h * 0.945f, w * 0.345f, h * 0.945f)
        cubicTo(w * 0.315f, h * 0.945f, w * 0.298f, h * 0.93f, w * 0.30f, h * 0.90f)
        cubicTo(w * 0.305f, h * 0.78f, w * 0.32f, h * 0.66f, w * 0.345f, h * 0.595f)
        // Ľavý bok
        cubicTo(w * 0.355f, h * 0.575f, w * 0.365f, h * 0.54f, w * 0.36f, h * 0.48f)
        cubicTo(w * 0.355f, h * 0.40f, w * 0.35f, h * 0.32f, w * 0.345f, h * 0.255f)
        // Ľavá ruka
        lineTo(w * 0.295f, h * 0.275f)
        cubicTo(w * 0.24f, h * 0.31f, w * 0.20f, h * 0.37f, w * 0.17f, h * 0.41f)
        cubicTo(w * 0.145f, h * 0.405f, w * 0.13f, h * 0.385f, w * 0.14f, h * 0.36f)
        cubicTo(w * 0.16f, h * 0.30f, w * 0.22f, h * 0.245f, w * 0.28f, h * 0.225f)
        // Ľavé rameno → krk
        cubicTo(w * 0.34f, h * 0.205f, w * 0.42f, h * 0.198f, w * 0.465f, h * 0.195f)
        lineTo(w * 0.455f, h * 0.172f)
        cubicTo(w * 0.425f, h * 0.165f, w * 0.395f, h * 0.145f, w * 0.395f, h * 0.115f)
        cubicTo(w * 0.395f, h * 0.075f, w * 0.425f, h * 0.035f, w * 0.50f, h * 0.035f)
        close()
    }
    drawPath(path, fill)
    drawPath(
        path,
        outline,
        style = Stroke(width = 2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )

    // Jemná stredová čiara / zónové rámčeky
    if (side == BodySide.FRONT) {
        drawRoundRect(
            color = outline.copy(alpha = 0.22f),
            topLeft = Offset(w * 0.36f, h * 0.34f),
            size = Size(w * 0.28f, h * 0.20f),
            cornerRadius = CornerRadius(14f, 14f),
            style = Stroke(width = 1.4f),
        )
        // Navel hint
        drawCircle(
            color = outline.copy(alpha = 0.25f),
            radius = 2.5f,
            center = Offset(w * 0.50f, h * 0.46f),
        )
    } else {
        // Chrbtica
        drawLine(
            color = outline.copy(alpha = 0.2f),
            start = Offset(w * 0.50f, h * 0.22f),
            end = Offset(w * 0.50f, h * 0.52f),
            strokeWidth = 1.4f,
        )
        drawRoundRect(
            color = outline.copy(alpha = 0.22f),
            topLeft = Offset(w * 0.37f, h * 0.34f),
            size = Size(w * 0.26f, h * 0.14f),
            cornerRadius = CornerRadius(12f, 12f),
            style = Stroke(width = 1.4f),
        )
        drawRoundRect(
            color = outline.copy(alpha = 0.22f),
            topLeft = Offset(w * 0.36f, h * 0.49f),
            size = Size(w * 0.28f, h * 0.12f),
            cornerRadius = CornerRadius(14f, 14f),
            style = Stroke(width = 1.4f),
        )
    }
}
