package com.Johnny.wcx.license

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.ui.content.liquid.lens
import com.Johnny.wcx.ui.content.liquid.vibrancy
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.Highlight

/**
 * 模块自己界面（Compose / Material 3）的液态玻璃。
 *
 * 用的是仓库里已有的现成实现，不新引外部库：
 * ui/content/liquid 下 vendored 的 Kyant AndroidLiquidGlass 折射透镜
 *（Apache-2.0），用法与 FloatingBottomBar 的底部玻璃导航完全一致——
 * drawBackdrop + vibrancy() + blur() + lens()。
 *
 * 效果分档（由库内 isRuntimeShaderSupported 决定，不用我们判断）：
 * - Android 13+（支持 RuntimeShader）：GPU 真折射 + 色散高光；
 * - 低版本：lens() 自动跳过，只剩 vibrancy + blur 的磨砂质感。
 * 所以 minSdk 28 的机器也能用，只是没有真折射。
 *
 * 外部 liquid-glass-compose 1.0.2 没有接：仓库里已有等价的 vendored 实现，
 * 再引一个外部仓库只会多一套依赖、还得在没法本地编译验证的情况下赌它能编过，
 * 得不偿失。行为上两者是一回事（真折射 / 磨砂回退）。
 *
 * 使用前提：调用方必须在外层放一个 Modifier.layerBackdrop(backdrop) 的容器
 * （见 LicenseActivationScreen），卡片才能采样到背后的内容做折射；
 * 拿不到 backdrop 的位置（例如单页子页面）退化为磨砂卡片，见 [LiquidGlassCard]
 * 的 backdrop == null 分支。
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    shape: Shape = RoundedCornerShape(24.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val isDark = isSystemInDarkTheme()
    val tint = if (isDark) Color.Black.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.10f)
    val frostedFill = if (isDark) Color(0xFF2A2A2E).copy(alpha = 0.55f) else Color.White.copy(alpha = 0.55f)
    val frostedBorder = Color.White.copy(alpha = if (isDark) 0.22f else 0.45f)

    if (backdrop != null) {
        Column(
            modifier = modifier
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(18.dp.toPx(), 18.dp.toPx())
                        lens(
                            refractionHeight = 24.dp.toPx(),
                            refractionAmount = 24.dp.toPx(),
                        )
                    },
                    highlight = { Highlight.Default.copy(alpha = 0.75f) },
                    onDrawSurface = { drawRect(tint) },
                )
                .clip(shape),
        ) {
            content()
        }
    } else {
        // 拿不到 backdrop 的位置：磨砂回退（半透明 + 高光描边），不做折射。
        Column(
            modifier = modifier
                .clip(shape)
                .background(frostedFill, shape)
                .border(1.dp, frostedBorder, shape),
        ) {
            content()
        }
    }
}
