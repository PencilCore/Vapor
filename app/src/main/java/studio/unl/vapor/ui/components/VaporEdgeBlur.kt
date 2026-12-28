// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.theme.VaporColors
import kotlin.math.pow

/**
 * 上下沿的「渐变模糊」：把图层内容在贴边处做强高斯模糊 + 底色遮罩，随离边距离平滑衰减到清晰。
 *
 * 渐变带直接落在「实心栏」所占的区域里（主界面是状态栏 → 顶栏底、导航栏 → 输入区顶；
 * 二级页是顶栏自身高度）：贴边实底，往栏内渐隐成模糊的正文，栏外正文保持清晰不被遮挡。
 *
 * - [topExtent] / [bottomExtent]：上下「渐隐带」的高度（从全遮罩衰减到清晰的渐变段）。
 * - [topSolid] / [bottomSolid]：贴边处先铺一段满强度区（实底色 + 满半径模糊），
 *   满强度区结束后才开始 [topExtent]/[bottomExtent] 的渐隐带。顶部用于让整条顶栏（含状态栏）
 *   保持同一强度的模糊，只在栏底以下渐隐，而不是在栏内就从满模糊衰减到零。
 *
 * Android 13+ 用 AGSL RuntimeShader 三趟小核级联的 RenderEffect 完成（σ 各取总 σ 的 1/√3，步长互不整除，避免点阵重影）；
 * 更低版本（或 shader 不可用时）退化为同一曲线的多段平滑遮罩。
 *
 * 注意：android.graphics.RenderEffect 在创建时会拷贝 RuntimeShader 当时的 uniform 值，
 * 之后再 setFloatUniform 不会同步到已建好的 effect —— 所以每次尺寸/参数变化都重建 effect。
 */
@Composable
fun Modifier.vaporEdgeBlur(
    topExtent: Dp = 0.dp,
    bottomExtent: Dp = 0.dp,
    topRadius: Dp = 18.dp,
    bottomRadius: Dp = 18.dp,
    topSolid: Dp = 0.dp,
    bottomSolid: Dp = 0.dp,
    tint: Color = VaporColors.SurfaceOpaque,
    topTintExp: Float = 1.0f,
    topMaxAlpha: Float = 1f,
    bottomTintExp: Float = 0.7f,
    bottomMaxAlpha: Float = 1f,
): Modifier {
    if (!VaporEffects.blurEnabled) return this
    if (topExtent <= 0.dp && bottomExtent <= 0.dp && topSolid <= 0.dp && bottomSolid <= 0.dp) return this
    val density = LocalDensity.current
    val topExtentPx = with(density) { topExtent.toPx() }
    val bottomExtentPx = with(density) { bottomExtent.toPx() }
    val topRadiusPx = with(density) { topRadius.toPx() }
    val bottomRadiusPx = with(density) { bottomRadius.toPx() }
    val topSolidPx = with(density) { topSolid.toPx() }
    val bottomSolidPx = with(density) { bottomSolid.toPx() }

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        return this.edgeFalloffOverlay(
            topExtentPx, bottomExtentPx, topSolidPx, bottomSolidPx, tint, topTintExp, topMaxAlpha, bottomTintExp, bottomMaxAlpha,
        )
    }

    // 单趟大半径核采样太稀会出「点阵 / 重影」，这里用 3 趟小核级联（σ 各为总 σ 的 1/√3，
    // 且三趟步长互不整除），叠出来等效核连续平滑、看不出采样格。
    val shaders = remember {
        runCatching { Array(PASS_COUNT) { RuntimeShader(EDGE_BLUR_AGSL) } }.getOrNull()
    } ?: return this.edgeFalloffOverlay(
        topExtentPx, bottomExtentPx, topSolidPx, bottomSolidPx, tint, topTintExp, topMaxAlpha, bottomTintExp, bottomMaxAlpha,
    )

    var layerSize by remember { mutableStateOf(IntSize.Zero) }

    // uniform 写入 + 重建 RenderEffect：必须在拿到真实图层尺寸后做一次。
    val effect = remember(
        shaders, layerSize, topExtentPx, bottomExtentPx, topRadiusPx, bottomRadiusPx,
        topSolidPx, bottomSolidPx, tint, topTintExp, topMaxAlpha, bottomTintExp, bottomMaxAlpha,
    ) {
        if (layerSize.width <= 0 || layerSize.height <= 0) return@remember null
        shaders.forEachIndexed { index, shader ->
            shader.setFloatUniform("bounds", layerSize.width.toFloat(), layerSize.height.toFloat())
            shader.setFloatUniform("topExtent", topExtentPx)
            shader.setFloatUniform("bottomExtent", bottomExtentPx)
            shader.setFloatUniform("topRadius", topRadiusPx)
            shader.setFloatUniform("bottomRadius", bottomRadiusPx)
            shader.setFloatUniform("topSolid", topSolidPx)
            shader.setFloatUniform("bottomSolid", bottomSolidPx)
            shader.setFloatUniform("tint", tint.red, tint.green, tint.blue)
            shader.setFloatUniform("topTintExp", topTintExp)
            shader.setFloatUniform("topMaxAlpha", topMaxAlpha)
            shader.setFloatUniform("bottomTintExp", bottomTintExp)
            shader.setFloatUniform("bottomMaxAlpha", bottomMaxAlpha)
            shader.setFloatUniform("passIndex", index.toFloat())
        }
        // 链式：最外层（最后一趟）负责底色遮罩，内两层只做模糊。
        var chain = RenderEffect.createRuntimeShaderEffect(shaders[0], "content")
        for (i in 1 until shaders.size) {
            chain = RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shaders[i], "content"),
                chain,
            )
        }
        chain
    }
    val composeEffect = remember(effect) { effect?.asComposeRenderEffect() }

    return this
        .onSizeChanged { layerSize = it }
        .graphicsLayer { renderEffect = composeEffect }
}

private const val PASS_COUNT = 6

/** 低版本退路：与着色器一致的衰减曲线（顶部 smoothstep、底部幂函数），采样 24 段，肉眼无台阶。 */
private fun Modifier.edgeFalloffOverlay(
    topExtentPx: Float,
    bottomExtentPx: Float,
    topSolidPx: Float,
    bottomSolidPx: Float,
    tint: Color,
    topTintExp: Float,
    topMaxAlpha: Float,
    bottomTintExp: Float,
    bottomMaxAlpha: Float,
): Modifier = this.drawWithContent {
    drawContent()
    if (topExtentPx > 0f || topSolidPx > 0f) {
        if (topSolidPx > 0f) {
            drawRect(color = tint.copy(alpha = topMaxAlpha), size = Size(size.width, topSolidPx))
        }
        if (topExtentPx > 0f) {
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = falloffStops(tint, topTintExp, inverted = false, maxAlpha = topMaxAlpha, smooth = true),
                    startY = topSolidPx,
                    endY = topSolidPx + topExtentPx,
                ),
                topLeft = Offset(0f, topSolidPx),
                size = Size(size.width, topExtentPx),
            )
        }
    }
    if (bottomExtentPx > 0f) {
        val solidStart = size.height - bottomSolidPx
        if (bottomSolidPx > 0f) {
            drawRect(color = tint.copy(alpha = bottomMaxAlpha), topLeft = Offset(0f, solidStart), size = Size(size.width, bottomSolidPx))
        }
        val fadeStart = solidStart - bottomExtentPx
        drawRect(
            brush = Brush.verticalGradient(
                colorStops = falloffStops(tint, bottomTintExp, inverted = true, maxAlpha = bottomMaxAlpha),
                startY = fadeStart,
                endY = solidStart,
            ),
            topLeft = Offset(0f, fadeStart),
            size = Size(size.width, bottomExtentPx),
        )
    }
}

private fun falloffStops(
    tint: Color,
    exp: Float,
    inverted: Boolean,
    maxAlpha: Float,
    smooth: Boolean = false,
): Array<Pair<Float, Color>> {
    val steps = 24
    return Array(steps + 1) { i ->
        val p = i / steps.toFloat()
        // inverted=false：0 在贴边（不透明）→1 在内沿（清晰）；inverted=true：0 在内沿（清晰）→1 在贴边（不透明）
        val inv = (if (inverted) p else 1f - p).coerceIn(0f, 1f)
        // 顶部与着色器一致走 smoothstep（两端导数为 0），底部沿用幂曲线。
        val eased = if (smooth) inv * inv * (3f - 2f * inv) else inv
        p to tint.copy(alpha = (eased.pow(exp) * maxAlpha).coerceIn(0f, 1f))
    }
}

/**
 * AGSL：`fragCoord` / `content.eval` 均在图层像素坐标系。
 * 贴边实心区（topSolid/bottomSolid）整段返回底色；渐隐带内（inv = 1-u ∈ [0,1]，0 为清晰端）：
 *   顶部：blurInv = smoothstep(inv)，tintAlpha = blurInv^topTintExp；
 *   底部：sigma = radius × inv^1.6，tintAlpha = inv^bottomTintExp。
 * 顶部用 smoothstep（两端导数为 0），与上方满强度区、下方清晰区都是相切衔接，
 * 栏底和渐隐带下沿都不会出现可见的折点；配合加宽的渐隐带（TopBlurFade），模糊是慢慢化开的而不是在一条边附近骤降。
 * 底部保留原幂曲线，输入区 / 停靠栏的观感不动。
 * 模糊核改为可分离高斯：每趟只沿一个方向做 9 次采样，水平 9 + 垂直 9 等价于原来 9×9 的结果，
 * 每趟的卷积权重下采样开销从 81 次降到 9 次（三层级联共 6 趟：H/V 交替，passIndex 0..5）。
 * 数学上 2D 核 exp(-a·i²)·exp(-a·j²) = w(i)·w(j)，先沿 x 加权平均再沿 y 加权平均与联合归一化的 2D 核完全等价。
 *
 * 注意：content.eval 只允许出现在 main() 内（不能包进辅助函数），所以模糊循环直接内联。
 */
private const val EDGE_BLUR_AGSL = """
uniform shader content;
uniform float2 bounds;
uniform float topExtent;
uniform float bottomExtent;
uniform float topRadius;
uniform float bottomRadius;
uniform float topSolid;
uniform float bottomSolid;
uniform float3 tint;
uniform float topTintExp;
uniform float topMaxAlpha;
uniform float bottomTintExp;
uniform float bottomMaxAlpha;
uniform float passIndex;

half4 main(float2 fragCoord) {
    float2 size = max(bounds, float2(1.0, 1.0));
    bool isFinalPass = passIndex > 4.5;

    float radius = 0.0;
    float u = 1.0;
    float tintExp = 1.0;
    float maxAlpha = 1.0;
    bool inBand = false;
    bool topBand = false;
    if ((topExtent > 0.0 || topSolid > 0.0) && fragCoord.y < topSolid + topExtent) {
        // 满强度段（y <= topSolid）：u 钳在 0 → inv = 1，模糊半径与底色都保持满值；
        // 之后在 topExtent 的渐隐带里从满强度平滑衰减到清晰。topExtent = 0 时只在顶栏内满强度模糊。
        radius = topRadius;
        u = clamp((fragCoord.y - topSolid) / max(topExtent, 1.0), 0.0, 1.0);
        tintExp = topTintExp;
        maxAlpha = topMaxAlpha;
        inBand = true;
        topBand = true;
    } else if (bottomExtent > 0.0 && fragCoord.y > size.y - bottomSolid - bottomExtent) {
        if (fragCoord.y >= size.y - bottomSolid) {
            if (!isFinalPass) return content.eval(fragCoord);
            return half4(half3(tint), bottomMaxAlpha);
        }
        radius = bottomRadius;
        u = clamp((size.y - bottomSolid - fragCoord.y) / bottomExtent, 0.0, 1.0);
        tintExp = bottomTintExp;
        maxAlpha = bottomMaxAlpha;
        inBand = true;
    }
    if (!inBand) {
        return content.eval(fragCoord);
    }

    float inv = 1.0 - u;
    // 顶部：smoothstep 缓动（两端导数为 0）——满强度区接渐隐带、渐隐带接清晰区都是相切的，
    // 不会在栏底或带尾看出一个「折点 / 硬边」。底部沿用原幂曲线（inv^1.6 / inv^tintExp）。
    float eased = inv * inv * (3.0 - 2.0 * inv);
    float blurCurve = topBand ? eased : pow(max(inv, 0.0), 1.6);
    float tintCurve = topBand ? eased : max(inv, 0.0);
    float tintAlpha = pow(tintCurve, tintExp) * maxAlpha;

    // 每趟各取总 sigma 的 1/√3，三趟卷积合成为总 sigma；步长 0.55 / 0.61 / 0.47 互不整除，避免采样格点重影。
    // 可分离实现：每层级联拆成水平一趟 + 垂直一趟（passIndex 0/1、2/3、4/5 同属一层级）。
    float sigmaTotal = radius * blurCurve;
    float sigma = sigmaTotal * 0.57735027;
    float tapSpan = passIndex < 1.5 ? 0.55 : (passIndex < 3.5 ? 0.61 : 0.47);
    bool horizontal = passIndex < 0.5 || (passIndex > 1.5 && passIndex < 2.5) || (passIndex > 3.5 && passIndex < 4.5);

    // 不再用 sigma 阈值决定要不要模糊：阈值会在带内切出一条约 12px 的硬边（模糊/不模糊突变）。
    // 这里始终走核采样，sigma→0 时所有采样点重合，权重归一后结果恒等，与带外清晰区连续相接。
    float4 base = float4(0.0);
    {
        float stepPx = max(sigma, 0.0) * tapSpan;
        float2 hi = size - float2(0.5, 0.5);
        float2 dir = horizontal ? float2(stepPx, 0.0) : float2(0.0, stepPx);
        float4 acc = float4(0.0);
        float wsum = 0.0;
        for (int i = -4; i <= 4; i++) {
            float w = exp(-0.151 * float(i * i));
            float2 q = fragCoord + dir * float(i);
            q.x = clamp(q.x, 0.5, hi.x);
            q.y = clamp(q.y, 0.5, hi.y);
            acc = acc + float4(content.eval(q)) * w;
            wsum = wsum + w;
        }
        base = acc / wsum;
    }

    if (!isFinalPass) {
        return half4(clamp(base, 0.0, 1.0));
    }
    if (tintAlpha > 0.996) {
        return half4(half3(tint), 1.0);
    }
    float3 rgb = tint * tintAlpha + base.rgb * (1.0 - tintAlpha);
    float alpha = tintAlpha + base.a * (1.0 - tintAlpha);
    return half4(half3(clamp(rgb, 0.0, 1.0)), clamp(alpha, 0.0, 1.0));
}
"""