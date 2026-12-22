package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeEventDto
import com.nexusia.mobile.notifications.InMemoryNotificationStore
import com.nexusia.mobile.notifications.NexusNotificationType
import com.nexusia.mobile.notifications.NotificationEventMapper
import com.nexusia.mobile.voice.AppVoiceCommand
import com.nexusia.mobile.voice.VoiceCommandParser
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase10NotificationsTest {

    @Test
    fun deduplicatesEventsAndTracksUnreadCount() {
        val store = InMemoryNotificationStore()
        val ev = BridgeEventDto(
            seq = 42L,
            eventType = "job_completed",
            conversationId = "conv-1",
            jobId = "job-1",
            payload = buildJsonObject {
                put("project_id", "calculadora")
                put("project_name", "CALCULADORA")
            },
            compactSummary = "Añadida función multiplicar",
            createdAt = "2026-12-21T10:30:00Z",
        )
        val item1 = NotificationEventMapper.fromBridgeEvent(ev)
        assertNotNull(item1)
        assertEquals("conversation", item1!!.targetRoute)
        assertTrue(store.addIfNotDuplicate(item1))
        // Mismo seq + tipo -> duplicado ignorado
        assertFalse(store.addIfNotDuplicate(item1.copy(id = "other-id")))
        assertEquals(1, store.items.value.size)

        store.markRead(item1.id)
        assertTrue(store.items.value.first().read)
    }

    @Test
    fun mapsApprovalAndConflictDeepLinksAndRespectsPreferences() {
        val store = InMemoryNotificationStore()
        val approvalEv = BridgeEventDto(
            seq = 50L,
            eventType = "approval_requested",
            conversationId = "conv-2",
            jobId = "job-2",
            compactSummary = "Autorizar run_command",
        )
        val approvalItem = NotificationEventMapper.fromBridgeEvent(approvalEv)!!
        assertEquals(NexusNotificationType.APPROVAL_PENDING, approvalItem.type)
        assertEquals("activity", approvalItem.targetRoute)

        val conflictEv = BridgeEventDto(
            seq = 51L,
            eventType = "activity_conflict",
            payload = buildJsonObject { put("project_id", "sandbox-pruebas") },
            compactSummary = "Conflicto detectado",
        )
        val conflictItem = NotificationEventMapper.fromBridgeEvent(conflictEv)!!
        assertEquals("project_summary", conflictItem.targetRoute)

        // Privacidad en pantalla bloqueada activa por defecto
        assertTrue(store.preferences.value.hideSensitiveOnLockScreen)
        store.updatePreferences { prefs ->
            val m = prefs.enabledTypes.toMutableMap()
            m[NexusNotificationType.JOB_COMPLETED.name] = false
            prefs.copy(enabledTypes = m)
        }
        assertFalse(store.preferences.value.isTypeEnabled(NexusNotificationType.JOB_COMPLETED))
    }

    @Test
    fun parsesNotificationVoiceCommandsWithoutAllowingVoiceApproval() {
        assertEquals(AppVoiceCommand.OpenNotifications, VoiceCommandParser.parse("Nexus, abre notificaciones"))
        assertEquals(AppVoiceCommand.ReadNotifications, VoiceCommandParser.parse("Nexus, lee mis notificaciones"))
        val blocked = VoiceCommandParser.parse("Nexus, aprueba la autorización")
        assertTrue(blocked is AppVoiceCommand.RequiresManualConfirmation)
    }
}
