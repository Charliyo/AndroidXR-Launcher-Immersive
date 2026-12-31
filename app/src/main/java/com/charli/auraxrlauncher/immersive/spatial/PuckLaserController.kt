package com.charli.auraxrlauncher.immersive.spatial

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log

/**
 * Streams smoothed 3D laser ray direction from the Aura puck's 200 Hz IMU
 * (`Sensor.TYPE_GAME_ROTATION_VECTOR`, falling back to `Sensor.TYPE_ROTATION_VECTOR`).
 */
class PuckLaserController(
    context: Context,
    private val onDirection: (direction: Vec3, isActive: Boolean) -> Unit,
) : SensorEventListener {

    companion object {
        private const val TAG = "AuraXRPuckLaser"
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val calibration = PuckLaserCalibration()
    private val quatBuffer = FloatArray(4)
    private var lastQuat: Quat? = null
    private var running = false

    val isSensorAvailable: Boolean
        get() = rotationSensor != null

    fun start() {
        if (running) return
        val sensor = rotationSensor
        if (sensor == null) {
            Log.w(TAG, "No rotation vector sensor available; puck laser disabled")
            onDirection(Vec3(0f, 0f, -1f), false)
            return
        }
        val ok = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        running = ok
        Log.i(TAG, "Registered puck laser sensor '${sensor.name}' ok=$ok")
    }

    fun stop() {
        if (!running) return
        sensorManager.unregisterListener(this)
        running = false
    }

    fun recenter() {
        val q = lastQuat
        if (q != null) {
            calibration.calibrate(q)
            onDirection(Vec3(0f, 0f, -1f), true)
            Log.i(TAG, "Recentered puck laser forward")
        } else {
            calibration.resetCalibration()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getQuaternionFromVector(quatBuffer, event.values)
        // Android returns [w, x, y, z]
        val q = Quat(
            x = quatBuffer[1],
            y = quatBuffer[2],
            z = quatBuffer[3],
            w = quatBuffer[0],
        )
        lastQuat = q
        val dir = calibration.update(q)
        onDirection(dir, true)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
