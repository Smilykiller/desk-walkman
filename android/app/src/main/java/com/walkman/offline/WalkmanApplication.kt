package com.walkman.offline

import android.app.Application
import android.content.ComponentCallbacks2
import com.walkman.offline.audio.EqualizerController
import com.walkman.offline.data.LibraryScanner
import com.walkman.offline.data.WalkmanPreferences
import com.walkman.offline.download.TrackDownloader
import com.walkman.offline.playback.WalkmanArtworkProvider

class WalkmanApplication : Application() {

    lateinit var preferences: WalkmanPreferences
        private set

    lateinit var libraryScanner: LibraryScanner
        private set

    lateinit var equalizerController: EqualizerController
        private set

    lateinit var trackDownloader: TrackDownloader
        private set

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started=0
            override fun onActivityStarted(activity: android.app.Activity) { started++; isUiVisible=started>0 }
            override fun onActivityStopped(activity: android.app.Activity) { started=(started-1).coerceAtLeast(0); isUiVisible=started>0 }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity,state: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
        preferences = WalkmanPreferences(this)
        libraryScanner = LibraryScanner(this, preferences)
        equalizerController = EqualizerController()
        trackDownloader = TrackDownloader(this, preferences)
    }

    companion object { @Volatile var isUiVisible=false; private set }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            WalkmanArtworkProvider.clearMemoryCache()
        }
    }
}
