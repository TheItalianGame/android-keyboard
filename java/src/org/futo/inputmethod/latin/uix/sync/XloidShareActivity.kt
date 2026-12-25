package org.futo.inputmethod.latin.uix.sync

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Small dialog that shows an upload's progress. Closing it does not stop the upload. */
class XloidShareActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var upload: XloidShareUpload? = null

    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uri = firstSharedUri(intent)
        // A restored screen would upload the same file a second time.
        if (uri == null || savedInstanceState != null) {
            if (uri == null) toast("No file to share")
            finish()
            return
        }

        setFinishOnTouchOutside(true)
        setContentView(buildLayout())
        requestNotifications()

        scope.launch {
            val started = try {
                withContext(Dispatchers.IO) { XloidShareUpload.begin(this@XloidShareActivity, uri) }
            } catch (e: Exception) {
                toast("Share failed: ${e.message ?: "unknown error"}")
                finish()
                return@launch
            }
            upload = started
            title.text = started.fileName
            started.state.collect { show(it) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(state: XloidShareUpload.State) {
        if (state !is XloidShareUpload.State.Running) {
            // The upload reports its own result, also when this screen is already gone.
            finish()
            return
        }
        progress.isIndeterminate = state.finishing || state.total == null
        progress.progress = XloidShareUpload.percent(state.sent, state.total)
        status.text = XloidShareUpload.progressText(state.sent, state.total, state.finishing)
    }

    private fun buildLayout(): LinearLayout {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val wide = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        title = TextView(this).apply {
            text = "Preparing…"
            textSize = 18f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        status = TextView(this).apply { text = "Preparing…" }

        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(textButton("Cancel") {
                upload?.cancel()
                finish()
            })
            addView(textButton("Hide") { finish() })
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
            minimumWidth = (resources.displayMetrics.widthPixels * 0.8f).toInt()
            addView(title, LinearLayout.LayoutParams(wide, wrap))
            addView(progress, LinearLayout.LayoutParams(wide, wrap).apply { topMargin = pad / 2 })
            addView(status, LinearLayout.LayoutParams(wide, wrap))
            addView(buttons, LinearLayout.LayoutParams(wide, wrap).apply { topMargin = pad / 2 })
        }
    }

    private fun textButton(label: String, onClick: () -> Unit) =
        Button(this, null, android.R.attr.buttonBarButtonStyle).apply {
            text = label
            setOnClickListener { onClick() }
        }

    /** Without this, a hidden upload has no visible progress on Android 13 and later. */
    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(permission), 1)
        }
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
