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

/** The apps pinned to the drawer's Favorites row, by target (AppEntry.target), in the order pinned. */
@Singleton
class AppFavorites @Inject constructor(@ApplicationContext private val context: Context) {
    val pinned: Flow<List<String>> = context.appsStore.data.map { decode(it[FAVORITES]) }

    /** Pins [target], or unpins it when it was (AppDrawer.togglePin). */
    suspend fun toggle(target: String) {
        context.appsStore.edit { it[FAVORITES] = encode(AppDrawer.togglePin(decode(it[FAVORITES]), target)) }
    }

    companion object {
        private val FAVORITES = stringPreferencesKey("favorites")

        fun encode(targets: List<String>): String = targets.joinToString("\n")

        fun decode(stored: String?): List<String> = stored.orEmpty().split('\n').filter { it.isNotBlank() }
    }
}
