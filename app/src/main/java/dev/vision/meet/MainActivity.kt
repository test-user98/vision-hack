package dev.vision.meet

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vision.meet.storage.RoomStore
import dev.vision.meet.ui.MinutesApp

class MinutesApplication : Application() {
    // Deliberately lazy. The native inference process must never run recovery or open Room.
    internal val controller by lazy { Controller(this, RoomStore(this)) }
}

class MainActivity : ComponentActivity() {
    private val controller get() = (application as MinutesApplication).controller
    private var requestedTitle: String? = null

    private val microphone = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (allowed(Manifest.permission.RECORD_AUDIO)) controller.record(requestedTitle)
        else controller.notice("Allow microphone access in Settings to record a meeting.")
        requestedTitle = null
    }
    private val calendarAccess = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { accepted ->
        if (accepted) controller.calendar()
        else controller.notice("Calendar access is optional. You can still record a meeting.")
    }

    private fun allowed(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedTitle = savedInstanceState?.getString("title")
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        val events = object : Actions by controller {
            override fun record(title: String?) {
                val permissions = buildList {
                    if (!allowed(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33 && !allowed(Manifest.permission.POST_NOTIFICATIONS)) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                if (permissions.isEmpty()) controller.record(title)
                else {
                    requestedTitle = title
                    microphone.launch(permissions.toTypedArray())
                }
            }

            override fun calendar() {
                if (allowed(Manifest.permission.READ_CALENDAR)) controller.calendar()
                else calendarAccess.launch(Manifest.permission.READ_CALENDAR)
            }
        }
        setContent {
            val state by controller.state.collectAsStateWithLifecycle()
            BackHandler(enabled = state.current != null) {
                when (state.current?.meeting?.stage) {
                    Stage.RECORDING, Stage.PROCESSING -> moveTaskToBack(true)
                    else -> events.home()
                }
            }
            MinutesApp(state, events)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("title", requestedTitle)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        controller.calendar()
    }

    override fun onStop() {
        controller.stopPlayback()
        super.onStop()
    }
}
