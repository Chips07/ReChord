package com.music.bitchord.ui.haptics

import androidx.compose.runtime.Composable
import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle
import platform.UIKit.UINotificationFeedbackGenerator
import platform.UIKit.UINotificationFeedbackType
import platform.UIKit.UISelectionFeedbackGenerator

/** The phone's haptic vocabulary on Taptic Engine generators. */
actual class Haptics {
    private val light = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleLight)
    private val medium = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleMedium)
    private val heavy = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleHeavy)
    private val selection = UISelectionFeedbackGenerator()
    private val notification = UINotificationFeedbackGenerator()

    actual fun play(haptic: Haptic) = when (haptic) {
        Haptic.Tick -> selection.selectionChanged()
        Haptic.Select, Haptic.ToggleOn, Haptic.ToggleOff -> light.impactOccurred()
        Haptic.Slam -> heavy.impactOccurred()
        Haptic.Expand -> notification.notificationOccurred(UINotificationFeedbackType.UINotificationFeedbackTypeSuccess)
        else -> medium.impactOccurred()
    }
}

private val SharedHaptics by lazy { Haptics() }

@Composable
actual fun rememberHaptics(): Haptics = SharedHaptics
