package com.music.bitchord.desktop

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A second launch must not run beside the first, and must bring the first forward instead. */
class DesktopSingleInstanceTest {

    @Test
    fun aSecondClaimIsRefusedAndAsksTheFirstForItsWindow() {
        val dir = Files.createTempDirectory("rechord-instance")
        val focused = CountDownLatch(1)
        assertTrue(DesktopSingleInstance.claim(dir) { focused.countDown() })
        assertFalse(DesktopSingleInstance.claim(dir) { error("the refused launch must not be focused") })
        assertTrue(focused.await(5, TimeUnit.SECONDS), "the running instance was never asked to show itself")
    }

    @Test
    fun anotherStateFolderIsItsOwnInstance() {
        assertTrue(DesktopSingleInstance.claim(Files.createTempDirectory("rechord-a")) {})
        assertTrue(DesktopSingleInstance.claim(Files.createTempDirectory("rechord-b")) {})
    }
}
