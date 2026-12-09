package dev.ikyletwar.opencode.ui.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayCatalogTest {

    @Test
    fun `tokenportal keeps only models in the unlimited whitelist`() {
        val json = """
            {"data":[
              {"id":"deepseek-v4.1-flash-unli","name":"Deepseek V4.1 Flash Unli","context_length":512000,
               "capabilities":["reasoning","tools","vision"]},
              {"id":"gpt-5.6-sol","name":"GPT 5.6 Sol","context_length":1048576,
               "capabilities":["reasoning","tools"]},
              {"id":"deepseek-v4.1-flash","name":"DeepSeek V4.1 Flash","context_length":1048576,
               "capabilities":["reasoning","tools"]}
            ]}
        """.trimIndent()

        val models = GatewayCatalog.parse(GatewayCatalog.TOKENPORTAL, json)
        assertEquals(listOf("deepseek-v4.1-flash-unli"), models.map { it.id })
        assertEquals(512000L, models.single().context)
        assertTrue(models.single().reasoning)
        assertTrue(models.single().tools)
    }

    @Test
    fun `appverse keeps every model the endpoint returns`() {
        val json = """
            {"data":[
              {"id":"appverse3/DeepSeek-V4.1-Flash","name":"DeepSeek V4.1 Flash","context_length":1048576,
               "supports_reasoning":true,"capabilities":["tools"]},
              {"id":"tokenplan/glm-5.3-flash","name":"GLM 5.3 Flash","context_window":1048576}
            ]}
        """.trimIndent()

        val models = GatewayCatalog.parse(GatewayCatalog.APPVERSE, json)
        assertEquals(2, models.size)
        assertTrue(models.any { it.id == "appverse3/DeepSeek-V4.1-Flash" && it.reasoning && it.tools })
    }

    @Test
    fun `the unlimited whitelist has exactly nineteen unique ids`() {
        assertEquals(19, GatewayCatalog.UNLIMITED_MODEL_IDS.size)
        assertEquals(19, GatewayCatalog.UNLIMITED_MODEL_IDS.toSet().size)
    }
}
