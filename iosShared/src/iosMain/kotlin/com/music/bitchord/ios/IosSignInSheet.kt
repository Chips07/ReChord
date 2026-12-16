package com.music.bitchord.ios

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What signing in brings, before Google's own page: Continue opens it in the secure web sheet;
 * Not now, the close button or a tap outside leaves things as they were.
 */
internal object IosSignInPrompt {
    val shown = MutableStateFlow(false)
    fun show() { shown.value = true }
}

@Composable
internal fun IosSignInSheet() {
    val shown by IosSignInPrompt.shown.collectAsState()
    val dismiss = { IosSignInPrompt.shown.value = false }
    AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).pointerInput(Unit) { detectTapGestures { dismiss() } })
    }
    AnimatedVisibility(shown, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            SheetBody(
                onContinue = { dismiss(); IosAccount.signIn() },
                onDismiss = dismiss,
            )
        }
    }
}

@Composable
private fun SheetBody(onContinue: () -> Unit, onDismiss: () -> Unit) {
    val colors = LocalIosColors.current
    Column(
        Modifier.padding(8.dp).navigationBarsPadding().widthIn(max = 520.dp).fillMaxWidth()
            .clip(RoundedCornerShape(38.dp)).background(colors.card)
            .pointerInput(Unit) { detectTapGestures { } } // taps on the sheet stay on it
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(width = 36.dp, height = 5.dp).clip(CircleShape).background(colors.on3.copy(alpha = 0.5f)))
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            GlassRoundButton(Icons.Rounded.Close, "Close", Modifier.size(36.dp), onClick = onDismiss)
        }
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)).background(colors.on), contentAlignment = Alignment.Center) {
            Text("R", color = colors.background, fontSize = 34.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(16.dp))
        Text("Sign in with Google", color = colors.on, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text("Bring your YouTube Music library into ReChord.", color = colors.on2, fontSize = 15.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Benefit(Icons.Rounded.FavoriteBorder, "Likes and playlists", "Your library, kept in sync")
            Benefit(Icons.Rounded.AutoAwesome, "Your mixes", "Home shelves made for you")
            Benefit(Icons.Rounded.History, "History", "What you played, on every device")
        }
        Spacer(Modifier.height(24.dp))
        Box(
            Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(CircleShape).background(colors.on)
                .clickable(onClickLabel = "Continue with Google", onClick = onContinue),
            contentAlignment = Alignment.Center,
        ) {
            Text("Continue with Google", color = colors.background, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
        }
        Text(
            "Not now", color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(CircleShape).clickable(onClick = onDismiss).padding(horizontal = 20.dp, vertical = 14.dp),
        )
        Text(
            "Google's own sign-in page opens in a secure sheet. Your password goes to Google only; ReChord keeps the session on this device.",
            color = colors.on3, fontSize = 12.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}

@Composable
private fun Benefit(icon: ImageVector, title: String, subtitle: String) {
    val colors = LocalIosColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(colors.tile), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = colors.on, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = colors.on3, fontSize = 13.sp)
        }
    }
}
