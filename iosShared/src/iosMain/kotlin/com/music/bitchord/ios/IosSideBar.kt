package com.music.bitchord.ios

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.TabletMac
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The iPad's sidebar, as designed: the ReChord mark, the three tabs, Your library (Liked songs,
 * Downloads, On this iPad, History, with their counts), and Settings and the account at the foot.
 */
@Composable
internal fun IosSideBar(
    current: Tab,
    top: Dp,
    bottom: Dp,
    modifier: Modifier,
    onSelect: (Tab) -> Unit,
    onPage: (LibraryPage) -> Unit,
) {
    val colors = LocalIosColors.current
    val account by IosAccount.state.collectAsState()
    val downloads by IosDownloads.songs.collectAsState()
    val local by IosLocalMusic.songs.collectAsState()
    LaunchedEffect(Unit) { IosLocalMusic.scanOnce() }
    // Painted under the status bar too: the background goes on before the insets.
    Column(
        modifier.background(colors.surface)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Start))
            .padding(top = top + 12.dp, bottom = bottom + 12.dp).padding(horizontal = 12.dp),
    ) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(colors.on), contentAlignment = Alignment.Center) {
                    Text("R", color = colors.background, fontSize = 18.sp, fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.width(10.dp))
                Text("ReChord", color = colors.on, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.height(12.dp))
            Tab.entries.forEach { tab ->
                SideRow(tab.icon, tab.label, selected = tab == current, role = Role.Tab) { onSelect(tab) }
            }
            Text(
                "YOUR LIBRARY", color = colors.on3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 12.dp, top = 24.dp, bottom = 6.dp),
            )
            if (account.signedIn) {
                SideRow(Icons.Rounded.FavoriteBorder, "Liked songs", count = account.liked.size.takeIf { it > 0 }) { onPage(LibraryPage.Liked) }
            }
            SideRow(Icons.Rounded.Download, "Downloads", count = downloads.size.takeIf { it > 0 }) { onPage(LibraryPage.Downloads) }
            SideRow(if (deviceName == "iPad") Icons.Rounded.TabletMac else Icons.Rounded.PhoneIphone, "On this $deviceName", count = local.size.takeIf { it > 0 }) { onPage(LibraryPage.OnThisPhone()) }
            SideRow(Icons.Rounded.History, "History") { onPage(LibraryPage.History) }
        }
        SideRow(Icons.Rounded.Tune, "Settings") { onPage(LibraryPage.Settings) }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = if (account.signedIn) "Account" else "Sign in", role = Role.Button) {
                    if (account.signedIn) onSelect(Tab.Library) else IosSignInPrompt.show()
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(colors.tile), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Person, null, tint = colors.on, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(if (account.signedIn) "Signed in" else "Sign in", color = colors.on, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text("YouTube Music", color = colors.on3, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SideRow(icon: ImageVector, label: String, selected: Boolean = false, count: Int? = null, role: Role = Role.Button, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) colors.glassIndicator else Color.Transparent)
            .selectable(selected = selected, role = role, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = colors.on, modifier = Modifier.size(22.dp))
        Text(
            label, color = colors.on, fontSize = 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        count?.let { Text("$it", color = colors.on3, fontSize = 13.sp, maxLines = 1, softWrap = false) }
    }
}
