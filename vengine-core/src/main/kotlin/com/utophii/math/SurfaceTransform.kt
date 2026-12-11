package com.utophii.math

import com.utophii.api.SurfacePlacement
import org.bukkit.Location
import org.bukkit.util.Vector
import kotlin.math.abs

// double precision basis matching Orientation.facing, retained with the frame transform
internal class SurfaceTransform(placement: SurfacePlacement) {
    private val forward = placement.normal
    private val up = (if (abs(forward.y) >= Orientation.POLE_THRESHOLD) Vector(0, 0, 1) else Vector(0, 1, 0))
        .let { reference -> reference.subtract(forward.clone().multiply(reference.dot(forward))).normalize() }
    private val right = up.clone().crossProduct(forward)
    val offset: Vector = forward.clone().multiply(placement.offset)

    fun rotate(point: Location) {
        val x = point.x
        val y = point.y
        val z = point.z
        point.x = right.x * x + up.x * y + forward.x * z
        point.y = right.y * x + up.y * y + forward.y * z
        point.z = right.z * x + up.z * y + forward.z * z
    }
}