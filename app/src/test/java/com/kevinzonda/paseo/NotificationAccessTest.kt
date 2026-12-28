package com.kevinzonda.paseo

import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_HIGH
import android.app.NotificationManager.IMPORTANCE_NONE
import com.kevinzonda.paseo.feature.notifications.NotificationAccess
import com.kevinzonda.paseo.feature.notifications.notificationAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationAccessTest {
    @Test fun appBlockTakesPrecedenceOverChannelSettings() {
        assertEquals(NotificationAccess.AppBlocked, notificationAccess(false, IMPORTANCE_DEFAULT, IMPORTANCE_HIGH))
        assertEquals(NotificationAccess.AppBlocked, notificationAccess(false, IMPORTANCE_NONE, IMPORTANCE_NONE))
    }

    @Test fun grantedPermissionDoesNotOverrideBlockedOrMissingChannels() {
        for (messages in listOf(IMPORTANCE_NONE, null)) {
            for (actions in listOf(IMPORTANCE_NONE, null)) {
                assertEquals(NotificationAccess.ChannelsBlocked, notificationAccess(true, messages, actions))
            }
        }
    }

    @Test fun restoringEitherChannelIsEnoughForChatAlerts() {
        assertEquals(NotificationAccess.Available, notificationAccess(true, IMPORTANCE_DEFAULT, IMPORTANCE_NONE))
        assertEquals(NotificationAccess.Available, notificationAccess(true, IMPORTANCE_NONE, IMPORTANCE_HIGH))
        assertEquals(NotificationAccess.Available, notificationAccess(true, IMPORTANCE_DEFAULT, IMPORTANCE_HIGH))
    }
}
