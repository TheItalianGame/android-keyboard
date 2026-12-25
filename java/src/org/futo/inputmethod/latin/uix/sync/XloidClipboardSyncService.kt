package org.futo.inputmethod.latin.uix.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.setSetting
import org.futo.inputmethod.latin.uix.settings.SettingsActivity
import java.io.IOException

class XloidClipboardSyncService : Service() {
    private var scope: CoroutineScope? = null

    override fun onCreate() {
        super.onCreate()

        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationId,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NotificationId, buildNotification())
        }

        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = serviceScope
        serviceScope.launch(Dispatchers.IO) {
            try {
                applicationContext.setSetting(XloidClipboardSyncEnabled, true)
            } catch (e: IOException) {
                Log.w(Tag, "Failed to save clipboard sync setting", e)
            }
        }
        XloidClipboardSync.start(this, serviceScope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ActionShare -> intent.data?.let { XloidShareUpload.begin(this, it) }
            ActionCancelShare -> XloidShareUpload.cancel(intent.getIntExtra(ExtraUploadId, 0))
            else -> XloidClipboardSync.recheckScreenshotAccess()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        XloidClipboardSync.stop()
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            ChannelId,
            getString(R.string.clipboard_sync_notification_channel),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setShowBadge(false)
            description = getString(R.string.clipboard_sync_notification_body)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification() =
        NotificationCompat.Builder(this, ChannelId)
            .setSmallIcon(R.drawable.ic_xloidflare_notification)
            .setContentTitle(getString(R.string.clipboard_sync_notification_title))
            .setContentText(getString(R.string.clipboard_sync_notification_body))
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, SettingsActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    companion object {
        private const val Tag = "XloidClipboardSyncSvc"
        private const val ChannelId = "XLOID_CLIPBOARD_SYNC"
        private const val NotificationId = 48123
        private const val ActionShare = "org.futo.inputmethod.latin.xloidflare.SHARE"
        private const val ActionCancelShare = "org.futo.inputmethod.latin.xloidflare.CANCEL_SHARE"
        private const val ExtraUploadId = "upload_id"

        /** Uploads a file. The service gets its own read access, so the caller may close. */
        fun share(context: Context, uri: Uri) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, XloidClipboardSyncService::class.java)
                    .setAction(ActionShare)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }

        internal fun cancelShareIntent(context: Context, uploadId: Int): PendingIntent =
            PendingIntent.getService(
                context,
                uploadId,
                Intent(context, XloidClipboardSyncService::class.java)
                    .setAction(ActionCancelShare)
                    .putExtra(ExtraUploadId, uploadId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        @JvmStatic
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context.applicationContext,
                    Intent(context.applicationContext, XloidClipboardSyncService::class.java)
                )
            } catch (e: Exception) {
                Log.w(Tag, "Failed to start sync service", e)
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            context.applicationContext.stopService(
                Intent(context.applicationContext, XloidClipboardSyncService::class.java)
            )
        }

        @JvmStatic
        fun startIfEnabled(context: Context) {
            // Clipboard sync is a permanent foreground feature in this fork. Keeping
            // this entry point preserves callers while ensuring boot/update restarts it.
            start(context)
        }
    }
}
