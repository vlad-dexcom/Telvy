package tv.telvy.feature.remote

/** Test tags of the remote-control UI. */
internal object RemoteTags {
    const val PROMPT = "remote_prompt"
    const val PROMPT_TITLE = "remote_prompt_title"
    const val PROMPT_WARNING = "remote_prompt_warning"
    const val ALLOW = "remote_prompt_allow"
    const val DENY = "remote_prompt_deny"
    const val NOTICE = "remote_notice"
    const val LINK_CODE = "remote_link_code"
    const val LINK_LOADING = "remote_link_loading"
    const val LINK_ERROR = "remote_link_error"
    const val LINK_RETRY = "remote_link_retry"
    const val LINK_BACK = "remote_link_back"
    const val SETTINGS_TOGGLE = "remote_settings_toggle"
    const val SETTINGS_DISCOVERY = "remote_settings_discovery"
    const val SETTINGS_LINK_CODE = "remote_settings_link_code"
    const val SETTINGS_RESET = "remote_settings_reset"
    const val STORAGE = "remote_settings_storage"
    const val STATUS = "remote_settings_status"
    const val TAINTED = "remote_settings_tainted"

    fun connected(id: String): String = "remote_connected_$id"

    fun forget(id: String): String = "remote_forget_$id"
}
