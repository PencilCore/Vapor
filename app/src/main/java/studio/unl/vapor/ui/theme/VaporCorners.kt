// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.theme

import androidx.compose.ui.graphics.Shape

/**
 * VaporUI corner aliases. All shapes resolve through [VaporUI.Shapes], so radius changes stay in one place.
 */
object VaporCorners {
    val Tiny: Shape = VaporUI.Shapes.Tiny
    val Small: Shape = VaporUI.Shapes.Small
    val SoftRadius = VaporUI.Radius.Medium
    val BottomRadius = VaporUI.Radius.XLarge
    val LargeRadius = VaporUI.Radius.Large
    val Medium: Shape = VaporUI.Shapes.Medium
    val Large: Shape = VaporUI.Shapes.Large
    val Soft: Shape = VaporUI.Shapes.Medium
    val Bottom: Shape = VaporUI.Shapes.Bottom
    val BottomItem: Shape = Soft
    val Floating: Shape = Soft
    val Pill: Shape = VaporUI.Shapes.Pill
    val Sheet: Shape = VaporUI.Shapes.Sheet
    val CapsuleStart: Shape = VaporUI.Shapes.CapsuleStart
    val CapsuleEnd: Shape = VaporUI.Shapes.CapsuleEnd
}