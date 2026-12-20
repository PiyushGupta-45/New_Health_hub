package com.example.health

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StepCounterService : Service(), SensorEventListener {
    private val TAG = "StepCounterService"
    private var sensorManager: SensorManager? = null
    private var stepCounterSensor: Sensor? = null
    private var stepDetectorSensor: Sensor? = null
    private var isRegistered = false
    private var shouldRestartOnDestroy = true

    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        stepDetectorSensor =
            if (stepCounterSensor == null) {
                sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
            } else {
                null
            }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shouldRestartOnDestroy = false
                stopForeground(true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                try {
                    startAsForeground()
                } catch (e: SecurityException) {
                    Log.w(TAG, "FGS start blocked: ${e.message}")
                    stopSelf()
                    return START_NOT_STICKY
                }
                registerSensorIfNeeded()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterSensor()
        if (shouldRestartOnDestroy) {
            restartServiceNow()
            scheduleServiceRestart()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        restartServiceNow()
        scheduleServiceRestart()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onSensorChanged(event: SensorEvent?) {
        when (event?.sensor?.type) {
            Sensor.TYPE_STEP_COUNTER -> {
                val newCount = event.values[0].toInt()
                if (newCount >= 0) {
                    val today = todayKey()
                    val previousDate = prefs.getString(PREF_DAY_START_DATE, null)
                    val previous = prefs.getInt(PREF_LAST_STEP_COUNT, newCount)
                    val saved = prefs.getInt(PREF_TODAY_STEPS, 0)
                    val editor = prefs.edit()
                    if (previousDate != null && previousDate != today) {
                        editor.putInt("daily_$previousDate", saved)
                    }
                    // A reboot resets the cumulative sensor, not the day's saved total.
                    val delta = if (newCount < previous) newCount else newCount - previous
                    val todaySteps = if (previousDate == today) {
                        maxOf(saved + delta, prefs.getInt("recorded_$today", 0))
                    } else {
                        prefs.getInt("recorded_$today", 0)
                    }
                    editor
                        .putInt(PREF_LAST_STEP_COUNT, newCount)
                        .putString(PREF_DAY_START_DATE, today)
                        .putInt(PREF_TODAY_STEPS, todaySteps)
                        .apply()
                }
            }
            Sensor.TYPE_STEP_DETECTOR -> {
                // Use the detector only as a fallback on devices that do not
                // expose the cumulative hardware step counter.
                if (stepCounterSensor == null) {
                    incrementTodaySteps(this)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    private fun registerSensorIfNeeded() {
        if ((stepCounterSensor == null && stepDetectorSensor == null) || isRegistered) return
        if (stepCounterSensor != null) {
            sensorManager?.registerListener(
                this,
                stepCounterSensor,
                SensorManager.SENSOR_DELAY_NORMAL
            )
        }
        if (stepDetectorSensor != null) {
            sensorManager?.registerListener(
                this,
                stepDetectorSensor,
                SensorManager.SENSOR_DELAY_UI
            )
        }
        isRegistered = true
    }

    private fun unregisterSensor() {
        if (!isRegistered) return
        sensorManager?.unregisterListener(this)
        isRegistered = false
    }

    private fun startAsForeground() {
        val channelId = ensureNotificationChannel()
        val notification = buildNotification(channelId)
        startForeground(NOTIFICATION_ID, notification)
    }

    private fun scheduleServiceRestart() {
        try {
            val restartIntent = Intent(this, StepBootReceiver::class.java).apply {
                action = ACTION_RESTART_SERVICE
            }
            val flags =
                PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        PendingIntent.FLAG_IMMUTABLE
                    } else {
                        0
                    }
            val pendingIntent = PendingIntent.getBroadcast(
                this,
                RESTART_REQUEST_CODE,
                restartIntent,
                flags
            )

            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val triggerAt = SystemClock.elapsedRealtime() + 750L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            } else {
                alarmManager.setExact(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule restart after task removal: ${e.message}")
        }
    }

    private fun restartServiceNow() {
        try {
            val restartIntent = Intent(applicationContext, StepCounterService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                applicationContext.startForegroundService(restartIntent)
            } else {
                applicationContext.startService(restartIntent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Immediate restart after task removal failed: ${e.message}")
        }
    }

    private fun buildNotification(channelId: String): Notification {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = if (intent != null) {
            PendingIntent.getActivity(
                this,
                0,
                intent,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
            )
        } else {
            null
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            Notification.Builder(this)
        }

        builder
            .setContentTitle("HealthHub is tracking steps")
            .setContentText("Step counting is active in the background")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)

        if (pendingIntent != null) {
            builder.setContentIntent(pendingIntent)
        }

        return builder.build()
    }

    private fun ensureNotificationChannel(): String {
        val channelId = NOTIFICATION_CHANNEL_ID
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(channelId)
            if (existing == null) {
                val channel = NotificationChannel(
                    channelId,
                    "Step Tracking",
                    NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(channel)
            }
        }
        return channelId
    }

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "step_counter_channel"
        private const val NOTIFICATION_ID = 10101
        private const val RESTART_REQUEST_CODE = 10102
        private const val PREFS_NAME = "step_counter_prefs"
        private const val PREF_LAST_STEP_COUNT = "last_step_count"
        private const val PREF_DAY_START_DATE = "day_start_date"
        private const val PREF_TODAY_STEPS = "today_steps"

        const val ACTION_START = "com.example.health.action.START_STEP_SERVICE"
        const val ACTION_STOP = "com.example.health.action.STOP_STEP_SERVICE"
        const val ACTION_RESTART_SERVICE = "com.example.health.action.RESTART_STEP_SERVICE"

        fun readLastStepCount(context: Context): Int {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getInt(PREF_LAST_STEP_COUNT, 0)
        }

        fun readTodaySteps(context: Context): Int {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val today = todayKey()
            return maxOf(readDay(context, today), prefs.getInt("recorded_$today", 0))
        }

        fun readDay(context: Context, day: String): Int {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val key = if (prefs.getString(PREF_DAY_START_DATE, null) == day) PREF_TODAY_STEPS else "daily_$day"
            return prefs.getInt(key, 0)
        }

        fun incrementTodaySteps(context: Context): Int {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val today = todayKey()
            val storedDate = prefs.getString(PREF_DAY_START_DATE, null)
            val currentTodaySteps =
                if (storedDate == today) {
                    prefs.getInt(PREF_TODAY_STEPS, 0).coerceAtLeast(0)
                } else {
                    0
                }

            val nextTodaySteps = currentTodaySteps + 1
            val editor = prefs.edit()
            if (storedDate != null && storedDate != today) {
                editor.putInt("daily_$storedDate", prefs.getInt(PREF_TODAY_STEPS, 0))
            }
            editor
                .putString(PREF_DAY_START_DATE, today)
                .putInt(PREF_TODAY_STEPS, nextTodaySteps)
                .apply()
            return nextTodaySteps
        }

        private fun todayKey(): String {
            val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            return formatter.format(Date())
        }
    }
}
