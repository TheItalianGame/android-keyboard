package org.futo.inputmethod.latin.uix.sync

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Receives a shared file, hands it to the sync service and closes. Nothing may run here: this
 * window is invisible, so while it is open the phone looks frozen.
 */
class XloidShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // A restored screen would upload the same file a second time.
        if (savedInstanceState == null) {
            val uri = firstSharedUri(intent)
            if (uri == null) {
                toast("No file to share")
            } else {
                try {
                    XloidClipboardSyncService.share(this, uri)
                    toast("Uploading…")
                } catch (e: RuntimeException) {
                    toast("Share failed: ${e.message ?: "unknown error"}")
                }
                if (requestNotifications()) return
            }
        }
        finish()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_DENIED) {
            toast("Allow notifications to see upload progress")
        }
        finish()
    }

    /** Progress is shown in a notification, which Android 13 and later must allow first. */
    private fun requestNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return false
        requestPermissions(arrayOf(permission), 1)
        return true
    }

    @Suppress("DEPRECATION")
    private fun firstSharedUri(intent: Intent): Uri? = when (intent.action) {
        Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        Intent.ACTION_SEND_MULTIPLE ->
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.firstOrNull()
        else -> null
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
