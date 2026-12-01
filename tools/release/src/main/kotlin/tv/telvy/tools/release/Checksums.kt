package tv.telvy.tools.release

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/**
 * packaging AC-10: `SHA256SUMS` in `sha256sum`/`shasum -a 256 -c` format (`<hex>  <name>`), sorted by file name.
 * Lists every regular, non-hidden file of the directory except itself and the update manifest + signature, which
 * are created later and authenticate themselves.
 */
internal class Checksums(private val env: ReleaseEnvironment) {
    fun run(args: List<String>) {
        val options = Options.parse(args, setOf("dir", "out", "verify"))
        val dir = env.workingDir.resolve(options.required("dir"))
        if (!Files.isDirectory(dir)) fail("not a directory: $dir")
        val out = options.optional("out")
        val verify = options.optional("verify")
        when {
            out != null && verify == null -> write(dir, env.workingDir.resolve(out))
            out == null && verify != null -> verify(dir, env.workingDir.resolve(verify))
            else -> usageError("give exactly one of --out or --verify")
        }
    }

    private fun write(dir: Path, out: Path) {
        val text = render(dir, excluded = setOf(out.fileName.toString()))
        Files.writeString(out, text)
        env.stdout.print(text)
    }

    private fun verify(dir: Path, sums: Path) {
        if (!Files.isRegularFile(sums)) fail("missing: $sums")
        val listed = parse(Files.readString(sums))
        val expected = files(dir, excluded = setOf(sums.fileName.toString())).map { it.name }
        if (listed.keys.toList() != expected) fail("${sums.fileName} does not list exactly the files of $dir")
        listed.forEach { (name, hash) ->
            if (sha256(dir.resolve(name)) != hash) fail("SHA-256 mismatch: $name")
            env.stdout.println("$name: OK")
        }
    }

    internal companion object {
        const val FileName = "SHA256SUMS"
        private val Excluded = setOf("telvy-update.json", "telvy-update.json.sig")
        private val Line = Regex("""([0-9a-f]{64})  ([A-Za-z0-9._-]+)""")

        fun files(dir: Path, excluded: Set<String>): List<Path> = Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && !it.name.startsWith(".") }
                .filter { it.name !in excluded && it.name !in Excluded && it.name != FileName }
                .toList()
        }.sortedBy { it.name }

        fun render(dir: Path, excluded: Set<String> = emptySet()): String =
            files(dir, excluded).joinToString("") { "${sha256(it)}  ${it.name}\n" }

        /** Parses `SHA256SUMS` into name → hash, in file order; fails on any malformed or duplicate line. */
        fun parse(text: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            text.lines().filter { it.isNotEmpty() }.forEach { line ->
                val match = Line.matchEntire(line) ?: fail("malformed $FileName line")
                val (hash, name) = match.destructured
                if (result.put(name, hash) != null) fail("duplicate $FileName entry: $name")
            }
            return result
        }
    }
}
