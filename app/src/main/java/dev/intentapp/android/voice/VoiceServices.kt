package dev.intentapp.android.voice

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.compose.runtime.staticCompositionLocalOf
import dev.intentapp.android.BuildConfig

/** Null hides dictation. Tests provide a fake microphone, transcriber and permission. */
val LocalVoiceServices = staticCompositionLocalOf<VoiceServices?> { null }

class VoiceServices(
    val model: VoiceModelStore,
    val newCapture: () -> VoiceCapture,
    val requestPermission: (suspend () -> Boolean)? = null
) {
    companion object {
        // The model needs about 1 GB while it runs. Phones sold with 6 GB report less than that.
        private const val MINIMUM_MEMORY_BYTES = 5_000_000_000L
        private var instance: VoiceServices? = null

        /** Shared by the whole process, so a model download survives activity recreation. */
        fun get(context: Context): VoiceServices? {
            if (!isSupported(context)) return null
            return instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun isSupported(context: Context): Boolean {
            val memory = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
            return Build.SUPPORTED_ABIS.firstOrNull() in BuildConfig.VOICE_ABIS.split(",") &&
                memory.totalMem >= MINIMUM_MEMORY_BYTES &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        }

        private fun create(context: Context): VoiceServices {
            val model = VoiceModelStore(NemotronTranscriber(context))
            context.registerComponentCallbacks(UnloadOnTrim(model))
            return VoiceServices(model, { VoiceRecorder(context) })
        }
    }

    /** The system also trims memory when the app goes to the background. */
    private class UnloadOnTrim(private val model: VoiceModelStore) : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) = model.unload()

        @Deprecated("Android calls this on low memory")
        override fun onLowMemory() = model.unload()

        override fun onConfigurationChanged(configuration: Configuration) = Unit
    }
}
