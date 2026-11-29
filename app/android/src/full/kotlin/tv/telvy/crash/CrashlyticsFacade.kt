package tv.telvy.crash

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics

/** Thin seam over FirebaseCrashlytics so host tests run without Firebase. */
internal interface CrashlyticsFacade {
    fun setCollectionEnabled(enabled: Boolean)

    fun deleteUnsentReports()

    fun recordException(throwable: Throwable)

    fun setCustomKey(key: String, value: String)
}

/** Returns null when FirebaseApp.getApps(context) is empty (no google-services.json) → capability Unavailable. */
internal fun firebaseCrashlyticsFacade(context: Context): CrashlyticsFacade? {
    if (FirebaseApp.getApps(context).isEmpty()) return null
    val crashlytics = FirebaseCrashlytics.getInstance()
    return object : CrashlyticsFacade {
        override fun setCollectionEnabled(enabled: Boolean) = crashlytics.setCrashlyticsCollectionEnabled(enabled)

        override fun deleteUnsentReports() = crashlytics.deleteUnsentReports()

        override fun recordException(throwable: Throwable) = crashlytics.recordException(throwable)

        override fun setCustomKey(key: String, value: String) = crashlytics.setCustomKey(key, value)
    }
}
