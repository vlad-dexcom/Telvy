package tv.telvy.tools.release

import kotlin.test.Test
import kotlin.test.assertEquals

class ExecTest {
    /**
     * A process that exits without reading its input (hdiutil failing fast under load) returns its exit code and
     * output; the broken pipe of the input write must not replace them (DmgCheck retries on the output).
     */
    @Test
    fun aProcessThatIgnoresItsInputStillReportsItsResult() {
        // More than a pipe buffer, so the write cannot complete before the process has exited.
        val result = exec(listOf("sh", "-c", "echo busy; exit 3"), input = "Y\n".repeat(1 shl 20))
        assertEquals(3, result.exitCode)
        assertEquals("busy\n", result.output)
    }
}
