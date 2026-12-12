package com.Johnny.wcx.activity.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 买家专属版：隐藏联系人功能已删除，只留空壳保持导航编译通过。 */
@Composable
internal fun HiddenContactsDiagnosticsScreen(onBack: () -> Unit) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(text = "买家专属版无此功能")
    }
}
