package com.sobbify.filmforge.framer

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Chooses a zoom that gives the subject a comfortable size. The camera zooms about the middle of
 * the picture, so an off-centre subject limits how far in it can go. Nothing here touches Android.
 */
object AutoZoom {
    const val LIMIT = 3f
    private const val MARGIN = 0.05f

    /** @return the zoom to move to, or null to stay at [zoom]. */
    fun target(scene: Scene, zoom: Float, maxZoom: Float): Float? {
        val s = scene.subject ?: return null
        // A shape found by saliency is too uncertain to move the lens for.
        if (s.kind == Kind.SHAPE || s.score < 0.45f) return null
        val box = s.box
        val size = max(box.width, box.height)
        if (size <= 0.01f) return null
        val wanted = when (s.kind) {
            Kind.PERSON -> 0.72f
            Kind.ANIMAL -> 0.62f
            else -> 0.55f
        }
        // How far the picture can grow before the subject, or a companion, leaves it.
        val keep = listOf(box) + scene.others.filter { it.box.area > box.area * 0.3f }.map { it.box }
        val reach = keep.maxOf { maxOf(0.5f - it.left, it.right - 0.5f, 0.5f - it.top, it.bottom - 0.5f) }
        val room = (0.5f - MARGIN) / max(reach, 0.05f)
        val tight = box.left < 0.01f || box.right > 0.99f || size > 0.94f
        val factor = when {
            size < wanted * 0.75f && room > 1f -> min(wanted / size, room)
            tight && zoom > 1f -> 0.8f
            else -> return null
        }
        val next = (zoom * factor).coerceIn(1f, max(1f, min(maxZoom, LIMIT)))
        // Small corrections are not worth the movement.
        return next.takeIf { abs(it / zoom - 1f) > 0.12f }
    }

    /** Where a box lands after the zoom changes by [ratio]. */
    fun rescale(box: Box, ratio: Float) = Box(
        0.5f + (box.left - 0.5f) * ratio, 0.5f + (box.top - 0.5f) * ratio,
        0.5f + (box.right - 0.5f) * ratio, 0.5f + (box.bottom - 0.5f) * ratio,
    ).clamped()
}
