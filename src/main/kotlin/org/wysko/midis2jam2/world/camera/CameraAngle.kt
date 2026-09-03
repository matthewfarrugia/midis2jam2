/*
 * Copyright (C) 2025 Jacob Wysko
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see https://www.gnu.org/licenses/.
 */
package org.wysko.midis2jam2.world.camera

import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import org.wysko.midis2jam2.util.Utils
import kotlin.math.max
import kotlin.math.min

/** Defines angles for cameras. */
enum class CameraAngle(locX: Float, locY: Float, locZ: Float, rotX: Float, rotY: Float, rotZ: Float) {

    /** Camera 1A. */
    CAMERA_1A(-2f, 92f, 134f, Utils.rad(18.44f), Utils.rad(180f), 0f),

    /** Camera 1B. */
    CAMERA_1B(60f, 92f, 124f, Utils.rad(18.5), Utils.rad(204.4), 0f),

    /** Camera 1C. */
    CAMERA_1C(-59.5f, 90.8f, 94.4f, Utils.rad(23.9), Utils.rad(153.6), 0f),

    /** Camera 2A. */
    PIANO(-36f, 76f, 76f, 0.6651036f, -2.9693506f, -2.2574514E-4f),

    PIANO2(-94f, 53f, 49f, 0.1998216f, 1.8659327f, -4.646182E-5f),

    PIANOCLOSE(-51f, 46f, 44f, 0.67621094f, -3.1047125f, 2.5443733E-5f),

    DRUMS(-20f, 50f, -15f, 0.35497627f, 2.7976146f, 2.514571E-5f),

    /** Camera 2B. */
    UNDER_RIDE(51f, 28f, -44f, 0.06884311f, -1.991426f, 2.5462356E-5f),

    OVERHEAD(2f, 100f, -11f, 0.84813946f, 3.1189075f, 2.5333837E-5f),

    /** Camera 3A. */
    TRUMPET(-132f, 57f, 25f, 0.29488835f, 1.9255301f, -2.3405254E-4f),

    /** Camera 3B. */
    BASS(-84f, 75f, 29f, 0.42259726f, -3.029695f, 1.507066E-5f),

    /** Camera 4A. */
    GUITAR(23f, 59f, 99f, 0.38759914f, 2.7968838f, 1.05105326E-4f),

    /** Camera 4B. */
    VIBES(93f, 48f, 17f, 0.4006265f, -2.9072511f, -8.1382685E-5f),

    /** Camera 5. */
    RECORDERS(-23f, 65f, 24f, 0.33905527f, -2.82559f, 3.729016E-5f),
    FLUTES(106f, 73f, 26f, 0.43505472f, -2.0744383f, 2.345443E-5f),

    /** Camera 6A. */
    FIDDLE(-22f, 49f, 66f, 0.24401537f, 2.5515766f, 2.9146671E-5f),

    DRUMSANDBASS(26f, 27f, 11f, -0.004399145f, -2.4982612f, 2.534629E-5f),
    VIBESANDGUITAR (-18f, 57f, 29f, 0.3861658f, 1.7639129f, -2.0891426E-5f),
    /** Camera 6B. */
    BACKSTAGE(112f, 135f, -144f, 0.57432926f, -0.7519919f, 2.7507544E-5f);

    /** The location of the camera. */
    val location: Vector3f = Vector3f(locX, locY, locZ)

    /** The rotation of the camera. */
    val rotation: Quaternion = Quaternion().fromAngles(rotX, rotY, rotZ)

    companion object {
        /** Checks the camera's position and ensures it stays within a certain bounding box. */
        fun preventCameraFromLeaving(camera: com.jme3.renderer.Camera) {
            val location = camera.location
            camera.location = Vector3f(
                if (location.x > 0) min(location.x, 400f) else max(location.x, -400f),
                if (location.y > 0) min(location.y, 432f) else max(location.y, -432f),
                if (location.z > 0) min(location.z, 400f) else max(location.z, -400f)
            )
        }

        /**
         * Given the [currentCameraAngle] and the [name] of the specified camera action, determines the correct
         * [CameraAngle] to switch to.
         *
         * @param currentCameraAngle The current camera angle.
         * @param name The name of the camera action.
         */
        fun handleCameraAngle(currentCameraAngle: CameraAngle, name: String): CameraAngle = when (name) {
            "cam1" -> when (currentCameraAngle) {
                CAMERA_1A -> CAMERA_1B
                CAMERA_1B -> CAMERA_1C
                else -> CAMERA_1A
            }
            "cam1_a" -> CAMERA_1A
            "cam1_b" -> CAMERA_1B
            "cam1_c" -> CAMERA_1C

            "cam2" -> if (currentCameraAngle == PIANO) PIANO2 else PIANO
            "cam2_a" -> PIANO
            "cam2_b" -> PIANO2
            "cam2_c" -> PIANOCLOSE

            "cam3" -> if (currentCameraAngle == BASS) TRUMPET else BASS
            "cam3_a" -> BASS
            "cam3_b" -> TRUMPET

            "cam4" -> if (currentCameraAngle == GUITAR) VIBES else GUITAR
            "cam4_a" -> GUITAR
            "cam4_b" -> VIBES

            "cam5" -> if (currentCameraAngle == RECORDERS) FLUTES else RECORDERS
            "cam5_a" -> RECORDERS
            "cam5_b" -> FLUTES

            "cam6" -> if (currentCameraAngle == FIDDLE) BACKSTAGE else FIDDLE
            "cam6_a" -> FIDDLE
            "cam6_b" -> BACKSTAGE

            "cam7" -> if (currentCameraAngle == DRUMS) OVERHEAD else DRUMS
            "cam7_a" -> DRUMS
            "cam7_b" -> OVERHEAD
            "cam7_c" -> UNDER_RIDE

            "cam8" -> if (currentCameraAngle == DRUMSANDBASS) VIBESANDGUITAR else DRUMSANDBASS
            "cam8_a" -> DRUMSANDBASS
            "cam8_b" -> VIBESANDGUITAR

            "cam_reset" -> CAMERA_1A
            else -> CAMERA_1A // Shouldn't ever happen
        }
    }
}
