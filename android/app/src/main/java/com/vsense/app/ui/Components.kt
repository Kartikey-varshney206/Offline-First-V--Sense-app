package com.vsense.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** December reference: warm charcoal, amber/coral light, quiet borders and condensed type. */
object VC {
    val bg = Color(0xFF141210)
    val card = Color(0xFF25211D)
    val border = Color(0x26FFFFFF)
    val text = Color(0xFFF8F2E8)
    val dim = Color(0xFFB6ADA1)
    val orange = Color(0xFFFFB44C)
    val pink = Color(0xFFFF6B8B)
    val blue = Color(0xFF5AA9FF)
    val danger = Color(0xFFFF4D4D)
    val ok = Color(0xFF3DDC97)
    val warn = Color(0xFFFFC857)
    val accent = Brush.horizontalGradient(listOf(Color(0xFFFF6340), orange, Color(0xFFFFD071)))
    val offer = Brush.linearGradient(listOf(Color(0xFF8EC5FF), Color(0xFFFF9FB5), Color(0xFFFFB27A)))
    val sos = Brush.linearGradient(listOf(Color(0xFFFF6A3D), Color(0xFFD7263D)))
    val teal = Brush.linearGradient(listOf(Color(0xFF40352B), Color(0xFF29241F), Color(0xFF57412F)))
    val ember = Brush.linearGradient(listOf(Color(0xFF61331F), Color(0xFF37261C)))
    val dusk = Brush.linearGradient(listOf(Color(0xFF36352E), Color(0xFF514235)))
}

@Composable
fun VSenseTheme(content: @Composable () -> Unit) {
    val family = FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL))
    val base = androidx.compose.material3.Typography()
    MaterialTheme(
        typography = androidx.compose.material3.Typography(
            bodyLarge = base.bodyLarge.copy(fontFamily = family, fontSize = 18.sp),
            bodyMedium = base.bodyMedium.copy(fontFamily = family, fontSize = 16.sp),
            bodySmall = base.bodySmall.copy(fontFamily = family),
            titleLarge = base.titleLarge.copy(fontFamily = family, fontWeight = FontWeight.Light),
            titleMedium = base.titleMedium.copy(fontFamily = family),
            labelLarge = base.labelLarge.copy(fontFamily = family),
            headlineLarge = base.headlineLarge.copy(fontFamily = family, fontWeight = FontWeight.Light),
        ),
        colorScheme = darkColorScheme(
            primary = VC.orange, secondary = VC.pink, background = VC.bg, surface = VC.card,
            onPrimary = Color.Black, onBackground = VC.text, onSurface = VC.text,
        ),
        content = { CompositionLocalProvider(LocalContentColor provides VC.text, content = content) },
    )
}

data class NavItem(val icon: ImageVector, val label: String)

@Composable
fun Logo(size: Int = 26) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size((size * 1.1f).dp).clip(CircleShape).background(VC.accent))
        Spacer(Modifier.size(8.dp))
        Text("V-Sense", fontWeight = FontWeight.Light, fontSize = (size + 4).sp, color = VC.text, letterSpacing = (-1).sp)
    }
}

@Composable
fun TopBar(initials: String, onBell: () -> Unit = {}, onAvatar: () -> Unit = {}, badge: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Logo()
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(44.dp).clip(CircleShape).background(Color(0xFF232326)).clickable(onClick = onBell)
            .semantics { contentDescription = "Notifications" }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Notifications, null, tint = VC.text)
            if (badge) Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(9.dp).clip(CircleShape).background(VC.danger))
        }
        Spacer(Modifier.size(10.dp))
        Box(Modifier.size(44.dp).clip(CircleShape).background(VC.accent).clickable(onClick = onAvatar)
            .semantics { contentDescription = "Profile" }, contentAlignment = Alignment.Center) {
            Text(initials, fontWeight = FontWeight.Bold, color = Color.Black)
        }
    }
}

@Composable
fun SectionTitle(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = VC.text)
        Spacer(Modifier.weight(1f))
        if (action != null) Text(action, color = VC.dim, fontSize = 13.sp, modifier = Modifier.clickable(onClick = onAction))
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    val m = if (selected) Modifier.background(Brush.horizontalGradient(listOf(VC.orange, VC.pink)), RoundedCornerShape(50))
    else Modifier.background(Color(0xFF232326), RoundedCornerShape(50)).border(BorderStroke(1.dp, VC.border), RoundedCornerShape(50))
    Box(m.clip(RoundedCornerShape(50)).clickable(onClick = onClick).semantics { role = androidx.compose.ui.semantics.Role.Button }
        .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (selected) Color.Black else VC.text, fontWeight = FontWeight.Medium, fontSize = 13.sp)
    }
}

@Composable
fun VCard(
    modifier: Modifier = Modifier,
    brush: Brush? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    var m = modifier.clip(shape)
    m = if (brush != null) m.background(brush) else m.background(VC.card).border(BorderStroke(1.dp, VC.border), shape)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Column(m.padding(16.dp), content = content)
}

@Composable
fun GradientButton(text: String, modifier: Modifier = Modifier, brush: Brush = VC.accent, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50)).background(brush).clickable(enabled = enabled, onClick = onClick)
            .semantics { role = androidx.compose.ui.semantics.Role.Button }.heightIn(min = 48.dp).padding(horizontal = 22.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Color.Black, fontWeight = FontWeight.Bold) }
}

@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50)).border(BorderStroke(1.dp, VC.border), RoundedCornerShape(50))
            .clickable(onClick = onClick).semantics { role = androidx.compose.ui.semantics.Role.Button }.heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = VC.text, fontWeight = FontWeight.Medium) }
}

@Composable
fun StatusChip(label: String, color: Color) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF232326)).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.size(7.dp))
        Text(label, fontSize = 12.sp, color = VC.text)
    }
}

/** Floating glass bottom navigation, like the reference. */
@Composable
fun GlassNav(items: List<NavItem>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    Row(
        modifier.padding(bottom = 18.dp).clip(shape).background(Color(0xE61F1F22)).border(BorderStroke(1.dp, VC.border), shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEachIndexed { i, it ->
            val sel = i == selected
            Box(
                Modifier.size(width = 62.dp, height = 46.dp).clip(RoundedCornerShape(23.dp))
                    .background(if (sel) Color(0x33FFFFFF) else Color.Transparent).clickable { onSelect(i) }
                    .semantics { contentDescription = it.label },
                contentAlignment = Alignment.Center,
            ) { Icon(it.icon, null, tint = if (sel) VC.orange else VC.dim) }
        }
    }
}

@Composable
fun Dim(text: String, modifier: Modifier = Modifier) = Text(text, color = VC.dim, fontSize = 13.sp, modifier = modifier)

@Composable
fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))
