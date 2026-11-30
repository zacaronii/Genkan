package app.genkan.launch

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.appsStore: DataStore<Preferences> by preferencesDataStore(name = "apps")

/**
 * The owner's choices in the app drawer (AppChoices), by target (AppEntry.target): the apps
 * pinned (in pin order; the Favorites the drawer kept before carry over as they are), hidden,
 * and shown.
 */
@Singleton
class AppFavorites @Inject constructor(@ApplicationContext private val context: Context) {
    val choices: Flow<AppChoices> = context.appsStore.data.map(::read)

    /** Pins [target], or unpins it when it was (AppDrawer.togglePin). */
    suspend fun togglePin(target: String) = change { AppDrawer.togglePin(it, target) }

    /** Hides [app], or shows it when it was hidden (AppDrawer.toggleHidden). */
    suspend fun toggleHidden(app: DrawerApp, emulators: Set<String>) = change { AppDrawer.toggleHidden(it, app, emulators) }

    private suspend fun change(how: (AppChoices) -> AppChoices) {
        context.appsStore.edit { prefs ->
            val after = how(read(prefs))
            prefs[FAVORITES] = encode(after.pinned)
            prefs[HIDDEN] = encode(after.hidden.sorted())
            prefs[SHOWN] = encode(after.shown.sorted())
        }
    }

    companion object {
        /** The pins, under the key the drawer's Favorites were kept by. */
        private val FAVORITES = stringPreferencesKey("favorites")
        private val HIDDEN = stringPreferencesKey("hidden")
        private val SHOWN = stringPreferencesKey("shown")

        private fun read(prefs: Preferences) =
            AppChoices(decode(prefs[FAVORITES]), decode(prefs[HIDDEN]).toSet(), decode(prefs[SHOWN]).toSet())

        fun encode(targets: List<String>): String = targets.joinToString("\n")

        fun decode(stored: String?): List<String> = stored.orEmpty().split('\n').filter { it.isNotBlank() }
    }
}
