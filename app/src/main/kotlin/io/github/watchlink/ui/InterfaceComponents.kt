package io.github.watchlink.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import io.github.suqi8.coui.kmp.theme.COUITheme
import top.yukonga.miuix.kmp.theme.MiuixTheme

// Keep feature pages independent of either library's types. Each branch uses the
// actual library component and its defaults, including typography and interaction.
private val LocalInterfaceStyle = staticCompositionLocalOf { InterfaceStyle.MIUIX }
private val useCoui: Boolean
    @Composable get() = LocalInterfaceStyle.current == InterfaceStyle.COUI

@Composable
internal fun InterfaceTheme(style: InterfaceStyle, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalInterfaceStyle provides style) {
        if (useCoui) {
            COUITheme(
                colors = if (dark) io.github.suqi8.coui.kmp.theme.darkColorScheme()
                    else io.github.suqi8.coui.kmp.theme.lightColorScheme(),
                content = content,
            )
        } else {
            MiuixTheme(
                colors = if (dark) top.yukonga.miuix.kmp.theme.darkColorScheme()
                    else top.yukonga.miuix.kmp.theme.lightColorScheme(),
                content = content,
            )
        }
    }
}

internal object InterfaceColors {
    val onSurface: Color
        @Composable get() = if (useCoui) COUITheme.colorScheme.labelPrimary else MiuixTheme.colorScheme.onSurface
    val onSurfaceVariantSummary: Color
        @Composable get() = if (useCoui) COUITheme.colorScheme.labelSecondary else MiuixTheme.colorScheme.onSurfaceVariantSummary
    val error: Color
        @Composable get() = if (useCoui) COUITheme.colorScheme.error else MiuixTheme.colorScheme.error
    val primary: Color
        @Composable get() = if (useCoui) COUITheme.colorScheme.primary else MiuixTheme.colorScheme.primary
    val surfaceContainerHighest: Color
        @Composable get() = if (useCoui) COUITheme.colorScheme.surfaceContainerHighest else MiuixTheme.colorScheme.surfaceContainerHighest
}

@Composable
internal fun InterfaceScaffold(
    title: String,
    home: Boolean,
    navigationIcon: @Composable () -> Unit,
    content: @Composable (PaddingValues, Modifier) -> Unit,
) {
    if (useCoui) {
        val behavior = io.github.suqi8.coui.kmp.basic.COUIScrollBehavior()
        io.github.suqi8.coui.kmp.basic.Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                if (home) io.github.suqi8.coui.kmp.basic.TopAppBar(title = title, scrollBehavior = behavior)
                else io.github.suqi8.coui.kmp.basic.SmallTopAppBar(title = title, navigationIcon = navigationIcon)
            },
        ) { insets ->
            content(insets, if (home) Modifier.nestedScroll(behavior.nestedScrollConnection) else Modifier)
        }
    } else {
        val behavior = top.yukonga.miuix.kmp.basic.MiuixScrollBehavior()
        top.yukonga.miuix.kmp.basic.Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                if (home) top.yukonga.miuix.kmp.basic.TopAppBar(title = title, scrollBehavior = behavior)
                else top.yukonga.miuix.kmp.basic.SmallTopAppBar(title = title, navigationIcon = navigationIcon)
            },
        ) { insets ->
            content(insets, if (home) Modifier.nestedScroll(behavior.nestedScrollConnection) else Modifier)
        }
    }
}

@Composable
internal fun Card(
    modifier: Modifier = Modifier,
    background: Color? = null,
    foreground: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (useCoui) {
        val defaults = io.github.suqi8.coui.kmp.basic.CardDefaults.defaultColors()
        io.github.suqi8.coui.kmp.basic.Card(
            modifier = modifier,
            colors = io.github.suqi8.coui.kmp.basic.CardDefaults.defaultColors(
                background ?: defaults.color, foreground ?: defaults.contentColor,
            ),
            content = content,
        )
    } else {
        val defaults = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors()
        top.yukonga.miuix.kmp.basic.Card(
            modifier = modifier,
            colors = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(
                background ?: defaults.color, foreground ?: defaults.contentColor,
            ),
            content = content,
        )
    }
}

@Composable
internal fun BasicComponent(
    title: String,
    summary: String? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    endActions: @Composable (RowScope.() -> Unit)? = null,
) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.BasicComponent(
        title = title, summary = summary, modifier = modifier, onClick = onClick, enabled = enabled, endActions = endActions,
    ) else top.yukonga.miuix.kmp.basic.BasicComponent(
        title = title, summary = summary, modifier = modifier, onClick = onClick, enabled = enabled, endActions = endActions,
    )
}

@Composable
internal fun Switch(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    else top.yukonga.miuix.kmp.basic.Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
}

@Composable
internal fun Checkbox(state: ToggleableState, onClick: () -> Unit, enabled: Boolean) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.Checkbox(state = state, onClick = onClick, enabled = enabled)
    else top.yukonga.miuix.kmp.basic.Checkbox(state = state, onClick = onClick, enabled = enabled)
}

@Composable
internal fun RadioIndicator(selected: Boolean) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.RadioButton(selected = selected, onClick = null)
    else top.yukonga.miuix.kmp.basic.RadioButton(selected = selected, onClick = null)
}

@Composable
internal fun TextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.TextButton(text, onClick, modifier = modifier, enabled = enabled)
    else top.yukonga.miuix.kmp.basic.TextButton(text, onClick, modifier = modifier, enabled = enabled)
}

@Composable
internal fun TextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.TextField(
        value = value, onValueChange = onValueChange, modifier = modifier, label = label,
        singleLine = singleLine, keyboardOptions = keyboardOptions,
    ) else top.yukonga.miuix.kmp.basic.TextField(
        value = value, onValueChange = onValueChange, modifier = modifier, label = label,
        singleLine = singleLine, keyboardOptions = keyboardOptions,
    )
}

@Composable
internal fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.Text(text, modifier = modifier, color = color, fontSize = fontSize, fontWeight = fontWeight)
    else top.yukonga.miuix.kmp.basic.Text(text, modifier = modifier, color = color, fontSize = fontSize, fontWeight = fontWeight)
}

@Composable
internal fun Icon(imageVector: ImageVector, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = InterfaceColors.onSurface) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.Icon(imageVector, contentDescription, modifier = modifier, tint = tint)
    else top.yukonga.miuix.kmp.basic.Icon(imageVector, contentDescription, modifier = modifier, tint = tint)
}

@Composable
internal fun IconButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.IconButton(onClick = onClick, content = content)
    else top.yukonga.miuix.kmp.basic.IconButton(onClick = onClick, content = content)
}

@Composable
internal fun HorizontalDivider() {
    if (useCoui) io.github.suqi8.coui.kmp.basic.HorizontalDivider()
    else top.yukonga.miuix.kmp.basic.HorizontalDivider()
}

@Composable
internal fun SmallTitle(text: String, modifier: Modifier = Modifier, insideMargin: PaddingValues) {
    if (useCoui) io.github.suqi8.coui.kmp.basic.SmallTitle(text, modifier = modifier, insideMargin = insideMargin)
    else top.yukonga.miuix.kmp.basic.SmallTitle(text, modifier = modifier, insideMargin = insideMargin)
}
