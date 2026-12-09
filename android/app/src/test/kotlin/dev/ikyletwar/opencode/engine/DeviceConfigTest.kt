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
    fun `prefix permissions merge without dropping each other or user rules`() {
        val home = home()
        File(home, "opencode").mkdirs()
        file(home).writeText(
            """{"permissions":[{"action":"bash","resource":"*","effect":"deny"}]}""",
        )
        val store = EngineConfigStore(home)

        store.setPermission("android_*", true)
        store.setPermission("android_ui_*", true)
        store.setPermission("code_*", true)
        val rules = JSONObject(file(home).readText()).getJSONArray("permissions")
        val actions = (0 until rules.length()).map { rules.getJSONObject(it).getString("action") }
        assertEquals(listOf("bash", "android_*", "android_ui_*", "code_*"), actions)

        store.setPermission("code_*", false)
        val after = JSONObject(file(home).readText()).getJSONArray("permissions")
        assertEquals(
            listOf("bash", "android_*", "android_ui_*"),
            (0 until after.length()).map { after.getJSONObject(it).getString("action") },
        )
    }

    @Test
    fun `root permission is never auto-allowed`() {
        val home = home()
        val store = EngineConfigStore(home)
        try {
            store.setPermission("root_*", true)
            org.junit.Assert.fail("root_* must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("root"))
        }
        // No config file should have been written by the rejected call.
        assertTrue(!file(home).exists())
    }

    @Test
    fun `default model uses the engine's providerID model shape`() {
        val store = EngineConfigStore(home)
        store.setDefaultModel("kenari", "deepseek-v4-1-flash")

        val model = JSONObject(file(home).readText()).getJSONObject("model")
        assertEquals("kenari", model.getString("providerID"))
        assertEquals("deepseek-v4-1-flash", model.getString("model"))
    }
}
