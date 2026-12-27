package com.hycnyl.ehbinder.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.hycnyl.ehbinder.site.Site
import kotlinx.coroutines.flow.*

private val Context.settingsStore by preferencesDataStore("ehbinder")
data class PreferencesState(
    val theme: String = "system", val dynamic: Boolean = true, val site: Site = Site.E,
    val original: Boolean = true, val auto: Boolean = true, val unmetered: Boolean = false,
    val japanese: Boolean = false, val tree: String = "", val profile: String = "mihon-cbz-v1",
)
class Settings(context: Context) {
    private val store = context.settingsStore
    private val theme = stringPreferencesKey("theme")
    private val dynamic = booleanPreferencesKey("dynamic")
    private val site = stringPreferencesKey("site")
    private val original = booleanPreferencesKey("original")
    private val auto = booleanPreferencesKey("auto")
    private val unmetered = booleanPreferencesKey("unmetered")
    private val japanese = booleanPreferencesKey("japanese")
    private val tree = stringPreferencesKey("tree")
    private val profile = stringPreferencesKey("profile")
    private fun parse(p: Preferences) = PreferencesState(
        p[theme] ?: "system", p[dynamic] ?: true, Site.entries.find { it.name == p[site] } ?: Site.E,
        p[original] ?: true, p[auto] ?: true, p[unmetered] ?: false, p[japanese] ?: false,
        p[tree].orEmpty(), p[profile] ?: "mihon-cbz-v1",
    )
    val flow = store.data.map(::parse)
    suspend fun change(update: PreferencesState.() -> PreferencesState) {
        store.edit { p ->
            val s = parse(p).update()
            p[theme] = s.theme
            p[dynamic] = s.dynamic
            p[site] = s.site.name
            p[original] = s.original
            p[auto] = s.auto
            p[unmetered] = s.unmetered
            p[japanese] = s.japanese
            p[tree] = s.tree
            p[profile] = s.profile
        }
    }
}
