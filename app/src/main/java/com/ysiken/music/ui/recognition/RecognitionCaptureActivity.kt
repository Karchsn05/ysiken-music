package com.ysiken.music.ui.recognition

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.ysiken.music.data.recognition.RecognitionCaptureService
import com.ysiken.music.service.RecognitionBubbleService

/**
 * Kulaklık bağlıyken Instagram/TikTok/Reels gibi harici uygulamalarda veya arama ekranında
 * dahili ses yakalama (AudioPlaybackCapture) ile tanıyabilmek için sistem
 * MediaProjection izin diyaloğunu açan şeffaf yardımcı aktivite.
 * İzin verildiğinde veya reddedildiğinde derhal kapanır (0 ms geçiş).
 */
class RecognitionCaptureActivity : ComponentActivity() {

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val source = intent.getStringExtra(EXTRA_SOURCE) ?: SOURCE_BUBBLE
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            RecognitionCaptureService.startWithProjection(this, result.resultCode, result.data!!)
            if (source == SOURCE_BUBBLE) {
                RecognitionBubbleService.start(this, autoRecognize = true, preferHeadphone = true)
            } else {
                setResult(Activity.RESULT_OK)
                sendBroadcast(Intent(ACTION_HEADPHONE_CAPTURE_READY).setPackage(packageName))
            }
        } else {
            // İzin reddedildiyse veya iptal edildiyse
            setResult(Activity.RESULT_CANCELED)
            if (source == SOURCE_BUBBLE) {
                RecognitionBubbleService.start(this, autoRecognize = false)
            }
        }
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mpm == null) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            overridePendingTransition(0, 0)
            return
        }
        try {
            captureLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (_: Throwable) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            overridePendingTransition(0, 0)
        }
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_SOURCE = "extra_source"
        const val SOURCE_BUBBLE = "bubble"
        const val SOURCE_SEARCH = "search"
        const val ACTION_HEADPHONE_CAPTURE_READY = "com.ysiken.music.action.HEADPHONE_CAPTURE_READY"
    }
}
