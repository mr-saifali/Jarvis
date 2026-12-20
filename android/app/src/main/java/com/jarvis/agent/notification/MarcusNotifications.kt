package com.jarvis.agent.notification

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.jarvis.agent.MainActivity
import com.jarvis.agent.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Branded rich push notifications (heads-up + shade): app icon tile, gold
 * eyebrow header, bold title, up to two action chips — the pattern users
 * know from delivery apps. The card has its own dark background so it reads
 * the same in light and dark system themes. Standard title/text/small-icon
 * are still set for TalkBack, wearables and lock-screen fallbacks.
 */
object MarcusNotifications {

    val ACCENT: Int = 0xFFE0B13C.toInt()

    data class RichAction(val label: String, val intent: PendingIntent, val primary: Boolean = false)

    @Volatile
    private var cachedIcon: Bitmap? = null

    fun appIconBitmap(context: Context): Bitmap {
        cachedIcon?.let { return it }
        val size = 192
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val drawable = context.packageManager.getApplicationIcon(context.packageName)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        cachedIcon = bitmap
        return bitmap
    }

    fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, 77, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun richBuilder(
        context: Context,
        channelId: String,
        header: String,
        title: String,
        body: String = "",
        actions: List<RichAction> = emptyList(),
        contentIntent: PendingIntent? = null
    ): NotificationCompat.Builder {
        val views = RemoteViews(context.packageName, R.layout.notification_rich)
        views.setImageViewBitmap(R.id.notif_icon, appIconBitmap(context))
        views.setTextViewText(R.id.notif_header, header.uppercase(Locale.ROOT))
        views.setTextViewText(
            R.id.notif_time,
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        )
        views.setTextViewText(R.id.notif_title, title)
        if (body.isBlank()) {
            views.setViewVisibility(R.id.notif_body, View.GONE)
        } else {
            views.setTextViewText(R.id.notif_body, body)
        }
        if (actions.isEmpty()) {
            views.setViewVisibility(R.id.notif_actions, View.GONE)
        } else {
            bindAction(views, R.id.notif_action1, actions[0])
            if (actions.size > 1) {
                bindAction(views, R.id.notif_action2, actions[1])
            } else {
                views.setViewVisibility(R.id.notif_action2, View.GONE)
            }
        }
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_marcus)
            .setLargeIcon(appIconBitmap(context))
            .setColor(ACCENT)
            .setCustomContentView(views)
            .setCustomHeadsUpContentView(views)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setContentTitle(title)
            .setContentText(body.ifBlank { title })
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
        contentIntent?.let { builder.setContentIntent(it) }
        return builder
    }

    private fun bindAction(views: RemoteViews, viewId: Int, action: RichAction) {
        views.setTextViewText(viewId, action.label)
        views.setOnClickPendingIntent(viewId, action.intent)
        if (action.primary) {
            views.setInt(viewId, "setBackgroundResource", R.drawable.bg_chip_primary)
            views.setTextColor(viewId, 0xFF15171C.toInt())
        } else {
            views.setInt(viewId, "setBackgroundResource", R.drawable.bg_chip_secondary)
            views.setTextColor(viewId, 0xFFFFFFFF.toInt())
        }
    }
}
