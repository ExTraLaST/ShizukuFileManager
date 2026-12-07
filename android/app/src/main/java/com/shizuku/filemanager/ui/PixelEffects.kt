package com.shizuku.filemanager.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView

/**
 * PixelOS 风格触觉反馈工具（轻脆短促的点击与长按反馈，遵循系统触感设置）
 */
object PixelHaptics {
    fun tap(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun action(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun longPress(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
}

/**
 * PixelOS / Material 3 Expressive 弹簧按压缩放效果（在 graphicsLayer 绘制阶段生效，不触发列表重组与重排）
 */
fun Modifier.pixelPressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "pixelPressScale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * PixelOS 风格单点交互修饰符：动态取色波纹 + 弹簧微缩 + 轻脆触觉反馈
 */
fun Modifier.pixelClickable(
    shape: Shape,
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    rippleColor: Color = Color.Unspecified,
    haptic: Boolean = true,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val view = LocalView.current
    val resolvedRipple = if (rippleColor != Color.Unspecified) {
        rippleColor
    } else {
        MaterialTheme.colorScheme.primary
    }
    this
        .pixelPressScale(interactionSource, pressedScale)
        .clip(shape)
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = ripple(bounded = true, color = resolvedRipple),
            onClick = {
                if (haptic) PixelHaptics.tap(view)
                onClick()
            }
        )
}

/**
 * PixelOS 风格点击 + 长按交互修饰符（适用于文件列表行与网格卡片）
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pixelCombinedClickable(
    shape: Shape,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
    rippleColor: Color = Color.Unspecified,
    onClick: () -> Unit,
    onLongClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val view = LocalView.current
    val resolvedRipple = if (rippleColor != Color.Unspecified) {
        rippleColor
    } else {
        MaterialTheme.colorScheme.primary
    }
    this
        .pixelPressScale(interactionSource, pressedScale)
        .clip(shape)
        .combinedClickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = ripple(bounded = true, color = resolvedRipple),
            onClick = {
                PixelHaptics.tap(view)
                onClick()
            },
            onLongClick = {
                PixelHaptics.longPress(view)
                onLongClick()
            }
        )
}
