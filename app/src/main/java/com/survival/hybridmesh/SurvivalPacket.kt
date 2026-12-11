package com.survival.hybridmesh

import org.json.JSONObject
import java.util.UUID

data class DisasterPacket(
    val packetId: String = UUID.randomUUID().toString(),
    val latitude: Double,
    val longitude: Double,
    val sourceType: String,
    val ttl: Int = 5,
    val timestamp: Long = System.currentTimeMillis()
) {
    fun toBytes(): ByteArray {
        val json = JSONObject().apply {
            put("id", packetId)
            put("lat", latitude)
            put("lon", longitude)
            put("src", sourceType)
            put("ttl", ttl)
            put("ts", timestamp)
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        fun fromBytes(bytes: ByteArray): DisasterPacket? {
            return try {
                val json = JSONObject(String(bytes, Charsets.UTF_8))
                DisasterPacket(
                    packetId = json.getString("id"),
                    latitude = json.getDouble("lat"),
                    longitude = json.getDouble("lon"),
                    sourceType = json.optString("src", "UNKNOWN"),
                    ttl = json.getInt("ttl"),
                    timestamp = json.getLong("ts")
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

object SurvivalPacketDecoder {
    fun decode32BitToGps(binaryPayload: String): Pair<Double, Double> {
        require(binaryPayload.length == 32)
        val latInt = binaryPayload.substring(0, 16).toInt(2)
        val lonInt = binaryPayload.substring(16, 32).toInt(2)

        val latitude = (latInt / 65535.0) * 180.0 - 90.0
        val longitude = (lonInt / 65535.0) * 360.0 - 180.0
        return Pair(latitude, longitude)
    }
}