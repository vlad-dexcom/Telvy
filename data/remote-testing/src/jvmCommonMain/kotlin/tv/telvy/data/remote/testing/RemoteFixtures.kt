package tv.telvy.data.remote.testing

/** Fixtures under `fixtures/lounge` and `fixtures/dial` (§3.10; see `fixtures/README.md`). */
public object RemoteFixtures {
    public fun lounge(name: String): String = read("fixtures/lounge/$name")

    public fun dial(name: String): String = read("fixtures/dial/$name")

    private fun read(path: String): String =
        checkNotNull(RemoteFixtures::class.java.classLoader?.getResource(path)) { "Missing fixture $path" }.readText()
}
