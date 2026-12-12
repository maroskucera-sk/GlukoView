package sk.glukoview.insulinlog.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import sk.glukoview.insulinlog.domain.ThemeMode
import java.time.LocalDate

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "user_prefs")

data class SessionPrefs(
    val serverUrl: String? = null,
    val accessKey: String? = null,
    val profileId: Long? = null,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    val isLoggedIn: Boolean
        get() = !serverUrl.isNullOrBlank() && !accessKey.isNullOrBlank() && profileId != null
}

/** Dismiss „chýbajúca rutina“ na konkrétny deň. */
data class RoutineDismissState(
    val date: LocalDate? = null,
    val keys: Set<String> = emptySet(),
    /** true = všetky rutiny na tento deň stíšené („Dnes nie“). */
    val dismissAll: Boolean = false,
)

class UserPreferences(private val context: Context) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val ACCESS_KEY = stringPreferencesKey("access_key")
        val PROFILE_ID = longPreferencesKey("profile_id")
        val THEME = stringPreferencesKey("theme_mode")
        val ROUTINE_DISMISS_DATE = stringPreferencesKey("routine_dismiss_date")
        val ROUTINE_DISMISS_KEYS = stringPreferencesKey("routine_dismiss_keys")
        val ROUTINE_DISMISS_ALL = stringPreferencesKey("routine_dismiss_all")
    }

    val session: Flow<SessionPrefs> = context.dataStore.data.map { prefs ->
        SessionPrefs(
            serverUrl = prefs[Keys.SERVER_URL],
            accessKey = prefs[Keys.ACCESS_KEY],
            profileId = prefs[Keys.PROFILE_ID],
            themeMode = when (prefs[Keys.THEME]) {
                "LIGHT" -> ThemeMode.LIGHT
                "DARK" -> ThemeMode.DARK
                else -> ThemeMode.SYSTEM
            },
        )
    }

    val routineDismiss: Flow<RoutineDismissState> = context.dataStore.data.map { prefs ->
        val date = prefs[Keys.ROUTINE_DISMISS_DATE]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val keys = prefs[Keys.ROUTINE_DISMISS_KEYS]
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
        RoutineDismissState(
            date = date,
            keys = keys,
            dismissAll = prefs[Keys.ROUTINE_DISMISS_ALL] == "1",
        )
    }

    suspend fun saveServer(serverUrl: String, accessKey: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SERVER_URL] = serverUrl.trim().trimEnd('/')
            prefs[Keys.ACCESS_KEY] = accessKey.trim()
        }
    }

    suspend fun saveProfile(profileId: Long) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PROFILE_ID] = profileId
        }
    }

    suspend fun setTheme(mode: ThemeMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.THEME] = mode.name
        }
    }

    suspend fun clearSession() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.SERVER_URL)
            prefs.remove(Keys.ACCESS_KEY)
            prefs.remove(Keys.PROFILE_ID)
        }
    }

    /** Stíši jeden vzor na dnes (alebo obnoví dátum, ak je iný deň). */
    suspend fun dismissRoutineKey(key: String, today: LocalDate = LocalDate.now()) {
        context.dataStore.edit { prefs ->
            val storedDate = prefs[Keys.ROUTINE_DISMISS_DATE]
            val sameDay = storedDate == today.toString()
            val existing = if (sameDay) {
                prefs[Keys.ROUTINE_DISMISS_KEYS]
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.toMutableSet()
                    ?: mutableSetOf()
            } else {
                mutableSetOf()
            }
            existing.add(key)
            prefs[Keys.ROUTINE_DISMISS_DATE] = today.toString()
            prefs[Keys.ROUTINE_DISMISS_KEYS] = existing.joinToString(",")
            if (!sameDay) {
                prefs.remove(Keys.ROUTINE_DISMISS_ALL)
            }
        }
    }

    /** „Dnes nie“ — stíši všetky rutiny do polnoci. */
    suspend fun dismissAllRoutinesToday(today: LocalDate = LocalDate.now()) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ROUTINE_DISMISS_DATE] = today.toString()
            prefs[Keys.ROUTINE_DISMISS_ALL] = "1"
            prefs[Keys.ROUTINE_DISMISS_KEYS] = ""
        }
    }
}
