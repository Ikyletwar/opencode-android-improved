package dev.ikyletwar.opencode.engine

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceConfigTest {

    @JvmField
    @Rule
    val temp: TemporaryFolder = TemporaryFolder()

    private fun home(): File = temp.newFolder("config-home")
    private fun file(home: File) = File(home, "opencode/opencode.json")

    @Test
    fun `instructions are written once and merged with existing paths`() {
        val home = home()
        File(home, "opencode").mkdirs()
        file(home).writeText("""{"instructions":["/keep.md"]}""")

        val store = EngineConfigStore(home)
        val installed = store.installInstructions("android-device.md", "hello")
        store.installInstructions("android-device.md", "hello")

        assertTrue(installed.isFile)
        assertEquals("hello", installed.readText())
        val list = JSONObject(file(home).readText()).getJSONArray("instructions")
        assertEquals(listOf("/keep.md", installed.absolutePath), (0 until list.length()).map { list.getString(it) })
    }

    @Test
    fun `device permission is added and removed without touching other rules`() {
        val home = home()
        File(home, "opencode").mkdirs()
        file(home).writeText(
            """{"permissions":[{"action":"bash","resource":"*","effect":"deny"}]}""",
        )
        val store = EngineConfigStore(home)

        store.setDevicePermissions(true)
        val added = JSONObject(file(home).readText()).getJSONArray("permissions")
        assertEquals(2, added.length())
        assertEquals("android_*", added.getJSONObject(1).getString("action"))

        store.setDevicePermissions(false)
        val removed = JSONObject(file(home).readText()).getJSONArray("permissions")
        assertEquals(1, removed.length())
        assertEquals("bash", removed.getJSONObject(0).getString("action"))
    }

    @Test
    fun `default model uses the engine's providerID model shape`() {
        val home = home()
        val store = EngineConfigStore(home)
        store.setDefaultModel("kenari", "deepseek-v4-1-flash")

        val model = JSONObject(file(home).readText()).getJSONObject("model")
        assertEquals("kenari", model.getString("providerID"))
        assertEquals("deepseek-v4-1-flash", model.getString("model"))
    }
}
