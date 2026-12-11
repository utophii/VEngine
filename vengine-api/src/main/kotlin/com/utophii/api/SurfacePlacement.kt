package com.utophii.api

import org.bukkit.util.RayTraceResult
import org.bukkit.util.Vector
import kotlin.math.hypot

// places local XY geometry against a surface, with local +Z facing out of it
class SurfacePlacement(normal: Vector, val offset: Double = DEFAULT_OFFSET) {
    private val direction: Vector

    // a copy of the unit normal. Changing it does not change this placement
    val normal: Vector get() = direction.clone()

    init {
        val length = hypot(hypot(normal.x, normal.y), normal.z)
        require(length.isFinite() && length > 0.0) { "surfacePlacement.normal must be finite and nonzero" }
        require(offset.isFinite() && offset >= 0.0) { "surfacePlacement.offset must be finite and nonnegative" }
        direction = Vector(normal.x / length, normal.y / length, normal.z / length)
    }

    companion object {
        const val DEFAULT_OFFSET = 0.01

        // returns null for a hit without a usable block face
        fun fromHit(hit: RayTraceResult, offset: Double = DEFAULT_OFFSET): SurfacePlacement? {
            val normal = hit.hitBlockFace?.direction ?: return null
            if (normal.lengthSquared() == 0.0) return null
            return SurfacePlacement(normal, offset)
        }
    }
}