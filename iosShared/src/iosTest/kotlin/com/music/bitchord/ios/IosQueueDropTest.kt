package com.music.bitchord.ios

import kotlin.test.Test
import kotlin.test.assertEquals

/** A queue row dropped by its handle lands after the playing track, by the queue as it is at the drop. */
class IosQueueDropTest {
    @Test
    fun aDropNeverLandsOnOrAboveThePlayingTrack() {
        // Playing 2; row 6 dragged up 10 rows: as high as it may go is 3.
        assertEquals(3, queueDropTarget(from = 6, rows = -10, current = 2, lastIndex = 9))
        // Down past the end: the last place.
        assertEquals(9, queueDropTarget(from = 6, rows = 10, current = 2, lastIndex = 9))
        assertEquals(5, queueDropTarget(from = 6, rows = -1, current = 2, lastIndex = 9))
    }

    @Test
    fun theBoundsAreTheQueueAtTheDropNotAtTheDragsStart() {
        // The drag began with 2 playing; two tracks ended during it and 4 plays now. A drop two
        // rows up from 5 would, by the old bounds, land on 3: above the playing track, out of
        // Up next. By the live bounds it stays below 4.
        assertEquals(5, queueDropTarget(from = 5, rows = -2, current = 4, lastIndex = 9))
    }

    @Test
    fun nothingAfterThePlayingTrackMeansNoMove() {
        assertEquals(4, queueDropTarget(from = 4, rows = 3, current = 4, lastIndex = 4))
    }

    @Test
    fun withNothingPlayingARowMayGoToTheTop() {
        assertEquals(0, queueDropTarget(from = 3, rows = -10, current = -1, lastIndex = 9))
        assertEquals(5, queueDropTarget(from = 0, rows = 5, current = -1, lastIndex = 9))
    }

    @Test
    fun aRowThatIsNowPlayingOrAboveItStaysPut() {
        // The dragged row became the playing one during the drag: it is not moved.
        assertEquals(4, queueDropTarget(from = 4, rows = 2, current = 4, lastIndex = 9))
        // Or it is above the playing track now (tracks were skipped meanwhile).
        assertEquals(2, queueDropTarget(from = 2, rows = 3, current = 4, lastIndex = 9))
    }
}
