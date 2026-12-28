// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * VaporUI design contract: one shared source for radii, spacing and component metrics.
 * Color, type and motion tokens live next to this file in [VaporColors], [VaporType] and [VaporMotion].
 */
object VaporUI {
    /** Corner radius scale. Controls use Medium; sheets use XLarge; pills use Full. */
    object Radius {
        val Tiny = 4.dp
        val Small = 8.dp
        val Medium = 12.dp
        val Large = 16.dp
        val XLarge = 24.dp
        val Full = 999.dp
    }

    /** 4dp spacing grid. */
    object Spacing {
        val Xxs = 2.dp
        val Xs = 4.dp
        val Sm = 8.dp
        val Md = 12.dp
        val Lg = 16.dp
        val Xl = 20.dp
        val Xxl = 24.dp
        val Xxxl = 32.dp
    }

    object Shapes {
        val Tiny: Shape = RoundedCornerShape(Radius.Tiny)
        val Small: Shape = RoundedCornerShape(Radius.Small)
        val Medium: Shape = RoundedCornerShape(Radius.Medium)
        val Large: Shape = RoundedCornerShape(Radius.Large)
        val XLarge: Shape = RoundedCornerShape(Radius.XLarge)
        val Pill: Shape = CircleShape
        val Sheet: Shape = RoundedCornerShape(
            topStart = Radius.XLarge,
            topEnd = Radius.XLarge,
            bottomStart = 0.dp,
            bottomEnd = 0.dp,
        )
        val Bottom: Shape = RoundedCornerShape(Radius.XLarge)
        val CapsuleStart: Shape = RoundedCornerShape(
            topStart = Radius.XLarge,
            bottomStart = Radius.XLarge,
            topEnd = 0.dp,
            bottomEnd = 0.dp,
        )
        val CapsuleEnd: Shape = RoundedCornerShape(
            topStart = 0.dp,
            bottomStart = 0.dp,
            topEnd = Radius.XLarge,
            bottomEnd = Radius.XLarge,
        )
    }

    /** Shared component metrics. Do not hard-code these values in call sites. */
    object Button {
        val Height = 48.dp
        val TextHeight = 40.dp
        val Corner = Radius.Medium
        val BorderWidth = 1.dp
        val PressScale = 0.985f
    }

    object Card {
        val Corner = Radius.Medium
        val BorderWidth = 1.dp
        val Padding = 14.dp
        val Gap = Spacing.Md
    }

    object Input {
        val MinHeight = 48.dp
        val Corner = Radius.Medium
        val BorderWidth = 1.dp
        val PaddingHorizontal = 12.dp
        val PaddingVertical = 10.dp
    }

    object Slider {
        val TrackHeight = 6.dp
        val ThumbSize = 20.dp
        val MinHeight = 40.dp
        val Corner = Radius.Full
    }

    object Switch {
        val Width = 52.dp
        val Height = 30.dp
        val ThumbSize = 24.dp
        val ThumbInset = 3.dp
        val ThumbTravel = 22.dp
        val Corner = Radius.Full
    }

    object Sheet {
        val Corner = Radius.XLarge
        val HandleWidth = 36.dp
        val HandleHeight = 4.dp
        val MaxHeightFraction = 0.78f
    }

    object IconButton {
        val Size = 48.dp
        val IconSize = 24.dp
        val Corner = Radius.Medium
    }

    object Divider {
        val Thickness = 1.dp
    }
}