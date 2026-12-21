package com.daraza.app

import android.app.Application
import android.util.Log
import com.daraza.app.core.common.AppContainer
import com.daraza.app.domain.repository.AppMetaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class DarazaApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)

        // One-shot, off the main thread: creates the database on first launch and records
        // which stage created it. No services, no polling.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                container.appMetaRepository.putIfAbsent(AppMetaRepository.DATABASE_ORIGIN_STAGE, "1")
                container.reminderNotifier.ensureChannel()
                val prefs = container.settingsRepository.notificationPreferences.first()
                container.reminderNotifier.syncSchedule(prefs)
                container.localInferenceEngine.restoreSavedModel(container.localModelManager, container.ai.settings)
            } catch (error: Exception) {
                Log.w(TAG, "Local initialization failed", error)
            }
        }
    }

    private companion object {
        const val TAG = "Daraza"
    }
}
