package com.kilovativedesigns.parkaware.ui.map

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.kilovativedesigns.parkaware.R
import com.kilovativedesigns.parkaware.databinding.SheetFilterBinding

class FilterBottomSheet : BottomSheetDialogFragment() {

    private var _b: SheetFilterBinding? = null
    private val b get() = _b!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = SheetFilterBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // --- args with sensible defaults ---
        val timeSecsArg = arguments?.getLong(ARG_TIME_SECS) ?: 60L * 60L * 3L
        val distKmArg   = arguments?.getInt(ARG_DISTANCE_KM) ?: 10
        val showOfficer = arguments?.getBoolean(ARG_SHOW_OFFICER) ?: true
        val showChalk   = arguments?.getBoolean(ARG_SHOW_CHALK) ?: true
        val showFines   = arguments?.getBoolean(ARG_SHOW_FINES) ?: true

        // --- define slider bounds BEFORE setting value ---
        b.sliderDistance.valueFrom = MIN_KM.toFloat()
        b.sliderDistance.valueTo   = MAX_KM.toFloat()
        b.sliderDistance.stepSize  = 1f

        val clampedKm = distKmArg.coerceIn(MIN_KM, MAX_KM)
        b.sliderDistance.value = clampedKm.toFloat()

        // toggles
        b.cbOfficer.isChecked = showOfficer
        b.cbChalk.isChecked   = showChalk
        b.cbFines.isChecked   = showFines
        updateDistanceLabel(b.sliderDistance.value)

        // time chips
        applyInitialTimeSelection(timeSecsArg)

        // live label update
        b.sliderDistance.addOnChangeListener { _, v, _ -> updateDistanceLabel(v) }

        // Done -> send result
        b.btnDone.setOnClickListener {
            parentFragmentManager.setFragmentResult(
                RESULT_KEY,
                Bundle().apply {
                    putLong(K_TIME_SECS, selectedTimeSeconds())
                    putInt(K_DISTANCE_KM, b.sliderDistance.value.toInt())
                    putBoolean(K_SHOW_OFFICER, b.cbOfficer.isChecked)
                    putBoolean(K_SHOW_CHALK, b.cbChalk.isChecked)
                    putBoolean(K_SHOW_FINES, b.cbFines.isChecked)
                }
            )
            dismissAllowingStateLoss()
        }
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun applyInitialTimeSelection(timeSecs: Long) {
        b.chipGroupTime.clearCheck()
        when {
            timeSecs <= 60L * 60L -> b.chip1h.isChecked = true
            timeSecs <= 60L * 60L * 3L -> b.chip3h.isChecked = true
            timeSecs <= 60L * 60L * 24L -> b.chip24h.isChecked = true
            timeSecs <= 60L * 60L * 24L * 7L -> b.chip7d.isChecked = true
            timeSecs <= 60L * 60L * 24L * 30L -> b.chip30d.isChecked = true
            timeSecs == Long.MAX_VALUE -> b.chipAll.isChecked = true
            else -> b.chipAll.isChecked = true
        }
    }

    private fun selectedTimeSeconds(): Long = when {
        b.chip1h.isChecked  -> 60L * 60L
        b.chip3h.isChecked  -> 60L * 60L * 3L
        b.chip24h.isChecked -> 60L * 60L * 24L
        b.chip7d.isChecked  -> 60L * 60L * 24L * 7L
        b.chip30d.isChecked -> 60L * 60L * 24L * 30L
        b.chipAll.isChecked -> Long.MAX_VALUE
        else                -> Long.MAX_VALUE
    }

    private fun updateDistanceLabel(v: Float) {
        b.tvDistanceLabel.text = getString(R.string.within_km_fmt, v.toInt())
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    companion object {
        // FragmentResult contract
        const val RESULT_KEY = "filter_result"
        const val K_TIME_SECS = "time_secs"
        const val K_DISTANCE_KM = "distance_km"
        const val K_SHOW_OFFICER = "show_officer"
        const val K_SHOW_CHALK = "show_chalk"
        const val K_SHOW_FINES = "show_fines"

        // Args for pre-populating the UI
        private const val ARG_TIME_SECS = "arg_time_secs"
        private const val ARG_DISTANCE_KM = "arg_distance_km"
        private const val ARG_SHOW_OFFICER = "arg_show_officer"
        private const val ARG_SHOW_CHALK = "arg_show_chalk"
        private const val ARG_SHOW_FINES = "arg_show_fines"

        // Slider bounds
        private const val MIN_KM = 1
        private const val MAX_KM = 50

        fun newInstance(
            timeSeconds: Long,
            distanceKm: Int,
            showOfficer: Boolean,
            showChalk: Boolean,
            showFines: Boolean
        ): FilterBottomSheet {
            return FilterBottomSheet().apply {
                arguments = Bundle().apply {
                    putLong(ARG_TIME_SECS, timeSeconds)
                    putInt(ARG_DISTANCE_KM, distanceKm)
                    putBoolean(ARG_SHOW_OFFICER, showOfficer)
                    putBoolean(ARG_SHOW_CHALK, showChalk)
                    putBoolean(ARG_SHOW_FINES, showFines)
                }
            }
        }
    }
}