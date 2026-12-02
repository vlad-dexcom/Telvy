import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * release-ci AC-1: the real `release.yml` passes [WorkflowRules]; fixture workflows (the real file with one rule
 * broken each) fail with exactly that rule.
 */
class WorkflowRulesTest {
    private val workflow = File("../../.github/workflows/release.yml").readText()
    private val checkoutSha = "3d3c42e5aac5ba805825da76410c181273ba90b1"

    /** The real workflow with [old] replaced by [new]; [old] must occur. */
    private fun fixture(old: String, new: String): String {
        assertTrue(old in workflow, "fixture anchor not found: $old")
        return workflow.replaceFirst(old, new)
    }

    private fun assertOneProblem(text: String, expected: String) {
        val problems = WorkflowRules.check("fixture.yml", text)
        assertEquals(1, problems.size, problems.joinToString("\n"))
        assertTrue(expected in problems.single(), problems.single())
    }

    @Test
    fun ac1ReleaseWorkflowPasses() {
        assertEquals(emptyList(), WorkflowRules.check("release.yml", workflow))
        File("../../.github/workflows").listFiles()!!.forEach {
            assertEquals(emptyList(), WorkflowRules.check(it.name, it.readText()))
        }
    }

    @Test
    fun ac1PullRequestTriggerFails() {
        assertOneProblem(fixture("on:\n  workflow_dispatch:", "on:\n  pull_request:\n  workflow_dispatch:"), "trigger `pull_request`")
        assertOneProblem(fixture("on:\n  workflow_dispatch:", "on:\n  pull_request_target:\n  workflow_dispatch:"), "pull_request_target")
        assertOneProblem(fixture("on:\n  workflow_dispatch:", "on:\n  push:\n  workflow_dispatch:"), "trigger `push`")
    }

    @Test
    fun ac1TagPinnedActionFails() {
        assertOneProblem(fixture("actions/checkout@$checkoutSha # v7.0.1", "actions/checkout@v7.0.1"), "pinned by full commit SHA")
    }

    @Test
    fun ac1ThirdPartyActionFails() {
        val third = "gradle/actions/setup-gradle@${"a".repeat(40)}"
        assertOneProblem(fixture("actions/checkout@$checkoutSha # v7.0.1", third), "GitHub-owned action")
    }

    @Test
    fun ac1ContentsWriteOutsidePublishFails() {
        val android = "  android:\n    name: Android APK (unsigned)\n    needs: preflight\n    runs-on: ubuntu-24.04\n" +
            "    timeout-minutes: 60\n    permissions:\n      contents: read"
        assertOneProblem(fixture(android, android.replace("contents: read", "contents: write")), "outside job `publish`")
        assertOneProblem(fixture("permissions: {}\n\nconcurrency", "permissions: write-all\n\nconcurrency"), "top-level")
    }

    @Test
    fun ac1SecretOutsideSignFails() {
        val step = "      - name: Check the Gradle wrapper\n        run: tools/release/ci/check-gradle-wrapper.sh\n"
        val leaking = "      - name: Check the Gradle wrapper\n        env:\n" +
            "          K: \${{ secrets.TELVY_UPDATE_KEY_B64 }}\n        run: tools/release/ci/check-gradle-wrapper.sh\n"
        assertOneProblem(fixture(step, leaking), "only in a job with `environment: release`")
        // The release environment only in `sign`, and secrets only in a step's env (never `with:`/job env).
        assertOneProblem(
            fixture("    timeout-minutes: 15\n    permissions: {}", "    timeout-minutes: 15\n    environment: release\n    permissions: {}"),
            "only in job `sign`",
        )
        assertOneProblem(
            fixture("    env:\n      VERSION:", "    env:\n      K: \${{ secrets.K }}\n      VERSION:"),
            "only in a step's `env:`",
        )
    }

    @Test
    fun ac1ExpressionInsideRunFails() {
        assertOneProblem(
            fixture("echo \"Release v\$version", "echo \"Release \${{ github.ref_name }} v\$version"),
            "inside `run:`",
        )
    }

    @Test
    fun ac1CacheFails() {
        val cache = "      - name: Cache\n        uses: actions/cache@${"b".repeat(40)} # v5\n        with:\n" +
            "          path: ~/.gradle\n          key: gradle\n"
        assertOneProblem(fixture("      - name: Check the Gradle wrapper\n", cache + "      - name: Check the Gradle wrapper\n"), "no caches")
        assertOneProblem(fixture("          fetch-depth: 0\n", "          fetch-depth: 0\n          cache: true\n"), "no `cache` input")
        assertOneProblem(fixture("env:\n  # SDK", "env:\n  ACTIONS_STEP_DEBUG: true\n  # SDK"), "ACTIONS_STEP_DEBUG")
    }

    @Test
    fun ac1MissingPersistCredentialsFails() {
        assertOneProblem(fixture("          persist-credentials: false\n", ""), "persist-credentials: false")
    }

    @Test
    fun ac1MissingRetentionDaysFails() {
        assertOneProblem(fixture("          retention-days: 1\n", ""), "retention-days: 1")
    }

    @Test
    fun ac2LintersAreFoundOnPathOrReportedWithAnInstallHint() {
        val bin = kotlin.io.path.createTempDirectory("bin").toFile()
        val tool = File(bin, "actionlint").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        assertEquals(tool, CheckWorkflowsTask.findExecutable("actionlint", "/nonexistent:${bin.path}"))
        assertNull(CheckWorkflowsTask.findExecutable("zizmor", bin.path))
        val hint = CheckWorkflowsTask.missingHint(assertNotNull(CheckWorkflowsTask.LINTERS.find { it.executable == "zizmor" }))
        assertTrue("brew install zizmor" in hint && "mandatory" in hint, hint)
        bin.deleteRecursively()
    }
}
