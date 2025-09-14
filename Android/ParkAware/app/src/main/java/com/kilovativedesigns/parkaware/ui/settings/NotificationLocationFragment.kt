package com.kilovativedesigns.parkaware.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.kilovativedesigns.parkaware.R
import com.kilovativedesigns.parkaware.databinding.FragmentNotificationLocationBinding
import kotlin.math.round

class NotificationLocationFragment : Fragment() {

    private var _b: FragmentNotificationLocationBinding? = null
    private val b get() = _b!!

    // simple prefs; swap to your own repo if you have one
    private val prefs by lazy {
        requireContext().getSharedPreferences("sighting_settings", 0)
    }

    private val requestNotifPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { updatePermissionStatus() }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentNotificationLocationBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // title
        b.tvTitle.text = getString(R.string.sighting_settings_title)

        // ----- Radius slider: 0..20 km step 0.5 -----
        val min = 0f
        val max = 20f
        val step = 0.5f
        b.sliderRadius.valueFrom = min
        b.sliderRadius.valueTo = max
        b.sliderRadius.stepSize = step

        val savedKm = prefs.getFloat(K_RADIUS_KM, 20f).coerceIn(min, max)
        b.sliderRadius.value = savedKm
        b.tvDistance.text = getString(R.string.km_fmt, savedKm.toDouble())

        b.sliderRadius.addOnChangeListener { _, v, fromUser ->
            if (fromUser) {
                // snap to 0.5 steps manually to avoid float weirdness in label
                val snapped = round(v / step) * step
                b.tvDistance.text = getString(R.string.km_fmt, snapped.toDouble())
                prefs.edit().putFloat(K_RADIUS_KM, snapped).apply()
            }
        }

        // ----- Switches -----
        val officer = prefs.getBoolean(K_ALERT_OFFICER, true)
        val chalk   = prefs.getBoolean(K_ALERT_CHALK, true)
        val fine    = prefs.getBoolean(K_ALERT_FINE, true)

        b.swOfficer.isChecked = officer
        b.swChalk.isChecked   = chalk
        b.swFine.isChecked    = fine

        b.swOfficer.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(K_ALERT_OFFICER, isChecked).apply()
        }
        b.swChalk.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(K_ALERT_CHALK, isChecked).apply()
        }
        b.swFine.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(K_ALERT_FINE, isChecked).apply()
        }

        // ----- Permissions -----
        b.btnOpenSettings.setOnClickListener { openSystemNotificationSettings() }
        b.tvStatus.setOnClickListener {
            // Optional: tap status to request runtime permission on Android 13+
            maybeRequestPostNotifications()
        }

        updatePermissionStatus()
    }

    private fun maybeRequestPostNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            val perm = Manifest.permission.POST_NOTIFICATIONS
            val has = ContextCompat.checkSelfPermission(requireContext(), perm) ==
                    PackageManager.PERMISSION_GRANTED
            if (!has) requestNotifPerm.launch(perm)
        }
    }

    private fun openSystemNotificationSettings() {
        val ctx = requireContext()
        val intent = Intent().apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
                putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            } else {
                action = "android.settings.APP_NOTIFICATION_SETTINGS"
                putExtra("app_package", ctx.packageName)
                putExtra("app_uid", ctx.applicationInfo.uid)
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(intent)
    }

    private fun updatePermissionStatus() {
        val enabled = NotificationManagerCompat.from(requireContext()).areNotificationsEnabled()
        val (labelRes, colorRes) = when {
            // On 33+, if permission denied, show "Denied"
            Build.VERSION.SDK_INT >= 33 && !hasPostNotifications() ->
                R.string.status_denied to android.R.color.holo_red_light
            enabled ->
                R.string.status_granted to android.R.color.holo_green_light
            else ->
                R.string.status_not_asked to android.R.color.darker_gray
        }
        b.tvStatus.text = getString(labelRes)
        b.tvStatus.setTextColor(ContextCompat.getColor(requireContext(), colorRes))
    }

    private fun hasPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        val perm = Manifest.permission.POST_NOTIFICATIONS
        return ContextCompat.checkSelfPermission(requireContext(), perm) ==
                PackageManager.PERMISSION_GRANTED
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    companion object {
        private const val K_ALERT_OFFICER = "alert_officer"
        private const val K_ALERT_CHALK   = "alert_chalk"
        private const val K_ALERT_FINE    = "alert_fine"
        private const val K_RADIUS_KM     = "notificationRadius"
    }
}