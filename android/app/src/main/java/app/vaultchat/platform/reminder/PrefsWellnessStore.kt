package app.vaultchat.platform.reminder

import android.content.Context
import app.vaultchat.data.wellness.SavedWellness
import app.vaultchat.data.wellness.WellnessStore
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The reminders' copy on this phone (D-37), in the app's private storage (left out of backups like all app data). */
class PrefsWellnessStore(context: Context) : WellnessStore {
    private val prefs = context.applicationContext.getSharedPreferences("wellness", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): SavedWellness? = try {
        prefs.getString(KEY, null)?.let { json.decodeFromString(SavedWellness.serializer(), it) }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    override fun save(value: SavedWellness?) {
        val text = value?.let { json.encodeToString(SavedWellness.serializer(), it) }
        prefs.edit().apply { if (text == null) remove(KEY) else putString(KEY, text) }.apply()
    }

    private companion object {
        const val KEY = "saved"
    }
}
