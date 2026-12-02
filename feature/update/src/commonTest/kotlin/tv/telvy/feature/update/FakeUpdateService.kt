package tv.telvy.feature.update

import kotlinx.coroutines.flow.MutableStateFlow
import tv.telvy.data.updater.AppVersion
import tv.telvy.data.updater.ReleaseInfo
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState

/** Records every call; tests drive [state] directly. */
class FakeUpdateService(initial: UpdateState = UpdateState.Idle) : UpdateService {
    override val state = MutableStateFlow(initial)
    val checks = mutableListOf<Boolean>()
    val skipped = mutableListOf<AppVersion>()
    var downloads = 0
    var installs = 0
    var cancels = 0
    var permissionSettingsOpened = 0
    var permissionSettingsAvailable = true

    /** When set, check(), download() and install() throw it after recording the call. */
    var failure: Exception? = null

    override suspend fun check(userInitiated: Boolean) {
        checks += userInitiated
        failure?.let { throw it }
    }

    override suspend fun download() {
        downloads++
        failure?.let { throw it }
    }

    override suspend fun install() {
        installs++
        failure?.let { throw it }
    }

    override fun cancel() {
        cancels++
    }

    override suspend fun skip(version: AppVersion) {
        skipped += version
    }

    override fun openInstallPermissionSettings(): Boolean {
        permissionSettingsOpened++
        return permissionSettingsAvailable
    }
}

val sampleRelease = ReleaseInfo(version = AppVersion(1, 4, 0), notes = "Bug fixes.", sizeBytes = 52_428_800)
