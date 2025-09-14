package com.kilovativedesigns.parkaware.heuristics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.DetectedActivity

class ActivityUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val res = ActivityRecognitionResult.extractResult(intent) ?: return
        val probable = res.mostProbableActivity
        ParkingHeuristicManager.onActivityUpdate(
            DetectedActivity(probable.type, probable.confidence),
            probable.confidence
        )
    }
}