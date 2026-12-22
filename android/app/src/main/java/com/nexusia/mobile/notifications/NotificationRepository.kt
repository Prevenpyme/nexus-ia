package com.nexusia.mobile.notifications

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface NotificationStore {
    val items: StateFlow<List<NexusNotificationItem>>
    val preferences: StateFlow<NotificationPreferences>

    /** Añade una notificación si su `dedupKey` no existe todavía. Devuelve true si es nueva. */
    fun addIfNotDuplicate(item: NexusNotificationItem): Boolean
    fun markRead(id: String)
    fun markAllRead()
    fun delete(id: String)
    fun clearAll()
    fun updatePreferences(transform: (NotificationPreferences) -> NotificationPreferences)
}

class InMemoryNotificationStore : NotificationStore {
    private val _items = MutableStateFlow<List<NexusNotificationItem>>(emptyList())
    override val items: StateFlow<List<NexusNotificationItem>> = _items.asStateFlow()

    private val _prefs = MutableStateFlow(NotificationPreferences())
    override val preferences: StateFlow<NotificationPreferences> = _prefs.asStateFlow()

    override fun addIfNotDuplicate(item: NexusNotificationItem): Boolean {
        val current = _items.value
        if (current.any { it.dedupKey == item.dedupKey }) return false
        _items.value = (listOf(item) + current).take(MAX_ITEMS)
        return true
    }

    override fun markRead(id: String) {
        _items.value = _items.value.map { if (it.id == id) it.copy(read = true) else it }
    }

    override fun markAllRead() {
        _items.value = _items.value.map { it.copy(read = true) }
    }

    override fun delete(id: String) {
        _items.value = _items.value.filterNot { it.id == id }
    }

    override fun clearAll() {
        _items.value = emptyList()
    }

    override fun updatePreferences(transform: (NotificationPreferences) -> NotificationPreferences) {
        _prefs.value = transform(_prefs.value)
    }

    companion object {
        const val MAX_ITEMS = 150
    }
}

class SharedPreferencesNotificationStore(context: Context) : NotificationStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _items = MutableStateFlow(loadItems())
    override val items: StateFlow<List<NexusNotificationItem>> = _items.asStateFlow()

    private val _prefs = MutableStateFlow(loadPreferences())
    override val preferences: StateFlow<NotificationPreferences> = _prefs.asStateFlow()

    @Synchronized
    override fun addIfNotDuplicate(item: NexusNotificationItem): Boolean {
        val current = _items.value
        if (current.any { it.dedupKey == item.dedupKey }) return false
        val updated = (listOf(item) + current).take(InMemoryNotificationStore.MAX_ITEMS)
        _items.value = updated
        persistItems(updated)
        return true
    }

    @Synchronized
    override fun markRead(id: String) {
        val updated = _items.value.map { if (it.id == id) it.copy(read = true) else it }
        _items.value = updated
        persistItems(updated)
    }

    @Synchronized
    override fun markAllRead() {
        val updated = _items.value.map { it.copy(read = true) }
        _items.value = updated
        persistItems(updated)
    }

    @Synchronized
    override fun delete(id: String) {
        val updated = _items.value.filterNot { it.id == id }
        _items.value = updated
        persistItems(updated)
    }

    @Synchronized
    override fun clearAll() {
        _items.value = emptyList()
        persistItems(emptyList())
    }

    @Synchronized
    override fun updatePreferences(transform: (NotificationPreferences) -> NotificationPreferences) {
        val updated = transform(_prefs.value)
        _prefs.value = updated
        prefs.edit().putString(KEY_PREFS, json.encodeToString(updated)).apply()
    }

    private fun loadItems(): List<NexusNotificationItem> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<NexusNotificationItem>>(raw) }
            .getOrDefault(emptyList())
    }

    private fun loadPreferences(): NotificationPreferences {
        val raw = prefs.getString(KEY_PREFS, null) ?: return NotificationPreferences()
        return runCatching { json.decodeFromString<NotificationPreferences>(raw) }
            .getOrDefault(NotificationPreferences())
    }

    private fun persistItems(list: List<NexusNotificationItem>) {
        prefs.edit().putString(KEY_ITEMS, json.encodeToString(list)).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexus_ia_notifications_v1"
        private const val KEY_ITEMS = "items_json"
        private const val KEY_PREFS = "prefs_json"
    }
}
