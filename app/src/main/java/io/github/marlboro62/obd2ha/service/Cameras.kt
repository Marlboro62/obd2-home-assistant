package io.github.marlboro62.obd2ha.service

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.CamcorderProfile
import android.media.MediaRecorder
import android.util.Size
import io.github.marlboro62.obd2ha.core.Ability
import io.github.marlboro62.obd2ha.core.Definition

/** Lit ce que les caméras du téléphone savent filmer, sans les ouvrir. */
object Cameras {
    private val PROFILES = mapOf(Definition.UHD to CamcorderProfile.QUALITY_2160P, Definition.FHD to CamcorderProfile.QUALITY_1080P, Definition.HD to CamcorderProfile.QUALITY_720P, Definition.SD to CamcorderProfile.QUALITY_480P)

    /** Caméra principale de ce côté, ou null s'il n'y en a pas. */
    private fun find(c: Context, front: Boolean): Pair<String, CameraCharacteristics>? {
        val m = c.getSystemService(CameraManager::class.java) ?: return null
        val side = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        return m.cameraIdList.asSequence().map { it to m.getCameraCharacteristics(it) }.find { it.second.get(CameraCharacteristics.LENS_FACING) == side }
    }

    fun ranges(c: Context, front: Boolean): List<Pair<Int, Int>> = runCatching {
        find(c, front)?.second?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { it.lower to it.upper }
    }.getOrNull().orEmpty()

    /** Null si la caméra n'existe pas ou ne se laisse pas lire. */
    @Suppress("DEPRECATION") // la version par nom de caméra demande Android 12
    fun read(c: Context, front: Boolean): Ability? = runCatching {
        val (id, k) = find(c, front) ?: return null
        val map = k.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP); val ranges = ranges(c, front)
        val rates = PROFILES.filter { (_, p) -> id.toIntOrNull()?.let { CamcorderProfile.hasProfile(it, p) } == true }.keys.associateWith { d ->
            val frame = runCatching { map?.getOutputMinFrameDuration(MediaRecorder::class.java, Size(d.width, d.height)) }.getOrNull() ?: 0L
            Ability.rates(ranges, if (frame > 0) 1e9 / frame else 30.0)
        }
        val focus = k.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
        Ability(
            rates,
            sport = k.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)?.contains(CameraCharacteristics.CONTROL_SCENE_MODE_SPORTS) == true,
            far = (k.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f && k.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CameraCharacteristics.CONTROL_AF_MODE_OFF) == true &&
                (focus == CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE || focus == CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED),
        ).takeIf { rates.isNotEmpty() }
    }.getOrNull()
}
