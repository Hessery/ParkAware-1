package com.kilovativedesigns.parkaware

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.kilovativedesigns.parkaware.heuristics.ParkingHeuristicManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Initialize the heuristic manager
        ParkingHeuristicManager.init(this)

        // Track whether the app is foreground/background
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(a: Activity) {
                if (++started == 1) {
                    ParkingHeuristicManager.AppVisibility.isForeground = true
                }
            }
            override fun onActivityStopped(a: Activity) {
                if (--started == 0) {
                    ParkingHeuristicManager.AppVisibility.isForeground = false
                }
            }

            // Unused lifecycle callbacks
            override fun onActivityCreated(a: Activity, s: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}