package com.miladub.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.miladub.app.service.DubbingService

/**
 * Invisible activity that asks Android for the MediaProjection (screen capture)
 * consent. miladub uses that consent only to capture internal audio; it never
 * creates a VirtualDisplay, so no screen content is recorded.
 */
class CaptureConsentActivity : AppCompatActivity() {

    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            DubbingService.startCapture(this, result.resultCode, data)
        } else {
            Toast.makeText(
                this,
                "Capture permission is required to capture internal audio. Nothing was started.",
                Toast.LENGTH_LONG
            ).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Grant the audio capture permission first.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            Toast.makeText(this, "Screen capture is not available on this phone.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        try {
            launcher.launch(mpm.createScreenCaptureIntent())
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open the capture consent dialog: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
