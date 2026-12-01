package io.github.watchlink.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

internal fun LazyListScope.appearancePage(
    selected: InterfaceStyle,
    onSelect: (InterfaceStyle) -> Unit,
) {
    item("interface-style") {
        Card(Modifier.fillMaxWidth().selectableGroup()) {
            InterfaceStyle.entries.forEachIndexed { index, style ->
                if (index > 0) HorizontalDivider()
                BasicComponent(
                    title = style.title,
                    summary = when (style) {
                        InterfaceStyle.MIUIX -> "小米风格 · 默认界面"
                        InterfaceStyle.COUI -> "ColorOS 风格"
                    },
                    modifier = Modifier.selectable(
                        selected = selected == style,
                        role = Role.RadioButton,
                        onClick = { onSelect(style) },
                    ),
                    endActions = { RadioIndicator(selected == style) },
                )
            }
        }
    }
    item("interface-style-note") {
        BasicComponent(title = "立即生效", summary = "界面风格会自动保存，不影响已配置的模块功能。两种风格均跟随系统深色模式。")
    }
}
