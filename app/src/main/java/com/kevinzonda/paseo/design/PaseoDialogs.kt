package com.kevinzonda.paseo.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.InputDialog
import com.itos.coui.menu.rememberCouiWindowBackdrop
import com.itos.coui.sheet.BottomSheet
import com.itos.coui.sheet.CouiSheetButton
import com.itos.coui.sheet.CouiSheetDefaults
import com.itos.coui.text.CouiTextKind
import com.kevinzonda.paseo.navigation.BackMotion
import com.kevinzonda.paseo.navigation.HandleBack
import com.kevinzonda.paseo.ui

@Composable
internal fun confirmationAction(label: String, dangerous: Boolean, onClick: () -> Unit): CouiDialogAction {
    val colors = actionColors()
    return CouiDialogAction(
        label,
        onClick,
        style = CouiButtonStyle.Primary,
        colors = if (dangerous) colors.copy(surface = palette.error, content = palette.onError) else colors,
    )
}

@Composable
fun Confirm(
    title: String,
    detail: String,
    close: () -> Unit,
    ok: String = ui("确认"),
    submit: () -> Unit,
) = Confirm(title, detail, close, ok, dangerous = false, submit = submit)

@Composable
fun Confirm(
    title: String,
    detail: String,
    close: () -> Unit,
    ok: String = ui("确认"),
    dangerous: Boolean,
    submit: () -> Unit,
) {
    com.itos.coui.dialog.Dialog(
        onDismissRequest = close,
        title = title,
        message = detail,
        confirmAction = confirmationAction(ok, dangerous) {
            close()
            submit()
        },
        dismissAction = CouiDialogAction(ui("取消"), close),
    )
}

@Composable
fun Prompt(
    title: String,
    initial: String = "",
    placeholder: String = "",
    close: () -> Unit,
    submit: (String) -> Unit,
) {
    val state = rememberTextFieldState(initial)
    InputDialog(
        state = state,
        onDismissRequest = close,
        title = title,
        placeholder = placeholder,
        confirmAction =
            CouiDialogAction(
                ui("确定"),
                {
                    submit(state.text.toString().trim())
                    close()
                },
                enabled = state.text.isNotBlank(),
                style = CouiButtonStyle.Primary,
                colors = actionColors(),
            ),
        dismissAction = CouiDialogAction(ui("取消"), close),
    )
}

@Composable
fun Sheet(
    title: String,
    close: () -> Unit,
    dismissEnabled: Boolean = true,
    body: @Composable ColumnScope.() -> Unit,
) {
    PaseoSheet(close, title = title, scrollable = true, dismissEnabled = dismissEnabled, content = body)
}

internal fun sheetAction(icon: ImageVector, label: String, click: () -> Unit) =
    CouiSheetButton(onClick = click, icon = { Icon(icon, label, Modifier.size(22.dp), ink) })

internal fun workspaceRefreshAction(refreshing: Boolean, refresh: () -> Unit) =
    CouiSheetButton(
        enabled = !refreshing,
        onClick = refresh,
        icon = {
            val phase = if (refreshing) busyPhase() else null
            Icon(
                I.Refresh,
                if (refreshing) ui("正在同步…") else ui("刷新工作区"),
                Modifier.size(22.dp).graphicsLayer { rotationZ = (phase?.value ?: 0f) * 360f },
                if (refreshing) accent else ink,
            )
        },
    )

@Composable
internal fun PaseoSheet(
    close: () -> Unit,
    title: String,
    scrollable: Boolean = false,
    back: CouiSheetButton? = null,
    trailing: CouiSheetButton? = null,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    stepBackOnDismiss: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = LocalMotion.current
    val visible = remember { mutableStateOf(true) }
    val dismiss by rememberUpdatedState(close)
    // COUI keeps the dialog mounted during exit. Veto dismissal before its visible state changes.
    val canDismiss by rememberUpdatedState(dismissEnabled)
    // A nested confirmation can return to the editor without hiding the whole dialog.
    val stepBack = back?.takeIf { stepBackOnDismiss && it.enabled }
    val requestDismiss: () -> Unit = {
        if (canDismiss) {
            when {
                stepBack != null -> stepBack.onClick()
                !motion -> dismiss()
                else -> visible.value = false
            }
        }
    }
    val draggable = dismissEnabled && stepBack == null
    val closeLabel = ui("关闭")
    val closeButton = if (closeLabel.length <= 5 && title.length <= 12)
        CouiSheetButton(onClick = requestDismiss, label = closeLabel, enabled = dismissEnabled)
    else sheetAction(I.Close, closeLabel, requestDismiss).copy(enabled = dismissEnabled)
    val backMotion = remember { BackMotion() }
    val backButton = if (dismissEnabled) back else back?.copy(enabled = false)
    val nested = backButton?.enabled == true
    val leading = backButton ?: closeButton
    val end = if (back != null) closeButton else trailing
    val heading: @Composable () -> Unit = {
        com.itos.coui.text.Text(
            text = title, kind = CouiTextKind.SheetTitle, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
    val body: @Composable ColumnScope.() -> Unit = {
        // This handler must live in the dialog window. COUI owns the rest of the exit.
        androidx.activity.compose.BackHandler(enabled = !dismissEnabled) {}
        backMotion.HandleBack(visible.value && dismissEnabled) {
            if (backButton?.enabled == true) {
                backMotion.reset()
                backButton.onClick()
            } else requestDismiss()
        }
        // Keep the dialog mounted until COUI finishes the drag/back exit transition.
        if (motion) DisposableEffect(Unit) { onDispose { if (!visible.value) dismiss() } }
        // Only the outer shell samples the window. Text and controls sit on an
        // opaque surface, including lazy lists that own their scrolling.
        CompositionLocalProvider(LocalSheetBack provides backMotion) {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)
                    .panelSurface()
                    .sheetBodyHeight(backMotion, visible.value)
                    .graphicsLayer {
                        val p = if (nested) backMotion.progress else 0f
                        translationX = 24.dp.toPx() * p * backMotion.direction
                        alpha = 1f - .3f * p
                    }
                    .padding(vertical = 4.dp),
                content = content,
            )
        }
    }
    if (!motion) {
        StillSheet(modifier, leading, heading, end, scrollable, draggable, requestDismiss, body)
        return
    }
    val backdrop = rememberCouiWindowBackdrop()
    val glass = LocalGlassLevel.current > 0 && backdrop != null && LocalView.current.isHardwareAccelerated
    BottomSheet(
        modifier = modifier.graphicsLayer {
            translationY = if (nested) 0f else size.height * .32f * backMotion.progress
        },
        backdrop = backdrop,
        material = if (glass) CouiSheetDefaults.material(LocalDark.current) else null,
        colors = com.itos.coui.dialog.CouiDialogDefaults.themeColors(LocalDark.current)
            .copy(surface = palette.background),
        leadingButton = leading,
        trailingButton = end,
        visible = visible,
        onDismissRequest = requestDismiss,
        draggable = draggable,
        dismissOnClickOutside = dismissEnabled,
        showDragHandle = draggable,
        nestedScrollEnabled = draggable,
        scrollableContent = scrollable,
        dismissDescription = ui("关闭面板"),
        titleContent = heading,
        content = body,
    )
}
