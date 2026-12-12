package sk.glukoview.insulinlog.data.repository

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import sk.glukoview.insulinlog.data.local.AppDatabase
import sk.glukoview.insulinlog.data.local.DoseEntity
import sk.glukoview.insulinlog.data.nightscout.NightscoutClient
import sk.glukoview.insulinlog.data.remote.DtoMappers.toDomain
import sk.glukoview.insulinlog.domain.BodyRegion
import sk.glukoview.insulinlog.domain.ChartMetrics
import sk.glukoview.insulinlog.domain.GlucoseUnit
import sk.glukoview.insulinlog.domain.GlucoseUnits
import sk.glukoview.insulinlog.domain.NightscoutReading
import sk.glukoview.insulinlog.domain.ReportAnalytics
import sk.glukoview.insulinlog.domain.SiteKind
import sk.glukoview.insulinlog.domain.SitePlacement
import sk.glukoview.insulinlog.domain.SiteRotation
import sk.glukoview.insulinlog.ui.util.Formatters
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class DoctorExportFormat { CSV, PDF }

data class DoctorExportResult(
    val file: File,
    val glucoseCount: Int,
    val doseCount: Int,
    val nightscoutOk: Boolean,
    val nightscoutError: String?,
)

data class DoctorExportMeta(
    val profileName: String? = null,
    val familyName: String? = null,
    val routineSummary: String? = null,
    /** Predpripravené riadky rotácie miest (iPort/CGM/vpich). */
    val siteSummaryLines: List<String> = emptyList(),
    /** Rodinné poznámky (SJ podľa jedla). */
    val familyNoteLines: List<String> = emptyList(),
)

/**
 * Kombinovaný export pre diabetológa:
 * - inzulínové dávky z lokálnej/sync DB
 * - glykémie stiahnuté on-demand z Nightscoutu za rovnaké obdobie (neukladajú sa natrvalo)
 */
class ExportRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val nightscout: NightscoutClient,
) {
    suspend fun buildDoctorExport(
        from: Instant,
        to: Instant,
        format: DoctorExportFormat,
        meta: DoctorExportMeta = DoctorExportMeta(),
    ): DoctorExportResult {
        val settings = db.settings().get()
        val unit = GlucoseUnit.fromApi(settings?.glucoseUnit)
        val doseRows = db.doses().listBetween(from.toEpochMilli(), to.toEpochMilli())
        val profiles = db.profiles().getAll().associateBy { it.id }
        val insulins = db.insulins().getAll().associateBy { it.id }
        val scenes = db.scenes().getAll().associateBy { it.id }
        val syncMeta = db.syncMeta().get()
        val placements = db.sitePlacements().getAll().map { e ->
            SitePlacement(
                localId = e.localId,
                uuid = e.uuid,
                kind = SiteKind.fromStorage(e.kind),
                regionId = e.regionId,
                placedAt = Instant.ofEpochMilli(e.placedAtEpochMs),
                removedAt = e.removedAtEpochMs?.let { Instant.ofEpochMilli(it) },
                note = e.note,
                updatedAt = Instant.ofEpochMilli(e.updatedAtEpochMs),
            )
        }
        val siteLines = meta.siteSummaryLines.ifEmpty {
            formatSiteSummary(placements, settings?.currentInjectionSite)
        }
        val noteLines = meta.familyNoteLines.ifEmpty {
            db.familyNotes().getAll()
                .filter { it.carbsSj != null || it.carbsGrams != null || !it.bodyText.isNullOrBlank() }
                .sortedBy { it.sortOrder }
                .map { n ->
                    val carbs = listOfNotNull(
                        n.carbsSj?.let { "SJ $it" },
                        n.carbsGrams?.let { "${it}g" },
                    ).joinToString(" · ")
                    listOfNotNull(n.title, carbs.takeIf { it.isNotBlank() }, n.bodyText?.take(80))
                        .joinToString(" — ")
                }
        }
        val resolvedMeta = meta.copy(
            familyName = meta.familyName ?: syncMeta?.familyName,
            siteSummaryLines = siteLines,
            familyNoteLines = noteLines,
        )

        var nsOk = false
        var nsError: String? = null
        val glucose: List<NightscoutReading> = if (!settings?.nightscoutUrl.isNullOrBlank()) {
            nightscout.fetchRange(settings!!.nightscoutUrl!!, settings.nightscoutToken, from, to)
                .fold(
                    onSuccess = {
                        nsOk = true
                        it
                    },
                    onFailure = { e ->
                        nsError = e.message
                        emptyList()
                    },
                )
        } else {
            nsError = "Nightscout URL nie je nastavené — export obsahuje len inzulín."
            emptyList()
        }

        val file = when (format) {
            DoctorExportFormat.CSV -> writeCsv(
                from, to, unit, glucose, doseRows, profiles, insulins, scenes, nsOk, nsError, resolvedMeta,
            )
            DoctorExportFormat.PDF -> writePdf(
                from, to, unit, glucose, doseRows, profiles, insulins, scenes, nsOk, nsError, resolvedMeta,
            )
        }

        return DoctorExportResult(
            file = file,
            glucoseCount = glucose.size,
            doseCount = doseRows.size,
            nightscoutOk = nsOk,
            nightscoutError = nsError,
        )
    }

    private fun writeCsv(
        from: Instant,
        to: Instant,
        unit: GlucoseUnit,
        glucose: List<NightscoutReading>,
        doseRows: List<DoseEntity>,
        profiles: Map<Long, sk.glukoview.insulinlog.data.local.ProfileEntity>,
        insulins: Map<Long, sk.glukoview.insulinlog.data.local.InsulinEntity>,
        scenes: Map<Long, sk.glukoview.insulinlog.data.local.SceneEntity>,
        nsOk: Boolean,
        nsError: String?,
        meta: DoctorExportMeta,
    ): File {
        val zone = ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.append("# GlukoView Inzulín — export pre diabetológa\n")
        meta.profileName?.let { sb.append("# Profil: $it\n") }
        meta.familyName?.let { sb.append("# Rodina: $it\n") }
        sb.append("# Obdobie: ${fmt.format(from)} – ${fmt.format(to)}\n")
        sb.append("# Nightscout: ${if (nsOk) "OK (${glucose.size} meraní)" else "NEDOSTUPNÉ — ${nsError.orEmpty()}"}\n")
        val domainInsulins = insulins.mapValues { it.value.toDomain() }
        val domainDoses = doseRows.map { it.toDomain() }
        val period = ChartMetrics.compute(glucose, domainDoses, domainInsulins, unit)
        if (period.timeInRangePct != null) {
            sb.append(
                "# TIR=${pct(period.timeInRangePct)} · pod=${pct(period.belowPct)} · nad=${pct(period.abovePct)}\n",
            )
        }
        meta.routineSummary?.let { sb.append("# $it\n") }
        if (meta.siteSummaryLines.isNotEmpty()) {
            sb.append("# Miesta / rotácia:\n")
            meta.siteSummaryLines.forEach { sb.append("#   $it\n") }
        }
        if (meta.familyNoteLines.isNotEmpty()) {
            sb.append("# Rodinné poznámky (SJ):\n")
            meta.familyNoteLines.forEach { sb.append("#   $it\n") }
        }
        sb.append("# Toto nie je zdravotnícka pomôcka.\n")
        sb.append(
            "Typ;Datum_cas;Gly_mmol;Gly_mgdl;Trend;Inzulin;Kategoria;Jednotky;Profil;Scena;SJ;Sacharidy_g;Miesto_vpichu;Poznamka;Gly_pri_davke\n",
        )

        data class Event(val at: Instant, val line: String)
        val events = mutableListOf<Event>()

        for (g in glucose) {
            val mmol = GlucoseUnits.convert(g.sgvMgdl, GlucoseUnit.MGDL, GlucoseUnit.MMOL)
            val mgdl = g.sgvMgdl
            events += Event(
                g.date,
                listOf(
                    "GLYKEMIA",
                    fmt.format(g.date),
                    GlucoseUnits.format(mmol, GlucoseUnit.MMOL),
                    GlucoseUnits.format(mgdl, GlucoseUnit.MGDL),
                    g.directionRaw.orEmpty(),
                    "", "", "", "", "", "", "", "", "", "",
                ).joinToString(";"),
            )
        }

        for (d in doseRows) {
            val p = profiles[d.profileId]?.name.orEmpty()
            val i = insulins[d.insulinId]
            val s = d.sceneId?.let { scenes[it]?.name }.orEmpty()
            val cat = if (i?.category == "basal") "bazalny" else "rychly"
            val site = Formatters.siteLabel(d.injectionSite)
            val doseGly = d.glucoseValue?.toString().orEmpty()
            events += Event(
                Instant.ofEpochMilli(d.administeredAtEpochMs),
                listOf(
                    "INZULIN",
                    fmt.format(Instant.ofEpochMilli(d.administeredAtEpochMs)),
                    "", "",
                    d.glucoseTrend.orEmpty(),
                    i?.name.orEmpty(),
                    cat,
                    d.units.toString(),
                    p,
                    s,
                    d.carbsSj?.toString().orEmpty(),
                    d.carbsGrams?.toString().orEmpty(),
                    site,
                    (d.note ?: "").replace(';', ','),
                    doseGly,
                ).joinToString(";") { it.replace("\n", " ") },
            )
        }

        events.sortedBy { it.at }.forEach { sb.append(it.line).append('\n') }
        sb.append("# Preferovana_jednotka_UI=${unit.toApi()}\n")

        val file = File(context.cacheDir, "glukoview-lekar-export.csv")
        file.writeText(sb.toString(), Charsets.UTF_8)
        return file
    }

    private fun writePdf(
        from: Instant,
        to: Instant,
        unit: GlucoseUnit,
        glucose: List<NightscoutReading>,
        doseRows: List<DoseEntity>,
        profiles: Map<Long, sk.glukoview.insulinlog.data.local.ProfileEntity>,
        insulins: Map<Long, sk.glukoview.insulinlog.data.local.InsulinEntity>,
        scenes: Map<Long, sk.glukoview.insulinlog.data.local.SceneEntity>,
        nsOk: Boolean,
        nsError: String?,
        meta: DoctorExportMeta,
    ): File {
        val zone = ZoneId.systemDefault()
        val dayFmt = DateTimeFormatter.ofPattern("d. M. yyyy").withZone(zone)
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        val rangeFmt = DateTimeFormatter.ofPattern("d. M. yyyy").withZone(zone)
        val unitLabel = if (unit == GlucoseUnit.MMOL) "mmol/L" else "mg/dL"

        val domainInsulins = insulins.mapValues { it.value.toDomain() }
        val domainDoses = doseRows.map { it.toDomain() }
        val period = ChartMetrics.compute(glucose, domainDoses, domainInsulins, unit)
        val daily = ReportAnalytics.dailyRows(glucose, domainDoses, domainInsulins, unit, zone)
        val hypos = ReportAnalytics.hypoEpisodes(glucose, unit)
        val periodDays = Duration.between(from, to).toDays().coerceAtLeast(1)
        val useDayPanels = periodDays <= 8 && glucose.isNotEmpty()

        val byDayDoses = doseRows.groupBy {
            Instant.ofEpochMilli(it.administeredAtEpochMs).atZone(zone).toLocalDate()
        }
        val byDayGlucose = glucose.groupBy { it.date.atZone(zone).toLocalDate() }
        val days = (byDayGlucose.keys + byDayDoses.keys).toSortedSet()

        val doc = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val titlePaint = Paint().apply {
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isAntiAlias = true
            color = 0xFF1A2332.toInt()
        }
        val body = Paint().apply {
            textSize = 10f
            isAntiAlias = true
            color = 0xFF1A2332.toInt()
        }
        val small = Paint().apply {
            textSize = 8.5f
            isAntiAlias = true
            color = 0xFF555555.toInt()
        }
        val mono = Paint().apply {
            textSize = 8f
            isAntiAlias = true
            color = 0xFF1A2332.toInt()
            typeface = Typeface.MONOSPACE
        }
        val axisPaint = Paint().apply {
            strokeWidth = 1f
            color = 0xFFCCCCCC.toInt()
            isAntiAlias = true
            style = Paint.Style.STROKE
        }
        val gridPaint = Paint().apply {
            strokeWidth = 0.6f
            color = 0xFFEEEEEE.toInt()
            isAntiAlias = true
            style = Paint.Style.STROKE
        }
        val glucosePaint = Paint().apply {
            strokeWidth = 1.6f
            color = 0xFF2E7D32.toInt()
            isAntiAlias = true
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val targetBand = Paint().apply {
            color = 0x222E7D32
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        val bolusPaint = Paint().apply {
            color = 0xFFE53935.toInt()
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        val basalPaint = Paint().apply {
            color = 0xFF1E88E5.toInt()
            style = Paint.Style.FILL
            isAntiAlias = true
        }

        var pageNumber = 1
        fun newPage(): Pair<PdfDocument.Page, Canvas> {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber++).create()
            val page = doc.startPage(pageInfo)
            return page to page.canvas
        }

        var (page, canvas) = newPage()
        var y = 36f

        fun ensureSpace(needed: Float) {
            if (y + needed > pageHeight - 36) {
                doc.finishPage(page)
                val next = newPage()
                page = next.first
                canvas = next.second
                y = 36f
            }
        }

        fun line(text: String, paint: Paint = body, gap: Float = 13f) {
            ensureSpace(gap + 2)
            canvas.drawText(text, 40f, y, paint)
            y += gap
        }

        fun drawChartWindow(
            gPoints: List<NightscoutReading>,
            dPoints: List<DoseEntity>,
            winFrom: Instant,
            winTo: Instant,
            chartH: Float,
        ) {
            ensureSpace(chartH + 28f)
            val left = 50f
            val right = pageWidth - 40f
            val top = y
            val bottom = y + chartH
            val fromMs = winFrom.toEpochMilli().toDouble()
            val toMs = winTo.toEpochMilli().toDouble().coerceAtLeast(fromMs + 1.0)
            val spanMs = toMs - fromMs
            val gValues = gPoints.map {
                GlucoseUnits.convert(it.sgvMgdl, GlucoseUnit.MGDL, unit)
            }
            val yMin: Double
            val yMax: Double
            if (unit == GlucoseUnit.MMOL) {
                yMin = 2.0
                yMax = maxOf(12.0, (gValues.maxOrNull() ?: 10.0) + 1.0)
            } else {
                yMin = 40.0
                yMax = maxOf(220.0, (gValues.maxOrNull() ?: 180.0) + 20.0)
            }
            val ySpan = (yMax - yMin).coerceAtLeast(1.0)
            fun xOf(ms: Long): Float = (left + ((ms - fromMs) / spanMs) * (right - left)).toFloat()
            fun yOf(v: Double): Float = (bottom - ((v - yMin) / ySpan) * (bottom - top)).toFloat()

            val bandLo = ChartMetrics.targetLow(unit)
            val bandHi = ChartMetrics.targetHigh(unit)
            canvas.drawRect(
                left,
                yOf(bandHi.coerceIn(yMin, yMax)),
                right,
                yOf(bandLo.coerceIn(yMin, yMax)),
                targetBand,
            )
            for (i in 0..4) {
                val v = yMin + ySpan * i / 4
                val gy = yOf(v)
                canvas.drawLine(left, gy, right, gy, gridPaint)
                canvas.drawText(GlucoseUnits.format(v, unit), 12f, gy + 3f, small)
            }
            canvas.drawRect(left, top, right, bottom, axisPaint)

            if (gPoints.size >= 2) {
                val path = android.graphics.Path()
                gPoints.sortedBy { it.date }.forEachIndexed { idx, g ->
                    val v = GlucoseUnits.convert(g.sgvMgdl, GlucoseUnit.MGDL, unit)
                    val px = xOf(g.date.toEpochMilli())
                    val py = yOf(v.coerceIn(yMin, yMax))
                    if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                canvas.drawPath(path, glucosePaint)
            } else if (gPoints.size == 1) {
                val g = gPoints.first()
                val v = GlucoseUnits.convert(g.sgvMgdl, GlucoseUnit.MGDL, unit)
                canvas.drawCircle(xOf(g.date.toEpochMilli()), yOf(v.coerceIn(yMin, yMax)), 2.5f, glucosePaint)
            }

            for (d in dPoints) {
                val px = xOf(d.administeredAtEpochMs)
                if (px < left || px > right) continue
                val isBasal = insulins[d.insulinId]?.category == "basal"
                val paint = if (isBasal) basalPaint else bolusPaint
                val path = android.graphics.Path().apply {
                    moveTo(px, bottom)
                    lineTo(px - 4f, bottom - 10f)
                    lineTo(px + 4f, bottom - 10f)
                    close()
                }
                canvas.drawPath(path, paint)
            }
            y = bottom + 14f
        }

        // —— Hlavička ——
        line("GlukoView Inzulín — správa pre diabetológa", titlePaint, 20f)
        val who = listOfNotNull(
            meta.profileName?.let { "Profil: $it" },
            meta.familyName?.let { "Rodina: $it" },
        ).joinToString(" · ")
        if (who.isNotBlank()) line(who, body)
        line("Obdobie: ${rangeFmt.format(from)} – ${rangeFmt.format(to)}", body)
        line(
            if (nsOk) "Nightscout CGM: ${glucose.size} meraní"
            else "Nightscout: nedostupné (${nsError ?: "—"})",
            small,
        )
        if (period.average != null) {
            line(
                "Glykémia ($unitLabel): priemer ${GlucoseUnits.format(period.average, unit)}, " +
                    "min ${GlucoseUnits.format(period.min ?: 0.0, unit)}, " +
                    "max ${GlucoseUnits.format(period.max ?: 0.0, unit)}",
                body,
            )
        }
        if (period.timeInRangePct != null) {
            line(
                "TIR ${pct(period.timeInRangePct)} · pod cieľom ${pct(period.belowPct)} · " +
                    "nad cieľom ${pct(period.abovePct)} (pásmo ${GlucoseUnits.format(ChartMetrics.targetLow(unit), unit)}–" +
                    "${GlucoseUnits.format(ChartMetrics.targetHigh(unit), unit)} $unitLabel)",
                body,
            )
        }
        line(
            "Inzulín: ${doseRows.size} dávok · bolus ${Formatters.units(period.bolusTotal)} · " +
                "bazál ${Formatters.units(period.basalTotal)}",
            body,
        )
        meta.routineSummary?.let { line(it, small, 12f) }
        line("Toto nie je zdravotnícka pomôcka.", small, 16f)

        // —— Miesta / rotácia ——
        if (meta.siteSummaryLines.isNotEmpty()) {
            line("Miesta / rotácia (iPort · CGM · vpich)", titlePaint, 16f)
            for (s in meta.siteSummaryLines) {
                line(s, small, 11f)
            }
            y += 6f
        }

        // —— Rodinné poznámky (SJ) ——
        if (meta.familyNoteLines.isNotEmpty()) {
            line("Rodinné poznámky (typické SJ / g)", titlePaint, 16f)
            for (n in meta.familyNoteLines) {
                line("  $n", small, 11f)
            }
            y += 6f
        }

        // —— Graf(y) ——
        if (useDayPanels) {
            line("Denné panely CGM + inzulín", titlePaint, 16f)
            for (day in days) {
                val gDay = byDayGlucose[day].orEmpty()
                val dDay = byDayDoses[day].orEmpty()
                if (gDay.isEmpty() && dDay.isEmpty()) continue
                line(dayFmt.format(day.atStartOfDay(zone)), body, 12f)
                val dayStart = day.atStartOfDay(zone).toInstant()
                val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant()
                drawChartWindow(gDay, dDay, dayStart, dayEnd, chartH = 90f)
            }
            canvas.drawText("Zelená = CGM · červený △ = bolus · modrý △ = bazál", 40f, y, small)
            y += 16f
        } else if (glucose.isNotEmpty() || doseRows.isNotEmpty()) {
            line("Prehľad obdobia", titlePaint, 16f)
            drawChartWindow(glucose, doseRows, from, to, chartH = 200f)
            canvas.drawText(
                "Zelená = CGM · červený △ = bolus · modrý △ = bazál · pásmo = cieľ",
                40f,
                y,
                small,
            )
            y += 18f
        }

        // —— Denná tabuľka ——
        line("Denná tabuľka (G · TIR · bolus · bazál)", titlePaint, 16f)
        if (daily.isEmpty()) {
            line("Žiadne dáta v období.", small)
        } else {
            line(
                String.format("%-12s %4s %6s %5s %5s %6s %6s", "Deň", "n", "avg", "TIR%", "pod%", "bolus", "bazál"),
                mono,
                11f,
            )
            for (row in daily) {
                val avg = row.average?.let { GlucoseUnits.format(it, unit) } ?: "—"
                val tir = row.tirPct?.let { String.format("%.0f", it) } ?: "—"
                val below = row.belowPct?.let { String.format("%.0f", it) } ?: "—"
                line(
                    String.format(
                        "%-12s %4d %6s %5s %5s %6s %6s",
                        dayFmt.format(row.date.atStartOfDay(zone)),
                        row.glucoseCount,
                        avg,
                        tir,
                        below,
                        Formatters.units(row.bolusTotal),
                        Formatters.units(row.basalTotal),
                    ),
                    mono,
                    11f,
                )
            }
        }
        y += 8f

        // —— Hypo ——
        if (hypos.isNotEmpty()) {
            line("Najnižšie hypo epizódy (< ${GlucoseUnits.format(ChartMetrics.targetLow(unit), unit)} $unitLabel)", titlePaint, 16f)
            for (h in hypos) {
                line(
                    "  ${dayFmt.format(h.startedAt)} ${timeFmt.format(h.startedAt)}  " +
                        "najnižšie ${GlucoseUnits.format(h.nadirValue, unit)} $unitLabel " +
                        "(${h.readingCount} bodov, o ${timeFmt.format(h.nadirAt)})",
                    small,
                    11f,
                )
            }
            y += 6f
        }

        // —— Dávky ——
        line("Podaný inzulín", titlePaint, 18f)
        if (doseRows.isEmpty()) {
            line("Žiadne dávky v období.", small)
        } else {
            for (day in days) {
                val dDay = byDayDoses[day].orEmpty().sortedBy { it.administeredAtEpochMs }
                if (dDay.isEmpty()) continue
                ensureSpace(28f)
                line(dayFmt.format(day.atStartOfDay(zone)), body, 14f)
                for (d in dDay) {
                    val i = insulins[d.insulinId]
                    val p = profiles[d.profileId]?.name.orEmpty()
                    val s = d.sceneId?.let { scenes[it]?.name }
                    val site = Formatters.siteLabel(d.injectionSite)
                    val extras = listOfNotNull(
                        s,
                        site.takeIf { it.isNotBlank() },
                        d.carbsSj?.let { "SJ $it" },
                        d.carbsGrams?.let { "${it}g" },
                        d.glucoseValue?.let { "G $it" },
                        d.note?.takeIf { it.isNotBlank() }?.let { "„${it.take(60)}“" },
                        p.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    val text = "  ${timeFmt.format(Instant.ofEpochMilli(d.administeredAtEpochMs))}  " +
                        "${Formatters.units(d.units)} ${i?.name ?: "?"} " +
                        "(${if (i?.category == "basal") "bazál" else "bolus"})" +
                        (if (extras.isNotBlank()) " · $extras" else "")
                    line(text, small, 11f)
                }
                y += 4f
            }
        }

        doc.finishPage(page)
        val file = File(context.cacheDir, "glukoview-lekar-export.pdf")
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        return file
    }

    private fun pct(value: Double?): String =
        value?.let { String.format("%.0f%%", it) } ?: "—"

    private fun formatSiteSummary(
        placements: List<SitePlacement>,
        currentDoseSite: String?,
    ): List<String> {
        val zone = ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ofPattern("d. M. H:mm").withZone(zone)
        val lines = mutableListOf<String>()
        if (!currentDoseSite.isNullOrBlank()) {
            lines += "Aktuálne miesto pre dávku: ${Formatters.siteLabel(currentDoseSite)}"
        }
        for (kind in SiteKind.entries) {
            val active = SiteRotation.activePlacement(placements, kind)
            val stats = SiteRotation.statsForKind(placements, kind)
                .filter { it.placementCount > 0 }
                .take(5)
            if (active == null && stats.isEmpty()) continue
            lines += "${kind.labelSk()}:"
            active?.let {
                val region = BodyRegion.fromId(it.regionId)?.labelSk ?: it.regionId
                lines += "  aktuálne: $region (od ${fmt.format(it.placedAt)})"
            }
            for (s in stats) {
                val days = s.daysSinceLast?.let { "${it}d" } ?: "—"
                val reuse = if (s.reuseOk) "OK znova" else "ešte počkať"
                lines += "  ${s.region.labelSk}: pred $days · ${s.placementCount}× · $reuse (≥${s.reuseAfterDays}d)"
            }
        }
        return lines
    }
}
