package dev.tip.core.math

import kotlin.math.hypot

/** Pixel or normalized-image coordinate. Image origin is top-left; +y points down. */
data class Vec2(val x: Double, val y: Double) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite()
    fun distanceTo(other: Vec2): Double = hypot(x - other.x, y - other.y)
}
