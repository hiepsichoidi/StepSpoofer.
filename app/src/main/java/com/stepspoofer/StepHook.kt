package com.stepspoofer

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XCallback
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class StepHook : IXposedHookLoadPackage {

    companion object {
        // Tuned from observed data: 340ms -> ~05:17/km, 461ms -> ~09:20/km
        // 360-425ms targets ~06:00-08:00/km
        private const val DEFAULT_MIN_STEP_INTERVAL_MS = 360L
        private const val DEFAULT_MAX_STEP_INTERVAL_MS = 425L
        private const val INITIAL_STEPS = 100L
        private const val PREFS_RELOAD_INTERVAL_MS = 2000L

        private val prefs by lazy {
            XSharedPreferences("com.stepspoofer", MainActivity.PREFS_NAME).apply {
                makeWorldReadable()
            }
        }
        private val lastPrefsReloadMs = AtomicLong(0L)
        private val totalSteps = AtomicLong(INITIAL_STEPS)
        private val lastStepTimeMs = AtomicLong(0L)
        @Volatile
        private var nextDelayMs = Random.nextLong(
            DEFAULT_MIN_STEP_INTERVAL_MS,
            DEFAULT_MAX_STEP_INTERVAL_MS + 1
        )
        private val activeRunnables = ConcurrentHashMap<SensorEventListener, Pair<Handler, Runnable>>()

        private fun currentDelayRange(): Pair<Long, Long> {
            val now = SystemClock.elapsedRealtime()
            val prevReload = lastPrefsReloadMs.get()
            if (now - prevReload >= PREFS_RELOAD_INTERVAL_MS &&
                lastPrefsReloadMs.compareAndSet(prevReload, now)
            ) {
                runCatching { prefs.reload() }
            }
            val minMs = runCatching {
                prefs.getLong(MainActivity.KEY_MIN_DELAY_MS, DEFAULT_MIN_STEP_INTERVAL_MS)
            }.getOrDefault(DEFAULT_MIN_STEP_INTERVAL_MS).coerceAtLeast(100L)
            val maxMs = runCatching {
                prefs.getLong(MainActivity.KEY_MAX_DELAY_MS, DEFAULT_MAX_STEP_INTERVAL_MS)
            }.getOrDefault(DEFAULT_MAX_STEP_INTERVAL_MS).coerceAtLeast(minMs)
            return minMs to maxMs
        }

        private fun nextStepState(): Pair<Long, Long> {
            val now = SystemClock.elapsedRealtime()
            val prev = lastStepTimeMs.get()
            if (now - prev >= (nextDelayMs - 10L) && lastStepTimeMs.compareAndSet(prev, now)) {
                totalSteps.incrementAndGet()
                val (minMs, maxMs) = currentDelayRange()
                nextDelayMs = Random.nextLong(minMs, maxMs + 1)
            }
            return totalSteps.get() to nextDelayMs
        }

        private val virtualStepCounter: Sensor? by lazy {
            createVirtualSensor(
                type = Sensor.TYPE_STEP_COUNTER,
                name = "Virtual Step Counter",
                stringType = Sensor.STRING_TYPE_STEP_COUNTER,
                handle = 9019
            )
        }

        private val virtualStepDetector: Sensor? by lazy {
            createVirtualSensor(
                type = Sensor.TYPE_STEP_DETECTOR,
                name = "Virtual Step Detector",
                stringType = Sensor.STRING_TYPE_STEP_DETECTOR,
                handle = 9018
            )
        }

        private fun createVirtualSensor(
            type: Int,
            name: String,
            stringType: String,
            handle: Int
        ): Sensor? {
            return runCatching {
                val ctor = Sensor::class.java.getDeclaredConstructor()
                ctor.isAccessible = true
                val sensor = ctor.newInstance()
                XposedHelpers.setIntField(sensor, "mType", type)
                XposedHelpers.setIntField(sensor, "mHandle", handle)
                XposedHelpers.setObjectField(sensor, "mName", name)
                XposedHelpers.setObjectField(sensor, "mVendor", "StepSpoofer")
                XposedHelpers.setIntField(sensor, "mVersion", 1)
                XposedHelpers.setFloatField(sensor, "mMaxRange", 1_000_000f)
                XposedHelpers.setFloatField(sensor, "mResolution", 1f)
                runCatching { XposedHelpers.setObjectField(sensor, "mStringType", stringType) }
                runCatching { XposedHelpers.setIntField(sensor, "mMinDelay", 0) }
                sensor
            }.onFailure {
                XposedBridge.log("StepSpoofer: Failed to create virtual sensor ($type): ${it.message}")
            }.getOrNull()
        }

        private fun createSensorEvent(sensor: Sensor, value: Float): SensorEvent? {
            return runCatching {
                val ctor = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                ctor.isAccessible = true
                val event = ctor.newInstance(1)
                event.sensor = sensor
                event.accuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
                event.timestamp = SystemClock.elapsedRealtimeNanos()
                event.values[0] = value
                event
            }.onFailure {
                XposedBridge.log("StepSpoofer: Failed to create SensorEvent: ${it.message}")
            }.getOrNull()
        }

        private fun virtualSensorFor(type: Int): Sensor? = when (type) {
            Sensor.TYPE_STEP_COUNTER -> virtualStepCounter
            Sensor.TYPE_STEP_DETECTOR -> virtualStepDetector
            else -> null
        }

        private fun isStepSensor(sensor: Sensor?): Boolean {
            val type = sensor?.type ?: return false
            return type == Sensor.TYPE_STEP_COUNTER || type == Sensor.TYPE_STEP_DETECTOR
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == "com.stepspoofer") return
        XposedBridge.log("StepSpoofer: loaded into ${lpparam.packageName}")

        // 1. Provide virtual step sensors when emulator lacks hardware step sensors
        XposedBridge.hookAllMethods(SensorManager::class.java, "getDefaultSensor", object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.result != null) return
                val type = param.args.firstOrNull() as? Int ?: return
                val virtual = virtualSensorFor(type) ?: return
                param.result = virtual
            }
        })

        XposedBridge.hookAllMethods(SensorManager::class.java, "getSensorList", object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val type = param.args.firstOrNull() as? Int ?: return
                @Suppress("UNCHECKED_CAST")
                val original = (param.result as? List<Sensor>)?.toMutableList() ?: mutableListOf()

                if (type == Sensor.TYPE_ALL) {
                    if (original.none { it.type == Sensor.TYPE_STEP_COUNTER }) {
                        virtualStepCounter?.let { original.add(it) }
                    }
                    if (original.none { it.type == Sensor.TYPE_STEP_DETECTOR }) {
                        virtualStepDetector?.let { original.add(it) }
                    }
                    param.result = original
                } else if (original.isEmpty()) {
                    virtualSensorFor(type)?.let {
                        original.add(it)
                        param.result = original
                    }
                }
            }
        })

        // 2. Intercept registerListener with highest priority so other sensor hooks cannot override it
        XposedBridge.hookAllMethods(SensorManager::class.java, "registerListener", object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val listener = param.args.firstOrNull { it is SensorEventListener } as? SensorEventListener ?: return
                val sensor = param.args.firstOrNull { it is Sensor } as? Sensor ?: return
                if (!isStepSensor(sensor)) return

                val handler = (param.args.firstOrNull { it is Handler } as? Handler)
                    ?: Handler(Looper.getMainLooper())
                param.setObjectExtra("step_listener", listener)
                param.setObjectExtra("step_sensor", sensor)
                param.setObjectExtra("step_handler", handler)
                param.result = true
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val listener = param.getObjectExtra("step_listener") as? SensorEventListener ?: return
                val sensor = param.getObjectExtra("step_sensor") as? Sensor ?: return
                val handler = param.getObjectExtra("step_handler") as? Handler ?: return

                // Cancel any previous loop for this listener
                activeRunnables.remove(listener)?.let { (oldHandler, oldRunnable) ->
                    oldHandler.removeCallbacks(oldRunnable)
                }

                val runnable = object : Runnable {
                    override fun run() {
                        val (steps, delayMs) = nextStepState()
                        val value = if (sensor.type == Sensor.TYPE_STEP_COUNTER) {
                            steps.toFloat()
                        } else {
                            1.0f
                        }
                        createSensorEvent(sensor, value)?.let { event ->
                            runCatching { listener.onSensorChanged(event) }
                        }
                        handler.postDelayed(this, delayMs)
                    }
                }

                activeRunnables[listener] = handler to runnable
                handler.post(runnable)
                param.result = true
            }
        })

        // 3. Clean up on unregisterListener
        XposedBridge.hookAllMethods(SensorManager::class.java, "unregisterListener", object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val listener = param.args.firstOrNull { it is SensorEventListener } as? SensorEventListener ?: return
                val sensor = param.args.firstOrNull { it is Sensor } as? Sensor
                if (sensor == null || isStepSensor(sensor)) {
                    activeRunnables.remove(listener)?.let { (handler, runnable) ->
                        handler.removeCallbacks(runnable)
                    }
                }
            }
        })
    }
}
