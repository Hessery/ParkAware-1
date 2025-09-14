package com.kilovativedesigns.parkaware.ui.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.location.Location
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.kilovativedesigns.parkaware.R
import com.kilovativedesigns.parkaware.data.model.Report
import com.kilovativedesigns.parkaware.databinding.FragmentMapBinding
import com.kilovativedesigns.parkaware.sightings.SightingsViewModel
import com.kilovativedesigns.parkaware.reminders.ReminderManager
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import androidx.core.graphics.createBitmap

class MapFragment : Fragment() {

    private var _b: FragmentMapBinding? = null
    private val b get() = _b!!
    private var gmap: GoogleMap? = null

    private val vm: SightingsViewModel by activityViewModels()

    private val markerMap = mutableMapOf<String, Marker>()
    private val timeFmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
    private var lastUserLoc: Location? = null

    // defaults: 3h, 10km, all types
    private var filter = FilterState(
        timeSeconds = 60L * 60L * 3L,
        distanceKm = 10,
        showOfficer = true,
        showChalk = true,
        showFines = true
    )

    data class FilterState(
        val timeSeconds: Long,
        val distanceKm: Int,
        val showOfficer: Boolean,
        val showChalk: Boolean,
        val showFines: Boolean
    )

    // ---- BitmapDescriptor cache to avoid repeated allocations (possible native crash) ----
    private var iconOfficer: BitmapDescriptor? = null
    private var iconChalk: BitmapDescriptor? = null
    private var iconFine: BitmapDescriptor? = null

    private fun getIcon(resId: Int, cacheGetter: () -> BitmapDescriptor?, cacheSetter: (BitmapDescriptor) -> Unit): BitmapDescriptor {
        cacheGetter()?.let { return it }
        val created = safeVectorToDescriptor(resId)
        cacheSetter(created)
        return created
    }
    // --------------------------------------------------------------------------------------

    private val requestPerms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grant ->
        val fine = grant[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = grant[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fine || coarse) {
            enableMyLocationAndCenter()
        } else if (isAdded && _b != null) {
            Snackbar.make(
                b.mapRoot,
                "Location permission is required to report sightings.",
                Snackbar.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentMapBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // Use PARENT FragmentManager (matches FilterBottomSheet.setFragmentResult)
        parentFragmentManager.setFragmentResultListener(
            FilterBottomSheet.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val timeSecs    = bundle.getLong(FilterBottomSheet.K_TIME_SECS, filter.timeSeconds)
            val distKm      = bundle.getInt(FilterBottomSheet.K_DISTANCE_KM, filter.distanceKm)
            val showOfficer = bundle.getBoolean(FilterBottomSheet.K_SHOW_OFFICER, filter.showOfficer)
            val showChalk   = bundle.getBoolean(FilterBottomSheet.K_SHOW_CHALK, filter.showChalk)
            val showFines   = bundle.getBoolean(FilterBottomSheet.K_SHOW_FINES, filter.showFines)

            filter = filter.copy(
                timeSeconds = timeSecs,
                distanceKm = distKm,
                showOfficer = showOfficer,
                showChalk = showChalk,
                showFines = showFines
            )
            applyFiltersAndUpdateMarkers(vm.uiState.value.reports)
        }

        val existing = childFragmentManager.findFragmentById(b.mapContainer.id)
        val mapFrag = if (existing is SupportMapFragment) existing else {
            val f = SupportMapFragment.newInstance()
            childFragmentManager.beginTransaction()
                .replace(b.mapContainer.id, f)
                .commitNow()
            f
        }

        mapFrag.getMapAsync { map ->
            gmap = map
            map.uiSettings.isMyLocationButtonEnabled = false
            map.uiSettings.isCompassEnabled = true
            map.uiSettings.isMapToolbarEnabled = false

            // applyMapStyle(map) // optional

            if (hasLocationPermission()) {
                enableMyLocationAndCenter()
            } else {
                requestPerms.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }

            val s0 = vm.uiState.value
            if (s0.reports.isNotEmpty()) applyFiltersAndUpdateMarkers(s0.reports)

            liftFabs()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.uiState.collect { state -> applyFiltersAndUpdateMarkers(state.reports) }
            }
        }

        b.fabMyLocation.setOnClickListener { enableMyLocationAndCenter() }
        b.fabReport.setOnClickListener { showReportSheet() }
        b.fabSetReminder.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            handleReminderFabTap()
        }
        b.fabFilter.setOnClickListener {
            val fm = parentFragmentManager
            if (!isAdded || _b == null) return@setOnClickListener
            if (fm.isStateSaved) b.mapRoot.post { showFilterBottomSheet() } else showFilterBottomSheet()
        }

        b.mapRoot.post { liftFabs() }
    }

    private fun liftFabs() {
        val z = 2000f
        b.fabMyLocation.elevation = z
        b.fabReport.elevation = z + 1
        b.fabSetReminder.elevation = z + 2
        b.fabFilter.elevation = z + 3

        b.fabMyLocation.bringToFront()
        b.fabReport.bringToFront()
        b.fabSetReminder.bringToFront()
        b.fabFilter.bringToFront()
    }

    private fun showFilterBottomSheet() {
        if (!isAdded) return
        val fm = parentFragmentManager
        if (fm.findFragmentByTag("filter_sheet") != null) return

        FilterBottomSheet.newInstance(
            timeSeconds = filter.timeSeconds,
            distanceKm = filter.distanceKm,
            showOfficer = filter.showOfficer,
            showChalk = filter.showChalk,
            showFines = filter.showFines
        ).show(fm, "filter_sheet")
    }

    private fun handleReminderFabTap() {
        val enabled = LocalPrefs.loadEnabled(requireContext())
        val minutes = LocalPrefs.loadMinutes(requireContext())

        if (!enabled) {
            if (!isAdded || _b == null) return
            Snackbar.make(b.mapRoot, "Parking reminders are off.", Snackbar.LENGTH_LONG)
                .setAction("Configure") { findNavController().navigate(R.id.remindersFragment) }
                .show()
            return
        }
        if (minutes <= 0) {
            if (!isAdded || _b == null) return
            Snackbar.make(b.mapRoot, "Set a valid reminder time.", Snackbar.LENGTH_LONG)
                .setAction("Configure") { findNavController().navigate(R.id.remindersFragment) }
                .show()
            return
        }

        ReminderManager.schedule(requireContext(), minutes * 60L)
        if (isAdded && _b != null) {
            Snackbar.make(
                b.mapRoot,
                getString(R.string.rem_scheduled_fmt, minutes),
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    private fun isNightMode(): Boolean {
        val mode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun applyMapStyle(map: GoogleMap) {
        val styleRes = if (isNightMode()) R.raw.map_style_dark else R.raw.map_style_light
        runCatching {
            map.setMapStyle(MapStyleOptions.loadRawResourceStyle(requireContext(), styleRes))
        }.onFailure {
            android.util.Log.w("MapFragment", "Map style load failed", it)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun hasLocationPermission(): Boolean {
        val ctx = requireContext()
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    private fun enableMyLocationAndCenter() {
        val map = gmap ?: return
        if (!hasLocationPermission()) return

        try {
            map.isMyLocationEnabled = true
        } catch (_: SecurityException) {
            if (isAdded && _b != null) {
                Snackbar.make(b.mapRoot, "Location permission required.", Snackbar.LENGTH_LONG).show()
            }
            return
        }

        val client = LocationServices.getFusedLocationProviderClient(requireActivity())
        client.lastLocation
            .addOnSuccessListener { loc: Location? ->
                if (loc != null) {
                    lastUserLoc = loc
                    map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(loc.latitude, loc.longitude), 16f))
                    applyFiltersAndUpdateMarkers(vm.uiState.value.reports)
                } else {
                    val cts = CancellationTokenSource()
                    client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                        .addOnSuccessListener { cur ->
                            cur?.let {
                                lastUserLoc = it
                                map.animateCamera(
                                    CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude, it.longitude), 16f)
                                )
                                applyFiltersAndUpdateMarkers(vm.uiState.value.reports)
                            }
                        }
                        .addOnFailureListener {
                            android.util.Log.w("MapFragment", "getCurrentLocation failed", it)
                        }
                }
            }
            .addOnFailureListener {
                android.util.Log.w("MapFragment", "lastLocation failed", it)
            }
    }

    private fun showReportSheet() {
        val ctx = requireContext()
        val sheet = BottomSheetDialog(ctx)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        fun row(
            text: String,
            iconRes: Int,
            bgColor: Int,
            onClick: () -> Unit
        ): MaterialButton {
            return MaterialButton(
                ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                this.text = text
                icon = AppCompatResources.getDrawable(ctx, iconRes)
                iconTint = null
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                iconSize = dp(48)
                iconPadding = dp(14)
                backgroundTintList = ContextCompat.getColorStateList(ctx, bgColor)
                setTextColor(ContextCompat.getColor(ctx, android.R.color.white))
                insetTop = dp(8)
                insetBottom = dp(8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                setOnClickListener { sheet.dismiss(); onClick() }
            }
        }

        container.addView(
            row(getString(R.string.report_officer), R.drawable.ic_pin_officer, R.color.warm_coral) {
                handleReportTap("officer")
            }
        )
        container.addView(
            row(getString(R.string.report_chalk), R.drawable.ic_pin_chalk, R.color.sunset_orange) {
                handleReportTap("chalk")
            }
        )
        container.addView(
            row(getString(R.string.report_fine), R.drawable.ic_pin_fine, R.color.dark_teal) {
                handleReportTap("fine")
            }
        )

        sheet.setContentView(container)
        sheet.show()
    }

    @SuppressLint("MissingPermission")
    private fun handleReportTap(kind: String) {
        if (!hasLocationPermission()) {
            if (isAdded && _b != null) {
                Snackbar.make(b.mapRoot, "Location permission required to post a sighting.", Snackbar.LENGTH_LONG).show()
            }
            return
        }

        val fused = LocationServices.getFusedLocationProviderClient(requireActivity())

        fused.lastLocation.addOnSuccessListener { last ->
            if (last != null) {
                postReport(kind, last); return@addOnSuccessListener
            }
            val cts = CancellationTokenSource()
            fused.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                .addOnSuccessListener { current ->
                    if (current != null) {
                        postReport(kind, current)
                    } else if (isAdded && _b != null) {
                        Snackbar.make(b.mapRoot, "Couldn't get a current location.", Snackbar.LENGTH_LONG).show()
                    }
                }
                .addOnFailureListener { e ->
                    if (isAdded && _b != null) Snackbar.make(b.mapRoot, "Location error: ${e.message}", Snackbar.LENGTH_LONG).show()
                }
                .addOnCanceledListener {
                    if (isAdded && _b != null) Snackbar.make(b.mapRoot, "Location request was cancelled.", Snackbar.LENGTH_LONG).show()
                }
        }.addOnFailureListener { e ->
            if (isAdded && _b != null) Snackbar.make(b.mapRoot, "Location error: ${e.message}", Snackbar.LENGTH_LONG).show()
        }
    }

    private fun postReport(kind: String, loc: Location) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        val nowTs = Timestamp.now()
        val nowMs = System.currentTimeMillis()

        val report = hashMapOf(
            "type" to kind,
            "lat" to loc.latitude,
            "lon" to loc.longitude,
            "userId" to uid,
            "sent" to true,
            "timestamp" to nowTs,
            "createdAt" to nowTs,

            // compatibility duplicates
            "rangerType" to kind,
            "lng" to loc.longitude,
            "longitude" to loc.longitude,
            "timeReported" to nowMs
        )

        FirebaseFirestore.getInstance()
            .collection("reports")
            .add(report)
            .addOnSuccessListener { ref ->
                android.util.Log.d("MapFragment", "Report posted docId=${ref.id}")
                if (isAdded && _b != null) {
                    Snackbar.make(b.mapRoot, "Thanks for letting the Community know", Snackbar.LENGTH_SHORT).show()
                }
            }
            .addOnFailureListener { e ->
                android.util.Log.e("MapFragment", "Report post FAILED", e)
                if (isAdded && _b != null) {
                    Snackbar.make(b.mapRoot, "Failed to post: ${e.message}", Snackbar.LENGTH_LONG).show()
                }
            }
    }

    private fun applyFiltersAndUpdateMarkers(source: List<Report>) {
        val now = System.currentTimeMillis()
        val cutoff = if (filter.timeSeconds == Long.MAX_VALUE) Long.MIN_VALUE
        else now - filter.timeSeconds * 1000L
        val loc = lastUserLoc

        val filtered = source.asSequence()
            .filter { r -> r.timeReported == 0L || r.timeReported >= cutoff }
            .filter { r ->
                when (r.rangerType?.lowercase(Locale.getDefault())?.trim()) {
                    "officer", "ranger", "inspector" -> filter.showOfficer
                    "chalk", "chalking", "tyre", "tire" -> filter.showChalk
                    "fine", "ticket" -> filter.showFines
                    else -> true
                }
            }
            .filter { r ->
                if (loc == null) return@filter true
                val lat = r.lat ?: return@filter false
                val lng = r.longitude ?: return@filter false
                haversineKm(loc.latitude, loc.longitude, lat, lng) <= filter.distanceKm
            }
            .toList()

        updateMarkers(filtered)
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) +
                cos(Math.toRadians(lat1)) *
                cos(Math.toRadians(lat2)) *
                sin(dLon / 2).pow(2.0)
        val c = 2 * atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
        return r * c
    }

    private fun updateMarkers(reports: List<Report>) {
        val map = gmap ?: return
        if (!isAdded || _b == null) return

        val ids = reports.mapNotNull { it.id.takeIf { id -> id.isNotBlank() } }.toSet()
        val toRemove = markerMap.keys.filter { it !in ids }
        toRemove.forEach { id -> markerMap.remove(id)?.remove() }

        for (r in reports) {
            val id = r.id.takeIf { it.isNotBlank() } ?: continue
            val lat = r.lat ?: continue
            val lng = r.longitude ?: continue
            val pos = LatLng(lat, lng)

            val title = r.rangerType?.ifBlank { "Sighting" } ?: "Sighting"
            val snippet = if (r.timeReported > 0L) timeFmt.format(Date(r.timeReported)) else ""
            val icon = when (r.rangerType?.lowercase(Locale.getDefault())?.trim()) {
                "officer", "ranger", "inspector" ->
                    getIcon(R.drawable.ic_pin_officer, { iconOfficer }, { iconOfficer = it })
                "chalk", "chalking", "tyre", "tire" ->
                    getIcon(R.drawable.ic_pin_chalk, { iconChalk }, { iconChalk = it })
                "fine", "ticket" ->
                    getIcon(R.drawable.ic_pin_fine, { iconFine }, { iconFine = it })
                else ->
                    getIcon(R.drawable.ic_pin_officer, { iconOfficer }, { iconOfficer = it })
            }

            val existing = markerMap[id]
            if (existing == null) {
                map.addMarker(
                    MarkerOptions().position(pos).title(title).snippet(snippet).icon(icon)
                )?.also { markerMap[id] = it }
            } else {
                existing.position = pos
                existing.title = title
                existing.snippet = snippet
                existing.setIcon(icon)
            }
        }
    }

    // Safer: cap size to ~48dp-64dp to avoid huge bitmaps that can crash renderer.
    private fun safeVectorToDescriptor(resId: Int): BitmapDescriptor {
        val ctx = requireContext()
        val drawable = ContextCompat.getDrawable(ctx, resId)
            ?: return BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED)

        val density = resources.displayMetrics.density
        // Prefer a small, safe pin size (48dp default, fall back to 64dp)
        val targetPx = runCatching { resources.getDimensionPixelSize(R.dimen.pin_size) }
            .getOrElse { (48f * density).toInt().coerceAtLeast(32) }
            .coerceAtMost((64f * density).toInt())

        val w = if (drawable.intrinsicWidth > 0) targetPx else targetPx
        val h = if (drawable.intrinsicHeight > 0) targetPx else targetPx

        val bmp = createBitmap(w, h)
        val c = Canvas(bmp)
        drawable.setBounds(0, 0, c.width, c.height)
        drawable.draw(c)
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    override fun onDestroyView() {
        _b = null
        gmap = null
        markerMap.clear()
        // Keep descriptors cached across view recreations (cheap and safe)
        super.onDestroyView()
    }

    private object LocalPrefs {
        private const val FILE = "reminders_prefs"
        private const val K_ENABLED = "enabled"
        private const val K_MINUTES = "minutes"

        fun loadEnabled(ctx: android.content.Context) =
            ctx.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)
                .getBoolean(K_ENABLED, false)

        fun loadMinutes(ctx: android.content.Context) =
            ctx.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)
                .getInt(K_MINUTES, 30)
    }
}