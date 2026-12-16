package com.music.bitchord.playback

import com.music.bitchord.data.model.QueueTier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyQueueTierTest {

    @Test
    fun aSongQueuedOnPurposeIsSharedWithTheParty() {
        assertTrue(QueueTier.USER_QUEUE.isSharedInParty())
    }

    @Test
    fun theRestOfAPlaylistOrAlbumStaysOut() {
        assertFalse(QueueTier.CONTEXT.isSharedInParty())
    }

    @Test
    fun suggestedSongsStayOut() {
        assertFalse(QueueTier.AUTOPLAY.isSharedInParty())
    }
}
