package com.sam.pidash.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.sam.pidash.data.remote.pidashJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable
data class LastSession(val backendId: String, val processInstanceId: String, val openedAt: Long)

interface LastSessionStore {
    val last: Flow<LastSession?>
    suspend fun save(value: LastSession)
    suspend fun clear()
}

object NoLastSessionStore : LastSessionStore {
    override val last: Flow<LastSession?> = flowOf(null)
    override suspend fun save(value: LastSession) = Unit
    override suspend fun clear() = Unit
}

/** Stores only navigation identifiers in the app's existing preferences DataStore. */
class DataStoreLastSessionStore(private val context: Context) : LastSessionStore {
    private val key = stringPreferencesKey("last_live_session")

    override val last: Flow<LastSession?> = context.configStore.data.map { prefs ->
        prefs[key]?.let { raw ->
            runCatching { pidashJson.decodeFromString(LastSession.serializer(), raw) }.getOrNull()
        }
    }

    override suspend fun save(value: LastSession) {
        context.configStore.edit { it[key] = pidashJson.encodeToString(LastSession.serializer(), value) }
    }

    override suspend fun clear() {
        context.configStore.edit { it.remove(key) }
    }
}
