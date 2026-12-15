package dev.tip.spatial.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.GyroTimeline
import dev.tip.core.tracking.OrientationEstimate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Runtime sensor discovery and timestamped samples. Acceleration is measured/reported, not fused to metric position. */
class MotionSensorEngine(context: Context) : SensorEventListener {
    data class SensorDescription(
        val name: String,
        val vendor: String,
        val type: Int,
        val version: Int,
        val resolution: Float,
        val maximumRange: Float,
        val minimumDelayUs: Int,
        val wakeUp: Boolean,
    )

    data class Sample(
        val timestampNs: Long,
        val x: Float,
        val y: Float,
        val z: Float,
        val accuracy: Int,
    )

    data class Snapshot(
        val sensors: List<SensorDescription>,
        val gyroAvailable: Boolean,
        val accelerometerAvailable: Boolean,
        val linearAccelerationAvailable: Boolean,
        val gravityAvailable: Boolean,
        val gyro: Sample?,
        val accelerometer: Sample?,
        val linearAcceleration: Sample?,
        val gravity: Sample?,
        val measuredGyroRateHz: Double,
        val measuredAccelerometerRateHz: Double,
        val measuredLinearAccelerationRateHz: Double,
        val latestTimestampNs: Long?,
    )

    private val manager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensorThread = HandlerThread("TIP-Sensors").apply { start() }
    private val sensorHandler = Handler(sensorThread.looper)
    private val gyroSensor = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelerometerSensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val linearAccelerationSensor = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gravitySensor = manager.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val timeline = GyroTimeline()
    private val sampleByType = ConcurrentHashMap<Int, Sample>()
    private val accuracyByType = ConcurrentHashMap<Int, Int>()
    private val firstTimestampByType = ConcurrentHashMap<Int, AtomicLong>()
    private val lastTimestampByType = ConcurrentHashMap<Int, AtomicLong>()
    private val countByType = ConcurrentHashMap<Int, AtomicLong>()
    private val gyroEventCount = AtomicLong(0L)
    @Volatile private var firstGyroTimestampNs: Long? = null
    @Volatile private var lastGyroTimestampNs: Long? = null
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        sensorHandler.post {
            timeline.reset()
            sampleByType.clear()
            accuracyByType.clear()
            firstTimestampByType.clear()
            lastTimestampByType.clear()
            countByType.clear()
            firstGyroTimestampNs = null
            lastGyroTimestampNs = null
            gyroEventCount.set(0L)
            listOfNotNull(gyroSensor, accelerometerSensor, linearAccelerationSensor, gravitySensor).distinctBy { it.type }
                .forEach { sensor ->
                    manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, sensorHandler)
                }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        sensorHandler.post { manager.unregisterListener(this) }
    }

    fun orientationAt(timestampNs: Long): OrientationEstimate? = timeline.orientationAt(timestampNs)

    fun latestGyroTimestampNs(): Long? = lastGyroTimestampNs

    fun snapshot(): Snapshot {
        val all = manager.getSensorList(Sensor.TYPE_ALL).map { sensor ->
            SensorDescription(
                name = sensor.name,
                vendor = sensor.vendor,
                type = sensor.type,
                version = sensor.version,
                resolution = sensor.resolution,
                maximumRange = sensor.maximumRange,
                minimumDelayUs = sensor.minDelay,
                wakeUp = sensor.isWakeUpSensor,
            )
        }
        val first = firstGyroTimestampNs
        val last = lastGyroTimestampNs
        val count = gyroEventCount.get()
        val rate = if (first != null && last != null && last > first && count > 1) {
            (count - 1) * 1_000_000_000.0 / (last - first)
        } else {
            0.0
        }
        return Snapshot(
            sensors = all,
            gyroAvailable = gyroSensor != null,
            accelerometerAvailable = accelerometerSensor != null,
            linearAccelerationAvailable = linearAccelerationSensor != null,
            gravityAvailable = gravitySensor != null,
            gyro = sampleByType[Sensor.TYPE_GYROSCOPE],
            accelerometer = sampleByType[Sensor.TYPE_ACCELEROMETER],
            linearAcceleration = sampleByType[Sensor.TYPE_LINEAR_ACCELERATION],
            gravity = sampleByType[Sensor.TYPE_GRAVITY],
            measuredGyroRateHz = rate,
            measuredAccelerometerRateHz = measuredRate(Sensor.TYPE_ACCELEROMETER),
            measuredLinearAccelerationRateHz = measuredRate(Sensor.TYPE_LINEAR_ACCELERATION),
            latestTimestampNs = sampleByType.values.maxOfOrNull { it.timestampNs },
        )
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!started) return
        val values = event.values
        if (values.size < 3) return
        val accuracy = accuracyByType[event.sensor.type] ?: event.accuracy
        val sample = Sample(event.timestamp, values[0], values[1], values[2], accuracy)
        sampleByType[event.sensor.type] = sample
        recordRate(event.sensor.type, event.timestamp)
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            timeline.add(event.timestamp, Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble()), accuracy)
            if (firstGyroTimestampNs == null) firstGyroTimestampNs = event.timestamp
            lastGyroTimestampNs = event.timestamp
            gyroEventCount.incrementAndGet()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor != null) accuracyByType[sensor.type] = accuracy
    }

    private fun recordRate(type: Int, timestampNs: Long) {
        firstTimestampByType.computeIfAbsent(type) { AtomicLong(0L) }.compareAndSet(0L, timestampNs)
        lastTimestampByType.computeIfAbsent(type) { AtomicLong(0L) }.set(timestampNs)
        countByType.computeIfAbsent(type) { AtomicLong(0L) }.incrementAndGet()
    }

    private fun measuredRate(type: Int): Double {
        val first = firstTimestampByType[type]?.get() ?: return 0.0
        val last = lastTimestampByType[type]?.get() ?: return 0.0
        val count = countByType[type]?.get() ?: return 0.0
        return if (count > 1L && last > first) (count - 1L) * 1_000_000_000.0 / (last - first) else 0.0
    }

    fun shutdown() {
        stop()
        sensorHandler.post { sensorThread.quitSafely() }
    }
}
