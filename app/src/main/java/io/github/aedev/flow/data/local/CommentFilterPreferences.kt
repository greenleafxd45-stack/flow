package io.github.aedev.flow.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * What the comments list hides: sponsored or promotional comments, and every comment from channels
 * the person blocked. Lives in the profile's settings store, so each profile keeps its own list.
 */
class CommentFilterPreferences(
    private val context: Context,
) {
    private object Keys {
        val HIDE_SPONSORED = booleanPreferencesKey("comment_hide_sponsored")

        /** Entries are `key SEP name`; the key is the channel id, or `name:<author>` when YouTube sent none. */
        val BLOCKED_AUTHORS = stringSetPreferencesKey("comment_blocked_authors")
    }

    private companion object {
        const val SEP = '\u001F'
    }

    val hideSponsored: Flow<Boolean> =
        context.playerPreferencesDataStore.data
            .map { it[Keys.HIDE_SPONSORED] ?: false }
            .distinctUntilChanged()

    /** Blocked comment authors: key to the name shown in the blocked list. */
    val blockedAuthors: Flow<Map<String, String>> =
        context.playerPreferencesDataStore.data
            .map { prefs ->
                (prefs[Keys.BLOCKED_AUTHORS] ?: emptySet())
                    .associate { entry ->
                        val at = entry.indexOf(SEP)
                        if (at < 0) entry to entry else entry.substring(0, at) to entry.substring(at + 1)
                    }
            }.distinctUntilChanged()

    suspend fun setHideSponsored(hide: Boolean) {
        context.playerPreferencesDataStore.edit { it[Keys.HIDE_SPONSORED] = hide }
    }

    suspend fun blockAuthor(
        key: String,
        name: String,
    ) {
        context.playerPreferencesDataStore.edit { prefs ->
            val current = prefs[Keys.BLOCKED_AUTHORS] ?: emptySet()
            prefs[Keys.BLOCKED_AUTHORS] = current.filterNot { it.substringBefore(SEP) == key }.toSet() + "$key$SEP$name"
        }
    }

    suspend fun unblockAuthor(key: String) {
        context.playerPreferencesDataStore.edit { prefs ->
            val current = prefs[Keys.BLOCKED_AUTHORS] ?: return@edit
            prefs[Keys.BLOCKED_AUTHORS] = current.filterNot { it.substringBefore(SEP) == key }.toSet()
        }
    }
}
