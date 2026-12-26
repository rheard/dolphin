// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.ui

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Where the GBA screen and each button go, in pixels. Wide windows get the classic GBA layout with
 * buttons beside the screen, tall ones put the buttons below it, and a phone folded halfway like a
 * laptop gets the screen above the hinge and the buttons below it.
 */
class GbaLayout(
    val screen: RectF,
    val bezelPadding: Float,
    val dpadCenter: PointF,
    val dpadRadius: Float,
    val buttonA: PointF,
    val buttonB: PointF,
    val faceButtonRadius: Float,
    val shoulderL: RectF,
    val shoulderR: RectF,
    val select: RectF,
    val start: RectF,
) {
    companion object {
        fun compute(
            width: Float,
            height: Float,
            density: Float,
            hingeTop: Float? = null,
            hingeBottom: Float? = null,
            gbaWidth: Int = 240,
            gbaHeight: Int = 160,
        ): GbaLayout {
            val dp = density
            val margin = max(8 * dp, min(width, height) * 0.02f)
            val folded = hingeTop != null && hingeBottom != null &&
                hingeTop > height * 0.25f && hingeBottom < height * 0.9f
            val side = !folded && width / height >= 1.45f

            // Where the screen may go.
            val box = when {
                folded -> RectF(margin, margin, width - margin, hingeTop - margin)
                side -> RectF(width * 0.22f, margin, width * 0.78f, height - margin)
                else -> RectF(margin, margin, width - margin, height * 0.55f)
            }
            var scale = min(box.width() / gbaWidth, box.height() / gbaHeight)
            // Prefer whole device pixels per GBA pixel when that costs at most 15% of the size.
            val whole = floor(scale)
            if (whole >= 1 && whole >= scale * 0.85f) scale = whole
            val screenWidth = gbaWidth * scale
            val screenHeight = gbaHeight * scale
            val screenLeft = box.left + (box.width() - screenWidth) / 2
            val screenTop =
                if (side || folded) box.top + (box.height() - screenHeight) / 2 else box.top
            val screen =
                RectF(screenLeft, screenTop, screenLeft + screenWidth, screenTop + screenHeight)
            val pad = max(6 * dp, scale * 1.5f)

            val shoulderHeight = max(44 * dp, min(64 * dp, height * 0.08f))
            val pillHeight = 30 * dp
            val gap = 14 * dp
            val dpadSize: Float
            val abSize: Float
            val pillWidth: Float
            val dpadCenter: PointF
            val abCenter: PointF
            val pillsCenter: PointF
            val shoulderL: RectF
            val shoulderR: RectF

            if (side) {
                val panelWidth = screen.left - pad
                dpadSize = min(panelWidth * 0.82f, height * 0.42f)
                abSize = min(panelWidth * 0.36f, height * 0.2f)
                pillWidth = min(88 * dp, panelWidth * 0.42f)
                dpadCenter = PointF(panelWidth / 2, height * 0.52f)
                abCenter = PointF(width - panelWidth / 2, height * 0.52f)
                pillsCenter = PointF(panelWidth / 2, height - margin - pillHeight / 2 - 6 * dp)
                val shoulderWidth = min(panelWidth - 2 * margin, 150 * dp)
                shoulderL = RectF(margin, margin, margin + shoulderWidth, margin + shoulderHeight)
                shoulderR = RectF(
                    width - margin - shoulderWidth, margin, width - margin, margin + shoulderHeight
                )
            } else {
                val shouldersBesideScreen = screen.left - pad - 2 * margin >= 70 * dp
                val areaTop = if (folded) hingeBottom else screen.bottom + pad + margin
                // Leaves room at the bottom for the status line.
                val areaHeight = height - areaTop - margin - 22 * dp
                val rowGap = 20 * dp
                val shoulderRow = if (shouldersBesideScreen) 0f else shoulderHeight + rowGap
                dpadSize = minOf(
                    width * 0.4f, 260 * dp, (areaHeight - shoulderRow - rowGap - pillHeight) * 0.95f
                )
                abSize = min(width * 0.17f, dpadSize * 0.44f)
                pillWidth = min(96 * dp, width * 0.2f)

                // The controls stay together in one block, as on a GBA, rather than spreading over
                // a tall screen. The block sits a little below the middle, where thumbs rest.
                val blockHeight = shoulderRow + dpadSize + rowGap + pillHeight
                val blockTop = areaTop + max(0f, (areaHeight - blockHeight) * 0.55f)
                if (shouldersBesideScreen) {
                    val shoulderWidth = min(screen.left - pad - 2 * margin, 150 * dp)
                    shoulderL = RectF(
                        margin, screen.top, margin + shoulderWidth, screen.top + shoulderHeight
                    )
                    shoulderR = RectF(
                        width - margin - shoulderWidth, screen.top,
                        width - margin, screen.top + shoulderHeight
                    )
                } else {
                    val shoulderWidth = min(width * 0.32f, 160 * dp)
                    shoulderL = RectF(margin, blockTop, margin + shoulderWidth, blockTop + shoulderHeight)
                    shoulderR = RectF(
                        width - margin - shoulderWidth, blockTop,
                        width - margin, blockTop + shoulderHeight
                    )
                }
                val dpadTop = blockTop + shoulderRow
                dpadCenter = PointF(width * 0.25f, dpadTop + dpadSize / 2)
                abCenter = PointF(width * 0.75f, dpadTop + dpadSize / 2)
                pillsCenter = PointF(width / 2, dpadTop + dpadSize + rowGap + pillHeight / 2)
            }

            // A up and to the right of B, as on a GBA.
            val buttonA = PointF(abCenter.x + abSize * 0.62f, abCenter.y - abSize * 0.38f)
            val buttonB = PointF(abCenter.x - abSize * 0.62f, abCenter.y + abSize * 0.38f)
            val pillTop = pillsCenter.y - pillHeight / 2
            val select = RectF(
                pillsCenter.x - gap / 2 - pillWidth, pillTop,
                pillsCenter.x - gap / 2, pillTop + pillHeight
            )
            val start = RectF(
                pillsCenter.x + gap / 2, pillTop,
                pillsCenter.x + gap / 2 + pillWidth, pillTop + pillHeight
            )

            return GbaLayout(
                screen = screen,
                bezelPadding = pad,
                dpadCenter = dpadCenter,
                dpadRadius = max(dpadSize, 0f) / 2,
                buttonA = buttonA,
                buttonB = buttonB,
                faceButtonRadius = max(abSize, 0f) / 2,
                shoulderL = shoulderL,
                shoulderR = shoulderR,
                select = select,
                start = start,
            )
        }
    }
}
