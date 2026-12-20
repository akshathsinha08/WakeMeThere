package com.akshath.wakemethere

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.lifecycle.MutableLiveData
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.Locale

/**
 * Runs in the background (as a foreground service) while the user travels.
 * Every few seconds it reads the GPS, works out distance + ETA to the destination,
 * and fires the alarm when the user is close enough.
 */
class TrackingService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.akshath.wakemethere.START"
        const val ACTION_STOP = "com.akshath.wakemethere.STOP"
        const val ACTION_TEST = "com.akshath.wakemethere.TEST"
        const val EXTRA_LAT = "lat"
        const val EXTRA_LON = "lon"
        const val EXTRA_LEAD_MIN = "lead_min"
        const val EXTRA_RADIUS_KM = "radius_km"

        // The screen watches this to show live status text.
        val status = MutableLiveData("Idle")

        private const val CHANNEL_ID = "wake_me_there"
        private const val NOTIF_ID = 1
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var fused: FusedLocationProviderClient

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val destination = Location("destination")
    private var leadMinutes = 15f
    private var radiusMeters = 5000f
    private var avgSpeed = 0f          // metres per second, smoothed
    private var tracking = false
    private var ringing = false
    private var volume = 0.2f

    private val alarmAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL_ID, "Journey tracking", NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        fused = LocationServices.getFusedLocationProviderClient(this)
        tts = TextToSpeech(this, this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onInit(code: Int) {
        if (code == TextToSpeech.SUCCESS) {
            tts?.setAudioAttributes(alarmAttrs)
            tts?.setLanguage(Locale("en", "IN"))
            ttsReady = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutDown()
                return START_NOT_STICKY
            }
            ACTION_TEST -> {
                goForeground("Testing the alarm...")
                ring()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                destination.latitude = intent.getDoubleExtra(EXTRA_LAT, 0.0)
                destination.longitude = intent.getDoubleExtra(EXTRA_LON, 0.0)
                leadMinutes = intent.getFloatExtra(EXTRA_LEAD_MIN, 15f)
                radiusMeters = intent.getFloatExtra(EXTRA_RADIUS_KM, 5f) * 1000f
                goForeground("Tracking your journey...")
                startTracking()
                return START_REDELIVER_INTENT
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    // ---------- Notification ----------

    private fun buildNotification(text: String, alarm: Boolean) = run {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TrackingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (alarm) "Wake up! Almost there" else "Wake Me There")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "STOP", stop)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun goForeground(text: String) {
        val n = buildNotification(text, false)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotification(text: String, alarm: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text, alarm))
    }

    // ---------- Location tracking ----------

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { onLocation(it) }
        }
    }

    @SuppressLint("MissingPermission") // permission is requested in MainActivity before the service starts
    private fun startTracking() {
        if (tracking) return
        tracking = true
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wakemethere:tracking")
            .apply { acquire(12 * 60 * 60 * 1000L) } // safety timeout: 12 hours
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5000L)
            .setMinUpdateIntervalMillis(2000L)
            .build()
        fused.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
    }

    private fun onLocation(loc: Location) {
        if (ringing) return
        val distance = loc.distanceTo(destination) // metres

        // Smooth the speed so one noisy GPS reading doesn't ruin the ETA.
        if (loc.hasSpeed()) {
            avgSpeed = if (avgSpeed == 0f) loc.speed else 0.7f * avgSpeed + 0.3f * loc.speed
        }
        val etaMin = if (avgSpeed > 1.5f) distance / avgSpeed / 60f else Float.MAX_VALUE

        val etaText = if (etaMin == Float.MAX_VALUE) "ETA --" else "ETA ${etaMin.toInt()} min"
        val text = String.format(
            Locale.US, "%.1f km left | %s | %d km/h",
            distance / 1000f, etaText, (avgSpeed * 3.6f).toInt()
        )
        status.postValue(text)
        updateNotification(text, false)

        // Trigger: close enough in TIME, or (backup) close enough in DISTANCE.
        if (distance <= radiusMeters || etaMin <= leadMinutes) ring()
    }

    // ---------- Alarm ----------

    private fun ring() {
        if (ringing) return
        ringing = true
        status.postValue("ARRIVING! Press STOP to silence")
        updateNotification("Your destination is close. Press STOP.", true)

        try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(
                AudioManager.STREAM_ALARM,
                (am.getStreamMaxVolume(AudioManager.STREAM_ALARM) * 0.8).toInt(), 0
            )
        } catch (e: Exception) { /* ignore */ }

        startSound()
        startVibration()
        handler.post(speakLoop)
    }

    private fun startSound() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            player = MediaPlayer().apply {
                setAudioAttributes(alarmAttrs)   // alarm stream: loud, works with headphones
                setDataSource(this@TrackingService, uri)
                isLooping = true
                setVolume(volume, volume)
                prepare()
                start()
            }
            handler.postDelayed(rampUp, 1000)
        } catch (e: Exception) { /* voice + vibration still work */ }
    }

    // Gradually raises the volume so headphones aren't blasted at full power instantly.
    private val rampUp = object : Runnable {
        override fun run() {
            volume = minOf(1f, volume + 0.1f)
            player?.setVolume(volume, volume)
            if (volume < 1f) handler.postDelayed(this, 1000)
        }
    }

    // Repeats the spoken message every 10 seconds until the user presses STOP.
    private val speakLoop = object : Runnable {
        override fun run() {
            if (ttsReady) {
                tts?.speak("Wake up! Your destination is almost here.", TextToSpeech.QUEUE_FLUSH, null, "arrive")
            }
            handler.postDelayed(this, 10_000)
        }
    }

    @Suppress("DEPRECATION")
    private fun startVibration() {
        vibrator = getSystemService(VIBRATOR_SERVICE) as Vibrator
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 500), 0))
    }

    // ---------- Cleanup ----------

    private fun cleanup() {
        handler.removeCallbacksAndMessages(null)
        try { fused.removeLocationUpdates(locationCallback) } catch (e: Exception) { }
        player?.let {
            try { it.stop() } catch (e: Exception) { }
            it.release()
        }
        player = null
        tts?.stop()
        vibrator?.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        ringing = false
        tracking = false
    }

    private fun shutDown() {
        cleanup()
        status.postValue("Stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cleanup()
        tts?.shutdown()
        super.onDestroy()
    }
}
