package com.example.health

import android.content.Context
import android.util.Log
import com.google.android.gms.fitness.FitnessLocal
import com.google.android.gms.fitness.data.LocalDataType
import com.google.android.gms.fitness.data.LocalField
import com.google.android.gms.fitness.request.LocalDataReadRequest
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

object StepHistory {
    fun refresh(context: Context, done: (Map<String, Int>) -> Unit) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val prefs = context.getSharedPreferences("step_counter_prefs", Context.MODE_PRIVATE)
        val days = (0L..9L).map { today.minusDays(it) }
        val cutoff = days.last().toString()
        val cleanup = prefs.edit()
        for (key in prefs.all.keys) {
            if ((key.startsWith("daily_") || key.startsWith("recorded_")) &&
                key.substringAfter('_') < cutoff) cleanup.remove(key)
        }
        cleanup.apply()
        fun finish() {
            val totals = days.associate { date ->
                val key = date.toString()
                key to maxOf(StepCounterService.readDay(context, key), prefs.getInt("recorded_$key", 0))
            }
            done(totals.filterValues { it > 0 })
        }

        try {
            val client = FitnessLocal.getLocalRecordingClient(context)
            val type = LocalDataType.TYPE_STEP_COUNT_DELTA
            client.subscribe(type).addOnFailureListener { Log.w("StepHistory", "Subscription failed", it) }
            val request = LocalDataReadRequest.Builder()
                .aggregate(type)
                .bucketByTime(1, TimeUnit.DAYS)
                .setTimeRange(days.last().atStartOfDay(zone).toInstant().toEpochMilli(),
                    System.currentTimeMillis(), TimeUnit.MILLISECONDS)
                .build()
            client.readData(request).addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val editor = prefs.edit()
                    val totals = mutableMapOf<String, Int>()
                    for (bucket in task.result.buckets) {
                        for (set in bucket.dataSets) {
                            for (point in set.dataPoints) {
                                val time = point.getStartTime(TimeUnit.MILLISECONDS)
                                val date = java.time.Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toString()
                                totals[date] = (totals[date] ?: 0) + point.getValue(LocalField.FIELD_STEPS).asInt()
                            }
                        }
                    }
                    for ((day, count) in totals) {
                        val key = "recorded_$day"
                        editor.putInt(key, maxOf(count, prefs.getInt(key, 0)))
                    }
                    editor.apply()
                } else {
                    Log.w("StepHistory", "Using sensor history", task.exception)
                }
                finish()
            }
        } catch (e: RuntimeException) {
            Log.w("StepHistory", "Recording unavailable", e)
            finish()
        }
    }
}
