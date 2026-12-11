package com.survival.hybridmesh

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

class OpticalSignalAnalyzer(
    private val onStatusUpdate: (contrastDelta: Int, isHigh: Boolean, fps: Int) -> Unit,
    private val onPacketDecoded: (binaryPayload: String) -> Unit
) : ImageAnalysis.Analyzer {

    companion object {
        private const val BIT_DURATION_MS = 100L
        private const val OVERSAMPLE_INTERVAL_MS = 25L
        private const val PREAMBLE = "10101100"
        private const val PAYLOAD_LENGTH = 32
        private const val INNER_ROI_RADIUS = 24
        private const val OUTER_BG_RADIUS = 44
    }

    private var minContrast = 255f
    private var maxContrast = 0f

    private var lastOversampleTime = 0L
    private var bitWindowStartTime = 0L
    private val currentBitVotes = mutableListOf<Boolean>()

    private val bitStreamBuffer = StringBuilder()
    private var isReceivingPayload = false

    private var frameCount = 0
    private var lastFpsTimestamp = System.currentTimeMillis()
    private var measuredFps = 0

    override fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        updateFpsCounter(now)

        val contrastDelta = extractLocalContrastDelta(image)

        minContrast = minContrast * 0.96f + contrastDelta * 0.04f
        maxContrast = if (contrastDelta > maxContrast) {
            contrastDelta.toFloat()
        } else {
            maxContrast * 0.99f + contrastDelta * 0.01f
        }

        val dynamicThreshold = ((minContrast + maxContrast) / 2f).coerceAtLeast(25f)
        val isSignalHigh = contrastDelta > dynamicThreshold

        onStatusUpdate(contrastDelta, isSignalHigh, measuredFps)

        if (now - lastOversampleTime >= OVERSAMPLE_INTERVAL_MS) {
            lastOversampleTime = now
            if (bitWindowStartTime == 0L) {
                bitWindowStartTime = now
            }
            currentBitVotes.add(isSignalHigh)
        }

        if (bitWindowStartTime > 0L && now - bitWindowStartTime >= BIT_DURATION_MS) {
            bitWindowStartTime = now
            if (currentBitVotes.isNotEmpty()) {
                val highVotes = currentBitVotes.count { it }
                val decidedBit = if (highVotes > currentBitVotes.size / 2) '1' else '0'
                currentBitVotes.clear()
                processDecidedBit(decidedBit)
            }
        }

        image.close()
    }

    private fun extractLocalContrastDelta(image: ImageProxy): Int {
        val yPlane = image.planes[0]
        val buffer: ByteBuffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride

        val cx = image.width / 2
        val cy = image.height / 2

        val outerStartX = (cx - OUTER_BG_RADIUS).coerceAtLeast(0)
        val outerEndX = (cx + OUTER_BG_RADIUS).coerceAtMost(image.width - 1)
        val outerStartY = (cy - OUTER_BG_RADIUS).coerceAtLeast(0)
        val outerEndY = (cy + OUTER_BG_RADIUS).coerceAtMost(image.height - 1)

        var innerPeak = 0
        var outerSum = 0L
        var outerCount = 0

        for (y in outerStartY..outerEndY) {
            val rowOffset = y * rowStride
            val dy = abs(y - cy)

            for (x in outerStartX..outerEndX) {
                val index = rowOffset + x * pixelStride
                if (index >= buffer.limit()) continue

                val lum = buffer.get(index).toInt() and 0xFF
                val dx = abs(x - cx)

                if (dx <= INNER_ROI_RADIUS && dy <= INNER_ROI_RADIUS) {
                    innerPeak = max(innerPeak, lum)
                } else {
                    outerSum += lum
                    outerCount++
                }
            }
        }

        val avgBackground = if (outerCount > 0) (outerSum / outerCount).toInt() else 0
        return (innerPeak - avgBackground).coerceAtLeast(0)
    }

    private fun processDecidedBit(bit: Char) {
        bitStreamBuffer.append(bit)

        if (!isReceivingPayload) {
            if (bitStreamBuffer.length >= PREAMBLE.length) {
                val tail = bitStreamBuffer.substring(bitStreamBuffer.length - PREAMBLE.length)
                if (tail == PREAMBLE) {
                    isReceivingPayload = true
                    bitStreamBuffer.clear()
                } else if (bitStreamBuffer.length > 64) {
                    bitStreamBuffer.delete(0, 32)
                }
            }
        } else {
            if (bitStreamBuffer.length == PAYLOAD_LENGTH) {
                val payload = bitStreamBuffer.toString()
                onPacketDecoded(payload)
                bitStreamBuffer.clear()
                isReceivingPayload = false
            }
        }
    }

    private fun updateFpsCounter(now: Long) {
        frameCount++
        if (now - lastFpsTimestamp >= 1000L) {
            measuredFps = frameCount
            frameCount = 0
            lastFpsTimestamp = now
        }
    }
}