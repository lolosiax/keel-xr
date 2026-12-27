package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** Standing 空间绝对位姿（米 / 度）。 */
@Serializable
data class WindowWorldTransform(
    val x: Float = 0f,
    val y: Float = 1.15f,
    val z: Float = -1.6f,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
)
