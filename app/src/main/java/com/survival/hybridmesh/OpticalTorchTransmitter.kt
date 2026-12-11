package com.survival.hybridmesh

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class OpticalTorchTransmitter(context: Context) {

    companion object {
        private const val BIT_DURATION_MS = 100L
        private const val PREAMBLE = "10101100"
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val backCameraId: String? = findBackCameraWithFlash()
    private var transmitJob: Job? = null

    private fun findBackCameraWithFlash(): String? {
        return try {
            cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) ?: false
                facing == CameraCharacteristics.LENS_FACING_BACK && hasFlash
            }
        } catch (e: Exception) {
            null
        }
    }

    fun encodeGpsTo32BitPayload(latitude: Double, longitude: Double): String {
        val normLat = ((latitude.coerceIn(-90.0, 90.0) + 90.0) / 180.0 * 65535.0).roundToInt()
        val normLon = ((longitude.coerceIn(-180.0, 180.0) + 180.0) / 360.0 * 65535.0).roundToInt()

        val latBits = normLat.toString(2).padStart(16, '0')
        val lonBits = normLon.toString(2).padStart(16, '0')
        return latBits + lonBits
    }

    suspend fun transmit32BitPayload(
        payload32Bit: String,
        repeatCount: Int = 3,
        onProgress: ((currentBitIndex: Int, totalBits: Int, isTorchOn: Boolean) -> Unit)? = null
    ) = coroutineScope {
        val cameraId = backCameraId ?: return@coroutineScope
        val singleFrame = PREAMBLE + payload32Bit
        val fullBitStream = singleFrame.repeat(repeatCount)

        transmitJob?.cancel()
        transmitJob = launch(Dispatchers.Default) {
            var lastTorchState: Boolean? = null
            val startTime = SystemClock.elapsedRealtime()

            try {
                for (i in fullBitStream.indices) {
                    if (!isActive) break
                    val shouldTurnOn = fullBitStream[i] == '1'

                    if (lastTorchState != shouldTurnOn) {
                        cameraManager.setTorchMode(cameraId, shouldTurnOn)
                        lastTorchState = shouldTurnOn
                    }

                    onProgress?.invoke(i + 1, fullBitStream.length, shouldTurnOn)

                    val nextBitTargetTime = startTime + (i + 1) * BIT_DURATION_MS
                    val sleepDuration = nextBitTargetTime - SystemClock.elapsedRealtime()
                    if (sleepDuration > 0) {
                        delay(sleepDuration)
                    }
                }
            } finally {
                try {
                    cameraManager.setTorchMode(cameraId, false)
                } catch (_: Exception) {
                }
            }
        }
        transmitJob?.join()
    }

    fun stop() {
        transmitJob?.cancel()
    }
}