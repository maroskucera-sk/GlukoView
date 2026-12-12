package sk.glukoview.insulinlog.domain

import java.time.Instant

/**
 * Rodinná poznámka — hlavne typické sacharidy / SJ podľa jedla.
 * Nie je to denník jedál, len rýchla „ťaháčka“ (napr. pre dcéru).
 */
data class FamilyNote(
    val localId: Long = 0,
    val key: String,
    val title: String,
    val carbsSj: Double? = null,
    val carbsGrams: Double? = null,
    val bodyText: String? = null,
    val sortOrder: Int = 0,
    val updatedAt: Instant = Instant.now(),
) {
    fun summaryLine(): String {
        val carbs = listOfNotNull(
            carbsSj?.let { "SJ $it" },
            carbsGrams?.let { "${it}g" },
        ).joinToString(" · ")
        val note = bodyText?.takeIf { it.isNotBlank() }?.take(80)
        return listOfNotNull(title, carbs.takeIf { it.isNotBlank() }, note)
            .joinToString(" — ")
    }
}

object FamilyNoteSeeds {
    val defaults: List<FamilyNote>
        get() = listOf(
            FamilyNote(key = "breakfast", title = "Raňajky", sortOrder = 10),
            FamilyNote(key = "morning_snack", title = "Desiata", sortOrder = 20),
            FamilyNote(key = "lunch", title = "Obed", sortOrder = 30),
            FamilyNote(key = "afternoon_snack", title = "Olovrant", sortOrder = 40),
            FamilyNote(key = "dinner", title = "Večera", sortOrder = 50),
            FamilyNote(key = "late_snack", title = "Druhá večera", sortOrder = 60),
            FamilyNote(key = "other", title = "Iné / poznámka", sortOrder = 90),
        )
}
