package com.survival.hybridmesh

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import java.util.Locale

data class NavigationGuidance(
    val distanceMeters: Float,
    val formattedDistance: String,
    val targetTrueBearing: Float,
    val deviceTrueHeading: Float,
    val relativeArrowAngle: Float,
    val cardinalDirection: String
)

class OfflineCompassNavigator(
    context: Context,
    private val onGuidanceUpdated: (NavigationGuidance) -> Unit
) : SensorEventListener, LocationListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private var targetLocation: Location? = null
    private var currentLocation: Location? = null

    private var smoothedAzimuthDeg: Float = 0f
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    fun setTargetCoordinates(latitude: Double, longitude: Double) {
        targetLocation = Location("optical_mesh_target").apply {
            this.latitude = latitude
            this.longitude = longitude
        }
        recalculateGuidance()
    }

    @SuppressLint("MissingPermission")
    fun startNavigation() {
        val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rotationSensor != null) {
            sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        }

        if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            currentLocation = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                2000L,
                1.0f,
                this
            )
        }
        recalculateGuidance()
    }

    fun stopNavigation() {
        sensorManager.unregisterListener(this)
        locationManager.removeUpdates(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            SensorManager.getOrientation(rotationMatrix, orientationAngles)

            val rawMagneticDeg = ((Math.toDegrees(orientationAngles[0].toDouble()) + 360.0) % 360.0).toFloat()

            val declination = currentLocation?.let { loc ->
                GeomagneticField(
                    loc.latitude.toFloat(),
                    loc.longitude.toFloat(),
                    loc.altitude.toFloat(),
                    System.currentTimeMillis()
                ).declination
            } ?: 0f

            val trueHeading = (rawMagneticDeg + declination + 360f) % 360f
            smoothedAzimuthDeg = smoothAngle(smoothedAzimuthDeg, trueHeading, alpha = 0.2f)
            recalculateGuidance()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onLocationChanged(location: Location) {
        currentLocation = location
        recalculateGuidance()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    private fun recalculateGuidance() {
        val target = targetLocation ?: return
        val current = currentLocation ?: return

        val distance = current.distanceTo(target)
        val bearingToTarget = (current.bearingTo(target) + 360f) % 360f
        val relativeAngle = (bearingToTarget - smoothedAzimuthDeg + 360f) % 360f

        onGuidanceUpdated(
            NavigationGuidance(
                distanceMeters = distance,
                formattedDistance = formatDistance(distance),
                targetTrueBearing = bearingToTarget,
                deviceTrueHeading = smoothedAzimuthDeg,
                relativeArrowAngle = relativeAngle,
                cardinalDirection = toCardinalDirection(bearingToTarget)
            )
        )
    }

    private fun smoothAngle(current: Float, target: Float, alpha: Float): Float {
        var diff = target - current
        if (diff > 180f) diff -= 360f
        if (diff < -180f) diff += 360f
        return (current + alpha * diff + 360f) % 360f
    }

    private fun formatDistance(meters: Float): String {
        return if (meters < 1000f) {
            "${meters.toInt()} m"
        } else {
            String.format(Locale.US, "%.2f km", meters / 1000f)
        }
    }

    private fun toCardinalDirection(bearing: Float): String {
        val directions = arrayOf("북(N)", "북동(NE)", "동(E)", "남동(SE)", "남(S)", "남서(SW)", "서(W)", "북서(NW)")
        val index = (((bearing + 22.5f) % 360f) / 45f).toInt()
        return directions[index]
    }
}