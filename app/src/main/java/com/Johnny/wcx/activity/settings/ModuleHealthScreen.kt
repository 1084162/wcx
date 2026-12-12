package com.Johnny.wcx.activity.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 买家专属版：模块健康诊断页已删除，只留空壳保持导航编译通过。 */
@Composable
internal fun ModuleHealthScreen(onBack: () -> Unit) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(text = "买家专属版：自动收红包、自动收转账、防撤回")
    }
}
