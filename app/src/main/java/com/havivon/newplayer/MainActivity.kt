package com.havivon.newplayer

import android.Manifest
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone && !it.isCancelled }
            ?.let { runCatching { it.get() }.getOrNull() }

    /** Files that arrived before the connection to the player was ready. */
    private var pendingUris: List<Uri>? = null

    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var elapsed: TextView
    private lateinit var total: TextView
    private lateinit var times: View
    private lateinit var progress: LinearProgressIndicator
    private lateinit var trackNumber: TextView
    private lateinit var playPause: MaterialButton
    private lateinit var previous: MaterialButton
    private lateinit var next: MaterialButton
    private lateinit var header: View
    private lateinit var videoCard: View
    private lateinit var video: PlayerView
    private lateinit var mainView: View
    private lateinit var fullscreen: View
    private lateinit var fullscreenVideo: PlayerView
    private lateinit var fullscreenControls: View
    private lateinit var fullscreenTitle: TextView
    private lateinit var fullscreenElapsed: TextView
    private lateinit var fullscreenTotal: TextView
    private lateinit var fullscreenProgress: LinearProgressIndicator
    private lateinit var fullscreenPlayPause: MaterialButton

    private var isFullscreen = false
    private var controlsShown = false
    private val hideControlsLater = Runnable { hideControls() }

    /** The video view showing the picture right now: the small one or the full screen one. */
    private val activeVideo: PlayerView
        get() = if (isFullscreen) fullscreenVideo else video

    private val exitFullscreenOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = exitFullscreen()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val clock = object : Runnable {
        override fun run() {
            updateTime()
            handler.postDelayed(this, 500)
        }
    }

    private val pickAudio =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                uris.forEach(::keepAccess)
                playFiles(uris)
            }
        }

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = updateUi()

        // Full screen: the controls come back on pause and stay; on play they fade after 3 s.
        // Follows play/pause only, so a short buffering pause does not pop the controls up.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!isFullscreen) return
            if (playWhenReady) scheduleHideControls() else showControls()
        }

        override fun onPlayerError(error: PlaybackException) {
            Toast.makeText(this@MainActivity, R.string.cannot_play, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        title = findViewById(R.id.title)
        status = findViewById(R.id.status)
        elapsed = findViewById(R.id.elapsed)
        total = findViewById(R.id.total)
        times = findViewById(R.id.times)
        progress = findViewById(R.id.progress)
        trackNumber = findViewById(R.id.track_number)
        playPause = findViewById(R.id.play_pause)
        previous = findViewById(R.id.previous)
        next = findViewById(R.id.next)
        header = findViewById(R.id.header)
        videoCard = findViewById(R.id.video_card)
        video = findViewById(R.id.video)
        mainView = findViewById(R.id.main)
        fullscreen = findViewById(R.id.fullscreen)
        fullscreenVideo = findViewById(R.id.fullscreen_video)
        fullscreenControls = findViewById(R.id.fullscreen_controls)
        fullscreenTitle = findViewById(R.id.fullscreen_title)
        fullscreenElapsed = findViewById(R.id.fullscreen_elapsed)
        fullscreenTotal = findViewById(R.id.fullscreen_total)
        fullscreenProgress = findViewById(R.id.fullscreen_progress)
        fullscreenPlayPause = findViewById(R.id.fullscreen_play_pause)

        // A single tap anywhere that is not a button pauses playback.
        findViewById<View>(R.id.root).setOnClickListener { view ->
            val c = controller ?: return@setOnClickListener
            if (c.isPlaying) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                c.pause()
            }
        }

        findViewById<View>(R.id.open).setOnClickListener { openPicker() }
        findViewById<View>(R.id.rewind_10).setOnClickListener { controller?.seekByMs(-10_000) }
        findViewById<View>(R.id.rewind_5).setOnClickListener { controller?.seekByMs(-5_000) }
        findViewById<View>(R.id.forward_10).setOnClickListener { controller?.seekByMs(10_000) }
        findViewById<View>(R.id.forward_5).setOnClickListener { controller?.seekByMs(5_000) }
        playPause.setOnClickListener { togglePlayPause() }
        setUpVideoGestures(video)
        setUpVideoGestures(fullscreenVideo)
        onBackPressedDispatcher.addCallback(this, exitFullscreenOnBack)
        findViewById<View>(R.id.fullscreen_exit).setOnClickListener { exitFullscreen() }
        findViewById<View>(R.id.fullscreen_rewind_10).setOnClickListener { controller?.seekByMs(-10_000) }
        findViewById<View>(R.id.fullscreen_rewind_5).setOnClickListener { controller?.seekByMs(-5_000) }
        findViewById<View>(R.id.fullscreen_forward_5).setOnClickListener { controller?.seekByMs(5_000) }
        findViewById<View>(R.id.fullscreen_forward_10).setOnClickListener { controller?.seekByMs(10_000) }
        fullscreenPlayPause.setOnClickListener { togglePlayPause() }
        // Keep the controls clear of a camera cutout when the phone is sideways.
        ViewCompat.setOnApplyWindowInsetsListener(fullscreenControls) { v, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(cutout.left, cutout.top, cutout.right, cutout.bottom)
            insets
        }
        previous.setOnClickListener { controller?.seekToPreviousMediaItem() }
        next.setOnClickListener { controller?.seekToNextMediaItem() }

        if (savedInstanceState == null) handleViewIntent(intent)
        askForNotificationPermission()
        updateUi()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({ onControllerReady() }, ContextCompat.getMainExecutor(this))
        handler.post(clock)
    }

    override fun onStop() {
        handler.removeCallbacks(clock)
        handler.removeCallbacks(hideControlsLater)
        video.player = null
        fullscreenVideo.player = null
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    private fun onControllerReady() {
        val c = controller ?: return
        c.addListener(playerListener)
        activeVideo.player = c
        if (isFullscreen) {
            setSystemBarsHidden(true)
            showControls()
        }
        pendingUris?.let {
            pendingUris = null
            playFiles(it)
        }
        updateUi()
    }

    /**
     * On the small video one tap plays or pauses; full screen it shows or hides the controls.
     * A double tap switches full screen on or off.
     */
    private fun setUpVideoGestures(view: PlayerView) {
        val gestures = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    when {
                        !isFullscreen -> view.performClick()
                        controlsShown -> hideControls()
                        else -> showControls()
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (isFullscreen) exitFullscreen() else enterFullscreen()
                    return true
                }
            },
        )
        view.setOnClickListener { togglePlayPause() } // also reached by accessibility services
        view.setOnTouchListener { _, event -> gestures.onTouchEvent(event) }
    }

    /** Fills the screen with the video: sideways for a wide video, upright for a tall one. */
    private fun enterFullscreen() {
        val c = controller ?: return
        if (isFullscreen) return
        video.player = null
        isFullscreen = true
        fullscreen.visibility = View.VISIBLE
        mainView.visibility = View.GONE
        fullscreenVideo.player = c
        updateUi()
        showControls()

        val size = c.videoSize
        val tall = size.width > 0 && size.height > size.width * size.pixelWidthHeightRatio
        requestedOrientation = if (tall) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        setSystemBarsHidden(true)
        exitFullscreenOnBack.isEnabled = true
    }

    private fun exitFullscreen() {
        if (!isFullscreen) return
        fullscreenVideo.player = null
        isFullscreen = false
        handler.removeCallbacks(hideControlsLater)
        fullscreen.visibility = View.GONE
        mainView.visibility = View.VISIBLE
        video.player = controller

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        setSystemBarsHidden(false)
        exitFullscreenOnBack.isEnabled = false
    }

    /** Fades the full screen controls in, and schedules them to fade out again. */
    private fun showControls() {
        controlsShown = true
        fullscreenControls.animate().cancel()
        if (fullscreenControls.visibility != View.VISIBLE) {
            fullscreenControls.alpha = 0f
            fullscreenControls.visibility = View.VISIBLE
        }
        fullscreenControls.animate().alpha(1f).setDuration(200).start()
        scheduleHideControls()
    }

    /** A slow, gentle fade out. */
    private fun hideControls() {
        controlsShown = false
        handler.removeCallbacks(hideControlsLater)
        fullscreenControls.animate().cancel()
        fullscreenControls.animate()
            .alpha(0f)
            .setDuration(600)
            .withEndAction { if (!controlsShown) fullscreenControls.visibility = View.GONE }
            .start()
    }

    /** Hides the controls after 3 seconds without a touch; while paused they stay. */
    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsLater)
        if (isFullscreen && controlsShown && controller?.playWhenReady == true) {
            handler.postDelayed(hideControlsLater, CONTROLS_TIMEOUT_MS)
        }
    }

    /** Any touch while the controls are showing restarts their 3 seconds. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isFullscreen && controlsShown && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            scheduleHideControls()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun setSystemBarsHidden(hidden: Boolean) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        if (hidden) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** Handles "Open with" from a file manager or another app. */
    private fun handleViewIntent(intent: Intent?) {
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        keepAccess(uri)
        playFiles(listOf(uri))
    }

    /** The file picker cannot open over the lock screen, so unlock first when needed. */
    private fun openPicker() {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = launchPicker()
                },
            )
        } else {
            launchPicker()
        }
    }

    private fun launchPicker() {
        pickAudio.launch(
            arrayOf(
                "audio/*",
                "video/*",
                "application/ogg",
                "application/x-flac",
                "application/x-matroska",
            ),
        )
    }

    private fun playFiles(uris: List<Uri>) {
        val c = controller
        if (c == null) {
            pendingUris = uris
            return
        }
        c.setMediaItems(uris.map { audioItem(this, it) })
        c.prepare()
        c.play()
    }

    private fun togglePlayPause() {
        val c = controller ?: return
        when {
            c.mediaItemCount == 0 -> openPicker()
            showsPause(c) -> c.pause()
            else -> {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
                c.play()
            }
        }
    }

    /** Keeps permission to read the file so it can be resumed after the app restarts. */
    private fun keepAccess(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun askForNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun showsPause(c: Player) =
        c.playWhenReady && c.playbackState != Player.STATE_ENDED && c.playbackState != Player.STATE_IDLE

    private fun updateUi() {
        val c = controller
        val hasMedia = c != null && c.mediaItemCount > 0

        title.text = c?.mediaMetadata?.title?.takeIf { hasMedia } ?: getString(R.string.no_file)
        status.text = when {
            c == null || !hasMedia -> ""
            showsPause(c) -> getString(R.string.status_playing)
            c.playbackState == Player.STATE_ENDED -> getString(R.string.status_ended)
            else -> getString(R.string.status_paused)
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        progress.visibility = if (hasMedia) View.VISIBLE else View.GONE
        times.visibility = if (hasMedia) View.VISIBLE else View.GONE

        val pausable = c != null && showsPause(c)
        for (button in listOf(playPause, fullscreenPlayPause)) {
            button.setIconResource(
                if (pausable) {
                    androidx.media3.session.R.drawable.media3_icon_pause
                } else {
                    androidx.media3.session.R.drawable.media3_icon_play
                },
            )
            button.contentDescription = getString(if (pausable) R.string.pause else R.string.play)
        }
        fullscreenTitle.text = title.text

        // Show the picture for video files; audio keeps the full layout with the header.
        val hasVideo = hasMedia && c!!.currentTracks.containsType(C.TRACK_TYPE_VIDEO)
        videoCard.visibility = if (hasVideo) View.VISIBLE else View.GONE
        header.visibility = if (hasVideo) View.GONE else View.VISIBLE
        if (!hasVideo) exitFullscreen()
        if (hasVideo && c!!.isPlaying) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        val count = c?.mediaItemCount ?: 0
        trackNumber.text = when {
            count > 1 -> getString(R.string.track_of, c!!.currentMediaItemIndex + 1, count)
            count == 0 -> getString(R.string.no_file_hint)
            else -> ""
        }
        trackNumber.visibility = if (trackNumber.text.isEmpty()) View.GONE else View.VISIBLE
        previous.isEnabled = c?.hasPreviousMediaItem() == true
        next.isEnabled = c?.hasNextMediaItem() == true
        updateTime()
    }

    private fun updateTime() {
        val c = controller
        var elapsedText = ""
        var totalText = ""
        var progressValue = 0
        if (c != null && c.mediaItemCount > 0) {
            val position = c.currentPosition.coerceAtLeast(0)
            val duration = c.duration
            elapsedText = formatTime(position)
            if (duration != C.TIME_UNSET && duration > 0) {
                totalText = formatTime(duration)
                progressValue = (position * 1000 / duration).toInt().coerceIn(0, 1000)
            }
        }
        elapsed.text = elapsedText
        total.text = totalText
        progress.progress = progressValue
        fullscreenElapsed.text = elapsedText
        fullscreenTotal.text = totalText
        fullscreenProgress.progress = progressValue
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = (ms / 1000).coerceAtLeast(0)
        val h = totalSeconds / 3600
        val m = totalSeconds % 3600 / 60
        val s = totalSeconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }

    private companion object {
        const val CONTROLS_TIMEOUT_MS = 3_000L
    }
}
