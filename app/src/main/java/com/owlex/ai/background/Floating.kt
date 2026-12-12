package com.owlex.ai.background

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.owlex.ai.AppLog
import com.owlex.ai.BubbleActivity
import com.owlex.ai.MainActivity
import com.owlex.ai.R

/**
 * Owly keeps working with the app in the background (a foreground service, until the app is
 * swiped away from the recent apps), and shows itself as a floating bubble over other apps,
 * like Messenger's chat heads (Android's bubbles): a tap opens the conversation in a window
 * floating over what the user was doing.
 */
object Floating {
    private const val TAG = "Floating"
    private const val CHANNEL_RUNNING = "running"
    private const val CHANNEL_BUBBLE = "bubble"
    private const val SHORTCUT = "owly"
    const val RUNNING_ID = 41
    private const val BUBBLE_ID = 42

    /** The conversation the bubble opens: the one last shown in the app ("c:<id>" or "p:<id>"). */
    @Volatile var lastTarget: String? = null

    private fun prefs(context: Context) = context.getSharedPreferences("floating", Context.MODE_PRIVATE)

    /** The user's choice in Settings: a bubble when leaving the app (on by default). */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean("bubble", true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("bubble", on).apply()
        if (!on) hideBubble(context)
    }

    /** Can this app's notifications bubble? The user decides it in the system's settings. */
    fun bubblesAllowed(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> nm.bubblePreference != NotificationManager.BUBBLE_PREFERENCE_NONE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> @Suppress("DEPRECATION") nm.areBubblesAllowed()
            else -> false
        }
    }

    /** The system's page where bubbles are allowed for this app. */
    fun bubbleSettings(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        else Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RUNNING, "Owly in the background", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while Owly keeps replies, commands and connectors running"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BUBBLE, "Floating Owly", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Owly floating over other apps, like a chat head"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setAllowBubbles(true)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    /** Starts the service that keeps Owly working: called while the app is on screen. */
    fun start(context: Context) {
        channels(context)
        runCatching { ContextCompat.startForegroundService(context, Intent(context, OwlyService::class.java)) }
            .onFailure { AppLog.w(TAG, "Could not start the background service: ${it.message}") }
    }

    fun runningNotification(context: Context) = NotificationCompat.Builder(context, CHANNEL_RUNNING)
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentTitle("Owly is running")
        .setContentText("Replies, commands and connectors go on in the background")
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setContentIntent(
            PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .build()

    /** Owly floats over the other apps: called when the user leaves the app. */
    fun showBubble(context: Context) {
        if (!enabled(context)) return
        // The chat head, like Messenger's, when Android lets Owly draw over other apps;
        // otherwise Android's own bubble (which some phones do not show).
        if (ChatHead.allowed(context)) { ChatHead.show(context); return }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !canNotify(context)) {
            AppLog.i(TAG, "No floating Owly: no overlay permission${if (!canNotify(context)) " and no notifications" else ""}")
            return
        }
        runCatching {
            channels(context)
            val icon = IconCompat.createWithResource(context, R.mipmap.ic_launcher)
            val owly = Person.Builder().setName("Owly").setIcon(icon).setBot(true).setKey(SHORTCUT).setImportant(true).build()
            val open = Intent(context, BubbleActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .putExtra(MainActivity.EXTRA_TARGET, lastTarget)
            // Shortcut a bubble needs: a long-lived conversation.
            ShortcutManagerCompat.pushDynamicShortcut(
                context,
                ShortcutInfoCompat.Builder(context, SHORTCUT)
                    .setShortLabel("Owly")
                    .setLongLived(true)
                    .setIcon(icon)
                    .setPerson(owly)
                    .setLocusId(LocusIdCompat(SHORTCUT))
                    .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
                    .build()
            )
            val bubbleIntent = PendingIntent.getActivity(
                context, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            )
            val bubble = NotificationCompat.BubbleMetadata.Builder(bubbleIntent, icon)
                .setDesiredHeight(640)
                .setSuppressNotification(true)
                .build()
            val me = Person.Builder().setName("You").build()
            val n = NotificationCompat.Builder(context, CHANNEL_BUBBLE)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Owly")
                .setContentText("Tap to talk with Owly")
                .setShortcutId(SHORTCUT)
                .setLocusId(LocusIdCompat(SHORTCUT))
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setStyle(NotificationCompat.MessagingStyle(me).addMessage("Tap to talk with Owly", System.currentTimeMillis(), owly))
                .setBubbleMetadata(bubble)
                .setContentIntent(bubbleIntent)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .build()
            @Suppress("MissingPermission")
            NotificationManagerCompat.from(context).notify(BUBBLE_ID, n)
            AppLog.i(TAG, "Bubble shown${if (!bubblesAllowed(context)) " (bubbles are not allowed for this app)" else ""}")
        }.onFailure { AppLog.w(TAG, "No bubble: ${it.message}") }
    }

    fun hideBubble(context: Context) {
        ChatHead.hide(context)
        NotificationManagerCompat.from(context).cancel(BUBBLE_ID)
    }
}

/** Keeps the app's process, and so Owly's work, alive in the background until the app is closed. */
class OwlyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching {
            ServiceCompat.startForeground(
                this, Floating.RUNNING_ID, Floating.runningNotification(this),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            )
        }.onFailure { AppLog.w("Floating", "Could not run in the foreground: ${it.message}"); stopSelf() }
        return START_NOT_STICKY
    }

    /** Swiped away from the recent apps: closed for good, so everything stops. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        AppLog.i("Floating", "App closed: stopping")
        Floating.hideBubble(this)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }
}
