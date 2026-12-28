package com.kevinzonda.paseo.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.couiGlassPanel
import com.itos.coui.floatingtoolbar.CouiFloatingToolbarDefaults
import com.itos.coui.motion.couiPressMotion
import com.itos.coui.motion.couiTouchMotion
import com.itos.coui.motion.rememberCouiPressMotion
import com.itos.coui.motion.rememberCouiTouchMotion
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.R
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.ConnectionIcon
import com.kevinzonda.paseo.ui

@Composable
internal fun Modifier.islandMotion(): Modifier {
    // Cancel a click past touch slop even when visual motion is disabled.
    val cancelDrag = Modifier.pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } }
    if (!LocalMotion.current) return then(cancelDrag)
    val touch = rememberCouiTouchMotion(expanded = true)
    val press = rememberCouiPressMotion()
    return couiTouchMotion(touch, expanded = true)
        .couiPressMotion(press, enabled = true)
        .then(cancelDrag)
        .graphicsLayer {
            translationX = touch.translationX.value
            translationY = touch.translationY.value
            scaleX = touch.scaleX.value * press.scale.value
            scaleY = touch.scaleY.value * press.scale.value
        }
}

// The kit's full-width FloatingToolbar owns bottom insets and centers its menu.
// Share its material and dimensions while anchoring to either edge inside the drawer.
@Composable
internal fun NavigationIsland(
    backdrop: CouiBackdrop,
    level: Int,
    height: Dp = CouiFloatingToolbarDefaults.height,
    content: @Composable RowScope.() -> Unit,
) {
    val target = height.coerceAtLeast(48.dp)
    val style = CouiFloatingToolbarDefaults.style(dark = LocalDark.current)
    // The default toolbar projects over a full bottom inset area. Keep the shadow
    // local to these edge-aligned controls, especially under a light status bar.
    val density = LocalDensity.current.density
    val shadow = style.shadow.copy(
        elevation = 12f * density,
        lightY = -200f * density,
        lightZ = 1100f * density,
        lightRadius = 620f * density,
    )
    val canBlur = level > 0 && LocalView.current.isHardwareAccelerated && !LocalInspectionMode.current
    val renderer = remember(canBlur) {
        if (canBlur) runCatching { CouiFloatingRenderer.standalone() }.getOrNull() else null
    }
    Box(Modifier.islandMotion(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.matchParentSize().padding(vertical = (target - height) / 2)
                .then(
                    if (renderer == null)
                        Modifier.shadow(3.dp, style.shape, clip = false)
                            .background(palette.surface, style.shape)
                            .border(.75.dp, palette.outlineVariant, style.shape)
                    else
                        Modifier.couiGlassPanel(
                            backdrop = backdrop, renderer = renderer, dark = style.dark,
                            shape = CouiShape(height / 2, 2f),
                            material = style.material, shadow = shadow,
                            contourGlowEnabled = level >= 2,
                        ).background(palette.surface.copy(if (level >= 2) .24f else .5f), style.shape)
                            .border(.65.dp, Brush.verticalGradient(listOf(
                                Color.White.copy(if (style.dark) .18f else .94f),
                                palette.outline.copy(.08f),
                                Color.White.copy(if (style.dark) .11f else .56f),
                            )), style.shape)
                )
        )
        // Keep targets at least 48dp high, independent of the visible capsule.
        Row(Modifier.padding(horizontal = 4.dp).height(target), content = content)
    }
}

@Composable
internal fun IslandAction(
    icon: ImageVector, label: String, tint: Color = ink, click: () -> Unit,
) {
    Box(Modifier.fillMaxHeight().aspectRatio(1f, matchHeightConstraintsFirst = true).tactile(click).semantics { role = Role.Button },
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(24.dp), tint)
    }
}

@Composable
internal fun PhoneNavigationHeader(
    m: PaseoModel, host: Host, backdrop: CouiBackdrop, filter: NavigationFilter,
    filters: () -> Unit, hosts: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(androidx.compose.ui.res.painterResource(R.drawable.logo), null, Modifier.size(28.dp))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text("Paseo", fontWeight = FontWeight.SemiBold, fontSize = 20.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (m.connections.size > 1)
                Text(host.name, color = muted, fontSize = 12.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
        }
        val filterTint by animateColorAsState(
            if (filter == NavigationFilter.All) ink else accent,
            if (LocalMotion.current) tween(170) else snap(), label = "Filter icon",
        )
        NavigationIsland(backdrop, m.glass) {
            IslandAction(I.FilterList, ui("筛选会话"), filterTint, filters)
            val owner = m.activeSession
            if (owner != null) Box(
                Modifier.fillMaxHeight().aspectRatio(1f, matchHeightConstraintsFirst = true)
                    .tactile(hosts).semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = ui("切换主机")
                    },
                contentAlignment = Alignment.Center,
            ) { ConnectionIcon(owner, 24.dp, server = true) }
        }
    }
}

@Composable
internal fun WorkspaceSummary(
    m: PaseoModel, filters: () -> Unit, change: (NavigationFilter) -> Unit,
) {
    val counts by remember(m) { derivedStateOf { m.filterCounts().toMap() } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.heightIn(min = 48.dp).tactile(filters),
            verticalAlignment = Alignment.CenterVertically) {
            Text(ui("工作区"), fontSize = 15.sp, color = muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(I.ExpandMore, ui("筛选会话"), Modifier.size(18.dp), muted)
        }
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.End,
        ) {
            for (option in listOf(NavigationFilter.Active, NavigationFilter.Waiting, NavigationFilter.Approval)) {
                val count = counts[option] ?: 0
                if (count > 0) {
                    val label = when (option) {
                        NavigationFilter.Active -> ui("运行中")
                        NavigationFilter.Approval -> ui("待批准")
                        else -> option.label
                    }
                    Box(Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).tactile { change(option) }
                        .padding(start = 10.dp), contentAlignment = Alignment.Center) {
                        Text("$label $count", fontSize = 13.sp, color =
                            if (option == NavigationFilter.Approval) accent else muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
