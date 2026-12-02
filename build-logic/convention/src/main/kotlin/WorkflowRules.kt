import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

/**
 * release-ci §3.9 / AC-1: the structural rules every file in `.github/workflows/` must satisfy (there is no PR CI, so
 * `checkWorkflows` in `prePr` is the only check). [check] returns one message per violation, empty when the file
 * passes.
 */
object WorkflowRules {
    /** The only trigger: a workflow never runs on pull requests, pushes, schedules or other workflows. */
    const val ALLOWED_TRIGGER = "workflow_dispatch"

    /** The only job that may hold `contents: write`. */
    const val PUBLISH_JOB = "publish"

    /** The only job that may use the `release` environment (and so the only job with secrets). */
    const val SIGN_JOB = "sign"
    const val RELEASE_ENVIRONMENT = "release"

    private val PinnedAction = Regex("""actions/[A-Za-z0-9._-]+@[0-9a-f]{40}""")
    private val Expression = Regex("""\$\{\{(.*?)}}""", RegexOption.DOT_MATCHES_ALL)
    private val SecretsReference = Regex("""\bsecrets\b""")
    private val DebugVariables = listOf("ACTIONS_STEP_DEBUG", "ACTIONS_RUNNER_DEBUG")

    fun check(name: String, text: String): List<String> {
        val root = runCatching { Load(LoadSettings.builder().build()).loadFromString(text) }
            .getOrElse { return listOf("$name: not valid YAML (${it.message?.lineSequence()?.firstOrNull()})") }
        if (root !is Map<*, *>) return listOf("$name: not a workflow (top level is not a mapping)")
        val problems = mutableListOf<String>()
        fun problem(message: String) {
            problems += "$name: $message"
        }

        checkTriggers(root["on"], ::problem)
        val permissions = root["permissions"]
        if (permissions !is Map<*, *> || permissions.isNotEmpty()) problem("top-level `permissions: {}` is required")
        if (root.containsKey("env")) checkNoSecrets(root["env"], "the workflow `env:`", ::problem)
        DebugVariables.filter { it in text }.forEach { problem("$it must never be set") }

        val jobs = root["jobs"] as? Map<*, *>
        if (jobs.isNullOrEmpty()) problem("no jobs")
        jobs.orEmpty().forEach { (id, job) -> checkJob(id.toString(), job as? Map<*, *> ?: emptyMap<Any, Any>(), ::problem) }
        return problems
    }

    private fun checkTriggers(on: Any?, problem: (String) -> Unit) {
        val triggers = when (on) {
            is String -> listOf(on)
            is List<*> -> on.map { it.toString() }
            is Map<*, *> -> on.keys.map { it.toString() }
            else -> emptyList()
        }
        if (triggers.isEmpty()) problem("no trigger (`on:`)")
        triggers.filter { it != ALLOWED_TRIGGER }
            .forEach { problem("trigger `$it` is not allowed: only `$ALLOWED_TRIGGER` (no CI on pull requests)") }
    }

    private fun checkJob(id: String, job: Map<*, *>, problem: (String) -> Unit) {
        checkPermissions(id, job["permissions"], problem)
        val environment = when (val value = job["environment"]) {
            is Map<*, *> -> value["name"]?.toString()
            null -> null
            else -> value.toString()
        }
        if (environment == RELEASE_ENVIRONMENT && id != SIGN_JOB) {
            problem("job `$id`: `environment: $RELEASE_ENVIRONMENT` is allowed only in job `$SIGN_JOB`")
        }
        job["uses"]?.let { problem("job `$id`: reusable workflows are not allowed (`uses: $it`)") }
        for (key in job.keys.map { it.toString() }.filter { it != "steps" }) {
            checkNoSecrets(job[key], "job `$id` `$key:`", problem)
        }
        val steps = job["steps"] as? List<*> ?: emptyList<Any>()
        steps.forEachIndexed { index, raw ->
            val step = raw as? Map<*, *> ?: emptyMap<Any, Any>()
            val label = "job `$id` step ${step["name"] ?: index + 1}"
            val hasSecrets = containsSecrets(step["env"])
            if (hasSecrets && environment != RELEASE_ENVIRONMENT) {
                problem("$label: secrets are allowed only in a job with `environment: $RELEASE_ENVIRONMENT`")
            }
            step.keys.map { it.toString() }.filter { it != "env" }
                .forEach { key -> checkNoSecrets(step[key], "$label `$key:`", problem) }
            checkStep(label, step, problem)
        }
    }

    private fun checkPermissions(id: String, permissions: Any?, problem: (String) -> Unit) {
        when (permissions) {
            null -> problem("job `$id`: explicit `permissions:` are required")
            is Map<*, *> -> permissions.forEach { (scope, level) ->
                val allowed = level == "read" || level == "none" ||
                    (scope == "contents" && level == "write" && id == PUBLISH_JOB)
                if (!allowed) {
                    val where = if (scope == "contents" && level == "write") " outside job `$PUBLISH_JOB`" else ""
                    problem("job `$id`: `$scope: $level` is not allowed$where")
                }
            }
            else -> problem("job `$id`: `permissions: $permissions` is not allowed (grant scopes one by one)")
        }
    }

    private fun checkStep(label: String, step: Map<*, *>, problem: (String) -> Unit) {
        val uses = step["uses"]?.toString()
        val with = step["with"] as? Map<*, *> ?: emptyMap<Any, Any>()
        if (uses != null) {
            val action = uses.substringBefore('@')
            if (!PinnedAction.matches(uses)) {
                problem("$label: `uses: $uses` must be a GitHub-owned action pinned by full commit SHA")
            }
            if (action == "actions/cache" || action.startsWith("actions/cache/")) problem("$label: no caches")
            if (action == "actions/checkout" && with["persist-credentials"]?.toString() != "false") {
                problem("$label: actions/checkout needs `persist-credentials: false`")
            }
            if (action == "actions/upload-artifact" && with["retention-days"]?.toString() != "1") {
                problem("$label: actions/upload-artifact needs `retention-days: 1`")
            }
        }
        if (with.keys.any { it.toString().startsWith("cache") }) problem("$label: no `cache` input (no caches)")
        val run = step["run"]?.toString()
        if (run != null && "\${{" in run) {
            problem("$label: no `\${{ … }}` inside `run:` (pass values through `env:`)")
        }
    }

    private fun checkNoSecrets(value: Any?, where: String, problem: (String) -> Unit) {
        if (containsSecrets(value)) problem("$where: secrets are allowed only in a step's `env:`")
    }

    private fun containsSecrets(value: Any?): Boolean = when (value) {
        is Map<*, *> -> value.entries.any { containsSecrets(it.key) || containsSecrets(it.value) }
        is List<*> -> value.any(::containsSecrets)
        is String -> Expression.findAll(value).any { SecretsReference.containsMatchIn(it.groupValues[1]) }
        else -> false
    }
}
