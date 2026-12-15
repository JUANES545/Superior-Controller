package com.example.superiorcontroller.control

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlContractTest {
    @Test
    fun discoveryDoesNotActivateControlOrExposeSettings() {
        assertNull(ControlSession.active)
        val capabilities = capabilities()
        assertEquals(setOf("version", "tools"), capabilities.keys().asSequence().toSet())
        assertEquals(VERSION, capabilities.getInt("version"))
        assertNull(ControlSession.active)
    }

    @Test
    fun validateWireTypesAndRangeEdges() {
        val schema = catalog.getValue("combo").schema
        validate(schema, readRequest("""{"ms":5000,"left":{"x":-1,"y":1},"rt":0.25,"lt":0}"""))
        for (invalid in listOf("""{"ms":5001}""", """{"ms":8,"lt":false}""",
            """{"ms":8,"rt":-0.1}""", """{"ms":8,"left":{"x":0}}""",
            """{"ms":8,"buttons":[]}""", """{"ms":8,"buttons":["A","A"]}""")) {
            assertThrows(CommandError::class.java) { validate(schema, readRequest(invalid)) }
        }
    }

    @Test
    fun everyToolHasOneExecutableClosedSchema() {
        val tools = capabilities().getJSONArray("tools")
        val names = (0 until tools.length()).map { index ->
            val tool = tools.getJSONObject(index)
            val name = tool.getString("name")
            assertTrue(name.matches(Regex("[a-z][a-z0-9_]{0,63}")))
            val schema = tool.getJSONObject("inputSchema")
            assertThrows(CommandError::class.java) { validate(schema, JSONObject().put("unexpected", true)) }
            name
        }
        assertEquals(catalog.keys.toList(), names)
        assertEquals(buttons.size, buttons.values.distinct().size)
        buttons.keys.forEach { validate(catalog.getValue("hold").schema, JSONObject().put("button", it)) }
    }

    @Test
    fun validateEntireSequenceBeforeDispatch() {
        val schema = catalog.getValue("sequence").schema
        validate(schema, readRequest("""{"steps":[{"buttons":["A","UP"],"ms":50},{"ms":8}]}"""))
        for (bad in listOf(
            """{"ms":0}""", """{"ms":1.5}""", """{"ms":"100"}""",
            """{"ms":50,"buttons":["A","A"]}""", """{"ms":50,"buttons":["UNKNOWN"]}""",
            """{"ms":50,"left":{"x":-1.01,"y":0}}""", """{"ms":50,"rt":2}"""
        )) {
            assertThrows(CommandError::class.java) {
                validate(schema, readRequest("""{"steps":[{"ms":20},$bad]}"""))
            }
        }
    }

    @Test
    fun rejectEscalationMissingConfirmationAndDuplicateKeys() {
        for (key in listOf("rootDiagnostics", "adb", "remember", "remembered", "timing", "logging", "shell")) {
            assertThrows(CommandError::class.java) {
                validate(catalog.getValue("configure").schema, JSONObject().put(key, true))
            }
        }
        val schema = catalog.getValue("delete_recording").schema
        for (data in listOf("""{"id":"x"}""", """{"id":"x","confirm":false}""",
            """{"id":"../x","confirm":true}""", """{"id":"x","id":"y","confirm":true}""")) {
            assertThrows(CommandError::class.java) { validate(schema, readRequest(data)) }
        }
        assertThrows(SecurityException::class.java) { ControlProvider().call("invoke", "", null) }
    }
}
