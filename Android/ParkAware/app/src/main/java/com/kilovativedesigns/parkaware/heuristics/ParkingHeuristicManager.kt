package com.kilovativedesigns.parkaware.heuristics

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.kilovativedesigns.parkaware.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Android port of ParkingHeuristicManager:
 * - Activity Recognition for "in vehicle"
 * - Fused Location for distance + stop detection
 * - Dwell confirmation before prompt
 * - Familiar tile suppression (~300 m)
 * - Cooldowns + daily caps
 */
object ParkingHeuristicManager {

    // --- Public signal: in-app event when we want to show a prompt UI ---
    val parkingStopEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    // --- Tuning (match iOS defaults) ---
    private const val MIN_DRIVE_DURATION_MS = 8 * 60 * 1000L         // 8 min
    private const val MIN_AUTOMOTIVE_TRAVEL_M = 800.0                 // 800 m
    private const val MIN_DWELL_AFTER_STOP_MS = 5 * 60 * 1000L        // 5 min
    private const val MAX_ALLOWED_HACC_M = 75.0                       // 75 m
    private const val MIN_PROMPT_COOLDOWN_MS = 60 * 60 * 1000L        // 1 hour
    private const val MAX_PROMPTS_PER_DAY = 3                         // /24h rolling
    private const val FAMILIAR_TILE_STEP_DEG = 0.003                  // ~ 300 m
    private const val FAMILIAR_COUNT_THRESHOLD = 6
    private const val FAMILIAR_STORE_KEY = "parkingFamiliarTiles_v1"  // Map<String, Int>

    // --- Permissions you should request before start() ---
    // ACTIVITY_RECOGNITION + ACCESS_COARSE/FINE_LOCATION + (optional) POST_NOTIFICATIONS on 33+

    // --- Services/state ---
    private lateinit var app: Application
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(app) }
    private val actRec by lazy { ActivityRecognition.getClient(app) }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var drivingStartMs: Long? = null
    private var lastAutomotiveAtMs: Long? = null
    private var automotiveDistanceM: Double = 0.0
    private var lastAutomotiveLoc: Location? = null

    private var lastPromptAtMs: Long? = null
    private var promptHistory: MutableList<Long> = mutableListOf()
    private var lastDwellRunnable: Runnable? = null

    private var lastArrivalMs: Long? = null
    private var lastArrivalLoc: Location? = null

    private var started = false

    // --- Location request: low power, 50m displacement ---
    private val locationRequest = LocationRequest.Builder(
        Priority.PRIORITY_BALANCED_POWER_ACCURACY, /*intervalMillis=*/ 60_000L
    ).apply {
        setMinUpdateIntervalMillis(30_000L)
        setMinUpdateDistanceMeters(50f)
        setWaitForAccurateLocation(false)
        setGranularity(Granularity.GRANULARITY_PERMISSION_LEVEL)
    }.build()

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            onLocation(loc)
        }
    }

    // PendingIntent/Receiver for activity updates
    private const val PI_REQ_CODE = 4117
    private const val ACTION_ACTIVITY_UPDATE =
        "com.kilovativedesigns.parkaware.ACTION_ACTIVITY_UPDATE"

    private fun activityUpdatePI(): PendingIntent {
        val intent = Intent(app, ActivityUpdateReceiver::class.java).setAction(ACTION_ACTIVITY_UPDATE)
        val flags = if (Build.VERSION.SDK_INT >= 31)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        else
            PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getBroadcast(app, PI_REQ_CODE, intent, flags)
    }

    // --- Initialization ---
    fun init(application: Application) {
        app = application
        createNotificationChannel()
    }

    @MainThread
    fun start() {
        if (started) return
        started = true

        // Guard: check permissions lightly (you should request before calling start)
        if (!hasLocationPermission()) return
        requestLocation()
        requestActivityRecognition()
    }

    @MainThread
    fun stop() {
        if (!started) return
        started = false
        fused.removeLocationUpdates(locationCallback)
        actRec.removeActivityUpdates(activityUpdatePI())
        lastDwellRunnable?.let { mainHandler.removeCallbacks(it) }
        lastDwellRunnable = null
    }

    // --- Activity Recognition handling (receiver will call this) ---
    internal fun onActivityUpdate(activity: DetectedActivity?, confidence: Int) {
        // Consider "in vehicle" with some confidence; ignore walking/running
        if (activity?.type == DetectedActivity.IN_VEHICLE && confidence >= 30) {
            val now = nowMs()
            lastAutomotiveAtMs = now
            if (drivingStartMs == null) drivingStartMs = now
        }
        // We don't clear immediately if not automotive — allow grace in maybePromptForParking
    }

    // --- Location handling & accumulation ---
    private fun onLocation(last: Location) {
        val now = nowMs()

        // Accumulate automotive distance if last automotive within 2 minutes
        lastAutomotiveAtMs?.let { lastAuto ->
            if (now - lastAuto < 2 * 60 * 1000L) {
                val prev = lastAutomotiveLoc
                if (prev != null) {
                    val seg = last.distanceTo(prev)
                    if (seg.isFinite() && seg > 0) automotiveDistanceM += seg
                }
                lastAutomotiveLoc = last
            }
        }

        // Stop detector (speed < ~0.5 m/s) + good accuracy → candidate stop
        val speed = if (last.hasSpeed()) last.speed.coerceAtLeast(0f) else 0f
        val hAcc = if (last.hasAccuracy()) last.accuracy.toDouble() else 9999.0
        if (hAcc in 0.0..MAX_ALLOWED_HACC_M && speed < 0.5f) {
            maybePromptForParking(last)
        }
    }

    // --- Parking inference ---
    private fun maybePromptForParking(location: Location) {
        // Accuracy check
        val hAcc = if (location.hasAccuracy()) location.accuracy.toDouble() else 9999.0
        if (hAcc !in 0.0..MAX_ALLOWED_HACC_M) return

        // Must have a recent automotive period long enough
        val now = nowMs()
        val driveStart = drivingStartMs ?: return
        val lastAuto = lastAutomotiveAtMs ?: return
        if (now - driveStart < MIN_DRIVE_DURATION_MS) return
        if (now - lastAuto > 10 * 60 * 1000L) return // 10 min grace after leaving automotive

        // Must have traveled enough during automotive
        if (automotiveDistanceM < MIN_AUTOMOTIVE_TRAVEL_M) return

        // Cooldown / daily cap
        if (!canPromptNow()) return

        // Avoid jitter retriggers within 15 min
        lastArrivalMs?.let { if (now - it < 15 * 60 * 1000L) return }

        // Familiar suppression; still learn counts so we keep it fresh
        if (isFamiliarPlace(location)) {
            learnFamiliarPlace(location)
            return
        }

        // Dwell confirmation after delay
        lastDwellRunnable?.let { mainHandler.removeCallbacks(it) }
        val work = Runnable {
            if (!canPromptNow()) return@Runnable
            lastArrivalMs = nowMs()
            lastArrivalLoc = location
            learnFamiliarPlace(location)
            promptUserToSetReminder()
            recordPrompt()
            // Reset trip accumulation for next cycle
            drivingStartMs = null
            lastAutomotiveAtMs = null
            automotiveDistanceM = 0.0
            lastAutomotiveLoc = null
        }
        lastDwellRunnable = work
        mainHandler.postDelayed(work, MIN_DWELL_AFTER_STOP_MS)
    }

    // --- Prompting ---
    private fun promptUserToSetReminder() {
        // If app is foreground, emit an event; your UI observes parkingStopEvents to show a sheet
        val isAppForeground = AppVisibility.isForeground
        if (isAppForeground) {
            parkingStopEvents.tryEmit(Unit)
        } else {
            // Otherwise, post a notification
            val mgr = NotificationManagerCompat.from(app)
            val notif = NotificationCompat.Builder(app, CHANNEL_PARKING)
                .setSmallIcon(R.drawable.ic_car_24) // provide this vector
                .setContentTitle(app.getString(R.string.parking_prompt_title))
                .setContentText(app.getString(R.string.parking_prompt_body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
            mgr.notify(NOTIF_ID_PARKING, notif)
        }
    }

    // --- Rate limiting ---
    private fun canPromptNow(): Boolean {
        val now = nowMs()
        lastPromptAtMs?.let { if (now - it < MIN_PROMPT_COOLDOWN_MS) return false }
        // prune history to last 24h
        promptHistory = promptHistory.filter { now - it < 24 * 3600_000L }.toMutableList()
        return promptHistory.size < MAX_PROMPTS_PER_DAY
    }

    private fun recordPrompt() {
        val now = nowMs()
        lastPromptAtMs = now
        promptHistory.add(now)
        if (promptHistory.size > 10) {
            promptHistory = promptHistory.takeLast(10).toMutableList()
        }
    }

    // --- Familiar places ---
    private fun isFamiliarPlace(loc: Location): Boolean {
        val key = tileKey(loc.latitude, loc.longitude)
        val map = prefsGetMap()
        return (map[key] ?: 0) >= FAMILIAR_COUNT_THRESHOLD
    }

    private fun learnFamiliarPlace(loc: Location) {
        val key = tileKey(loc.latitude, loc.longitude)
        val map = prefsGetMap().toMutableMap()
        map[key] = ((map[key] ?: 0) + 1).coerceAtMost(999)
        prefsSetMap(map)
    }

    private fun tileKey(lat: Double, lon: Double): String {
        fun roundTo(x: Double, step: Double) = (x / step).roundToInt() * step
        val rLat = roundTo(lat, FAMILIAR_TILE_STEP_DEG)
        val rLon = roundTo(lon, FAMILIAR_TILE_STEP_DEG)
        return String.format("%.5f,%.5f", rLat, rLon)
    }

    // --- Activity/Location subscriptions ---
    private fun requestLocation() {
        fused.requestLocationUpdates(locationRequest, locationCallback, Looper.getMainLooper())
    }

    private fun requestActivityRecognition() {
        // Use basic activity updates; lighter to wire than transition API here
        actRec.requestActivityUpdates(30_000L, activityUpdatePI())
    }

    // --- Permissions helpers ---
    private fun hasLocationPermission(): Boolean {
        val ctx = app
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    // --- Prefs for familiar tiles ---
    private val prefs by lazy { app.getSharedPreferences("parking_heuristic", Context.MODE_PRIVATE) }

    private fun prefsGetMap(): Map<String, Int> {
        val json = prefs.getString(FAMILIAR_STORE_KEY, null) ?: return emptyMap()
        return runCatching {
            json.split('|').mapNotNull {
                val parts = it.split(',')
                if (parts.size == 2) parts[0] to parts[1].toInt() else null
            }.toMap()
        }.getOrElse { emptyMap() }
    }

    private fun prefsSetMap(map: Map<String, Int>) {
        if (map.isEmpty()) {
            prefs.edit().remove(FAMILIAR_STORE_KEY).apply(); return
        }
        val packed = buildString {
            map.entries.forEachIndexed { idx, e ->
                if (idx > 0) append('|')
                append(e.key).append(',').append(e.value)
            }
        }
        prefs.edit().putString(FAMILIAR_STORE_KEY, packed).apply()
    }

    // --- Notification channel ---
    private const val CHANNEL_PARKING = "parking_prompts"
    private const val NOTIF_ID_PARKING = 7801

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val mgr = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_PARKING,
                app.getString(R.string.channel_parking_prompts),
                NotificationManager.IMPORTANCE_HIGH
            )
            mgr.createNotificationChannel(ch)
        }
    }

    private fun nowMs() = System.currentTimeMillis()
    private fun Float.isFinite() = (this != Float.NaN) && (this != Float.NEGATIVE_INFINITY) && (this != Float.POSITIVE_INFINITY)

    // Simple process-visibility hook; set from your Application/Activity lifecycle callbacks
    object AppVisibility { @Volatile var isForeground: Boolean = true }
}