package com.example.phoneagent

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.KeyguardManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class Routine(val id: Long, val name: String, val task: String, val hour: Int, val minute: Int, val days: Set<Int>, val enabled: Boolean = true)

object RoutineManager {
    private const val CHANNEL = "phone_agent_routines"
    private const val ACTION_PRE = "com.example.phoneagent.ROUTINE_PRE"
    private const val ACTION_RUN = "com.example.phoneagent.ROUTINE_RUN"
    private const val ACTION_CANCEL = "com.example.phoneagent.ROUTINE_CANCEL"
    private const val ACTION_RUN_NOW = "com.example.phoneagent.ROUTINE_RUN_NOW"

    @Synchronized fun all(): List<Routine> = try {
        val arr = JSONArray(Store.getRaw("routines") ?: "[]")
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val ds = o.optJSONArray("days") ?: JSONArray()
            Routine(o.optLong("id"), o.optString("name"), o.optString("task"), o.optInt("hour"), o.optInt("minute"),
                (0 until ds.length()).map { ds.optInt(it) }.filter { it in 1..7 }.toSet(), o.optBoolean("enabled", true))
        }
    } catch (e: Exception) { Diag.log("routine load failed: ${e.javaClass.simpleName}"); emptyList() }

    @Synchronized private fun save(items: List<Routine>) {
        val arr = JSONArray()
        items.forEach { r ->
            val days = JSONArray(); r.days.sorted().forEach(days::put)
            arr.put(JSONObject().put("id", r.id).put("name", r.name).put("task", r.task).put("hour", r.hour).put("minute", r.minute).put("days", days).put("enabled", r.enabled))
        }
        Store.setRaw("routines", arr.toString())
    }

    fun add(name: String, task: String, hour: Int, minute: Int, days: Set<Int>): Routine {
        val item = Routine(System.currentTimeMillis(), name.trim(), task.trim(), hour, minute, days)
        synchronized(this) { save(all() + item) }; schedule(Store.appContext, item); return item
    }
    fun update(item: Routine) { synchronized(this) { save(all().map { if (it.id == item.id) item else it }) }; schedule(Store.appContext, item) }
    fun pause(id: Long, paused: Boolean) { all().firstOrNull { it.id == id }?.let { update(it.copy(enabled = !paused)) } }
    fun delete(id: Long) { cancelAlarms(Store.appContext, id); synchronized(this) { save(all().filterNot { it.id == id }) } }
    fun rescheduleAll(ctx: Context) { all().forEach { schedule(ctx, it) } }

    private fun alarmIntent(ctx: Context, id: Long, due: Long, action: String, code: Int): PendingIntent {
        val i = Intent(ctx, RoutineReceiver::class.java).setAction(action).putExtra("routine_id", id).putExtra("due", due)
        return PendingIntent.getBroadcast(ctx, id.hashCode() * 4 + code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    private fun cancelAlarms(ctx: Context, id: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        listOf(ACTION_PRE to 1, ACTION_RUN to 2).forEach { (action, code) -> alarmIntent(ctx, id, 0L, action, code).also { am.cancel(it); it.cancel() } }
    }
    private fun nextTime(r: Routine, after: Long = System.currentTimeMillis()): Long? {
        val now = Calendar.getInstance().apply { timeInMillis = after }
        for (offset in 0..7) {
            val candidate = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, offset); set(Calendar.HOUR_OF_DAY, r.hour); set(Calendar.MINUTE, r.minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
            val allowed = if (r.days.isEmpty()) offset <= 1 else candidate.get(Calendar.DAY_OF_WEEK) in r.days
            if (allowed && candidate.timeInMillis > after) return candidate.timeInMillis
        }
        return null
    }
    private fun schedule(ctx: Context, r: Routine) {
        cancelAlarms(ctx, r.id); if (!r.enabled) return
        val due = nextTime(r) ?: return
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        wake(am, (due - 60_000L).coerceAtLeast(System.currentTimeMillis() + 1000L), alarmIntent(ctx, r.id, due, ACTION_PRE, 1))
        wake(am, due, alarmIntent(ctx, r.id, due, ACTION_RUN, 2))
        Diag.log("routine scheduled id=${r.id} due=$due")
    }
    private fun wake(am: AlarmManager, at: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }
    private fun channel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Scheduled routines", NotificationManager.IMPORTANCE_HIGH))
    }
    internal fun notification(ctx: Context, r: Routine, due: Long, failure: String? = null) {
        channel(ctx)
        val cancel = PendingIntent.getBroadcast(ctx, r.id.hashCode() * 4 + 3, Intent(ctx, RoutineReceiver::class.java).setAction(ACTION_CANCEL).putExtra("routine_id", r.id).putExtra("due", due), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val runNow = PendingIntent.getBroadcast(ctx, r.id.hashCode() * 4 + 4, Intent(ctx, RoutineReceiver::class.java).setAction(ACTION_RUN_NOW).putExtra("routine_id", r.id).putExtra("due", due), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = failure ?: "Scheduled for ${String.format("%02d:%02d", r.hour, r.minute)}. It will run automatically."
        val b = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (failure == null) "Upcoming: ${r.name}" else if (failure.startsWith("Starting now")) "Running: ${r.name}" else "Routine couldn't run: ${r.name}")
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH)
        if (failure == null) b.addAction(0, "Run now", runNow).addAction(0, "Cancel", cancel)
        try { ctx.getSystemService(NotificationManager::class.java).notify(30_000 + r.id.hashCode().and(0x3fff), b.build()) }
        catch (e: Exception) { Diag.log("routine notification failed: ${e.javaClass.simpleName}") }
    }
    internal fun cancelOccurrence(ctx: Context, id: Long, due: Long) {
        ctx.getSharedPreferences("routine_occurrences", Context.MODE_PRIVATE).edit().putLong("cancel_$id", due).apply()
        ctx.getSystemService(NotificationManager::class.java).cancel(30_000 + id.hashCode().and(0x3fff))
    }
    private fun wasCancelled(ctx: Context, id: Long, due: Long) = ctx.getSharedPreferences("routine_occurrences", Context.MODE_PRIVATE).getLong("cancel_$id", -1L) == due
    internal fun run(ctx: Context, id: Long, due: Long) {
        val r = all().firstOrNull { it.id == id && it.enabled } ?: return
        if (wasCancelled(ctx, id, due)) { scheduleNext(r, due); return }
        val keyguard = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val power = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val failure = when {
            keyguard.isKeyguardLocked || !power.isInteractive -> "Phone is locked or screen is off. Unlock it and run this routine manually."
            !Store.ready() -> "AI model is not configured. Open Phone Agent settings."
            AgentService.instance == null || !AgentService.isAccessibilityEnabled(ctx) -> "Accessibility is unavailable. Enable Phone Agent in Android settings."
            Agent.running.value -> "Another task is already running. This routine was skipped."
            else -> null
        }
        if (failure != null) notification(ctx, r, due, failure) else { notification(ctx, r, due, "Starting now: ${r.task.take(100)}"); Agent.start(r.task) }
        scheduleNext(r, due)
    }
    private fun scheduleNext(r: Routine, after: Long) {
        if (r.days.isEmpty()) { update(r.copy(enabled = false)); return }
        val next = nextTime(r, after + 1000L) ?: return
        val ctx = Store.appContext; val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        wake(am, (next - 60_000L).coerceAtLeast(System.currentTimeMillis()+1000L), alarmIntent(ctx, r.id, next, ACTION_PRE, 1))
        wake(am, next, alarmIntent(ctx, r.id, next, ACTION_RUN, 2))
    }
    internal fun handle(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra("routine_id", -1L); val due = intent.getLongExtra("due", 0L)
        val r = all().firstOrNull { it.id == id } ?: return
        when (intent.action) {
            ACTION_PRE -> if (r.enabled && !wasCancelled(ctx, id, due)) notification(ctx, r, due)
            ACTION_RUN -> run(ctx, id, due)
            ACTION_RUN_NOW -> { cancelOccurrence(ctx, id, due); runNow(ctx, r) }
            ACTION_CANCEL -> cancelOccurrence(ctx, id, due)
        }
    }
    private fun runNow(ctx: Context, r: Routine) {
        val keyguard = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val failure = when {
            keyguard.isKeyguardLocked -> "Phone is locked. Unlock it before running this routine."
            AgentService.instance == null -> "Phone Agent accessibility service is unavailable."
            !Store.ready() -> "AI model is not configured."
            Agent.running.value -> "Another task is already running."
            else -> null
        }
        if (failure != null) notification(ctx, r, System.currentTimeMillis(), failure) else Agent.start(r.task)
    }
}
class RoutineReceiver : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { RoutineManager.handle(context, intent) } }
class RoutineBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        RoutineManager.rescheduleAll(app)
        AgentKeepAliveService.start(app)
    }
}
