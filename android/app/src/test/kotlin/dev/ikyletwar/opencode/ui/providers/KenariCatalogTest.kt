package dev.ikyletwar.opencode.ui.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KenariCatalogTest {

    @Test
    fun `free models sort first and are not required to have a key`() {
        val json = """
            {"data":[
              {"id":"paid","name":"Paid","context_length":1000,"reasoning":true,"tool_call":true,
               "pricing":{"free":false},"endpoints":["chat"]},
              {"id":"free:free","name":"Free","context_length":2000,"reasoning":true,"tool_call":true,
               "pricing":{"free":true},"endpoints":["chat"]},
              {"id":"image","name":"Image","pricing":{},"endpoints":["images"]}
            ]}
        """.trimIndent()

        val catalog = KenariCatalog.parse(json)
        assertEquals(listOf("free:free", "paid"), catalog.models.map { it.id })
        assertTrue(catalog.models.first().free)
        assertEquals(2000L, catalog.models.first().context)
    }

    @Test
    fun `an id ending in free is free even without a pricing block`() {
        val catalog = KenariCatalog.parse(
            """{"data":[{"id":"model:free","name":"M","endpoints":["chat"]}]}""",
        )
        assertTrue(catalog.models.single().free)
    }
}
