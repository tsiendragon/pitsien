package com.sam.pidash.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LastSessionStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun reset() {
        runBlocking { context.configStore.edit { it.clear() } }
    }

    @Test fun savedSessionCanBeReadAndCleared() = runBlocking {
        val store = DataStoreLastSessionStore(context)
        val expected = LastSession("backend", "process", 1234)
        assertNull(store.last.first())
        store.save(expected)
        assertEquals(expected, store.last.first())
        assertEquals(expected, DataStoreLastSessionStore(context).last.first())
        store.clear()
        assertNull(store.last.first())
    }

    @Test fun malformedStoredValueReturnsNullWithoutThrowing() = runBlocking {
        context.configStore.edit { it[stringPreferencesKey("last_live_session")] = "{not-json" }
        assertNull(DataStoreLastSessionStore(context).last.first())
    }
}
