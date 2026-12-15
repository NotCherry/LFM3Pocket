package com.notcherry.lfm3pocket

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class McpToolProviderCoroutinesTest {
    @Test
    fun serializeAndDeserializeRoundTripsTypedConfigAndLegacyJson() {
        val tool = McpServerConfig.ToolDef(
            name = "create_note",
            description = "Creates a note",
            parameterKeys = listOf("title", "body"),
            inputSchemaJson = "{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\"}}}",
            annotations = McpServerConfig.ToolAnnotations(
                destructiveHint = true,
                readOnlyHint = false,
                idempotentHint = false,
                openWorldHint = true,
            ),
        )
        val server = McpServerConfig(
            id = "obsidian",
            label = "Obsidian Vault",
            url = "https://mcp.example.com/mcp",
            bearerToken = "secret-token",
            enabled = true,
            allowLanHttp = false,
            cachedTools = listOf(tool),
        )

        val encoded = McpServerConfig.serializeList(listOf(server))
        val decoded = McpServerConfig.deserializeList(encoded)

        assertEquals(1, decoded.size)
        assertEquals("obsidian", decoded[0].id)
        assertEquals("Obsidian Vault", decoded[0].label)
        assertEquals("secret-token", decoded[0].bearerToken)
        assertEquals(1, decoded[0].cachedTools.size)
        assertTrue(decoded[0].cachedTools[0].annotations.destructiveHint)
        assertTrue(decoded[0].cachedTools[0].annotations.openWorldHint)
        assertFalse(decoded[0].cachedTools[0].annotations.readOnlyHint)

        // Legacy payload missing hint fields and unknown extra key must still deserialize cleanly.
        val legacyJson =
            """[{"id":"home","label":"Home","url":"http://192.168.1.5:8080/mcp","token":"",""" +
                """"enabled":true,"allowLanHttp":true,"unknownExtra":123,""" +
                """"tools":[{"name":"ping","description":"Ping","schema":"{}","keys":["host"]}]}]"""
        val fromLegacy = McpServerConfig.deserializeList(legacyJson)
        assertEquals(1, fromLegacy.size)
        assertEquals("ping", fromLegacy[0].cachedTools[0].name)
        assertFalse(fromLegacy[0].cachedTools[0].annotations.destructiveHint)
    }

    @Test
    fun syncServerAsyncAndExecuteAsyncRunOnSuppliedDispatcher() = runTest {
        var stored = "[]"
        val dispatcher = StandardTestDispatcher(testScheduler)
        val discovered = listOf(
            McpServerConfig.ToolDef(
                name = "sum",
                description = "Add numbers",
                parameterKeys = listOf("a", "b"),
                inputSchemaJson = """{"type":"object","properties":{"a":{"type":"integer"},"b":{"type":"integer"}}}""",
            ),
        )
        var capturedArgs: Map<String, Any?> = emptyMap()
        val caller = object : McpToolProvider.Caller {
            override fun listTools(server: McpServerConfig): List<McpServerConfig.ToolDef> = discovered
            override fun callTool(
                server: McpServerConfig,
                remoteToolName: String,
                arguments: Map<String, Any?>,
            ): AndroidActionExecutor.ActionResult {
                capturedArgs = arguments
                return AndroidActionExecutor.ActionResult(true, "OK", "sum=7")
            }
        }
        val provider = McpToolProvider({ stored }, { stored = it }, caller)
        provider.addOrReplace(
            McpServerConfig("calc", "Calc", "https://calc.example.com/mcp", "", true, false, emptyList()),
        )

        val tools = provider.syncServerAsync("calc", dispatcher)
        assertEquals(1, tools.size)
        assertTrue(provider.supportsTool("mcp.calc.sum"))

        val result = provider.executeAsync("mcp.calc.sum", mapOf("a" to "3", "b" to "4"), dispatcher)
        assertTrue(result.succeeded)
        assertEquals("sum=7", result.message)
        assertEquals(3L, capturedArgs["a"])
        assertEquals(4L, capturedArgs["b"])
    }

    @Test
    fun executeAsyncReturnsFailureActionResultOnIoException() = runTest {
        var stored = "[]"
        val dispatcher = StandardTestDispatcher(testScheduler)
        val caller = object : McpToolProvider.Caller {
            override fun listTools(server: McpServerConfig): List<McpServerConfig.ToolDef> = emptyList()
            override fun callTool(
                server: McpServerConfig,
                remoteToolName: String,
                arguments: Map<String, Any?>,
            ): AndroidActionExecutor.ActionResult = throw IOException("Connection refused")
        }
        val provider = McpToolProvider({ stored }, { stored = it }, caller)
        provider.addOrReplace(
            McpServerConfig(
                id = "srv",
                label = "Srv",
                url = "https://srv.example.com/mcp",
                bearerToken = "",
                enabled = true,
                allowLanHttp = false,
                cachedTools = listOf(McpServerConfig.ToolDef("op", "Op", emptyList(), "{}")),
            ),
        )

        val result = provider.executeAsync("mcp.srv.op", emptyMap(), dispatcher)
        assertFalse(result.succeeded)
        assertEquals("MCP_CALL_FAILED", result.status)
        assertTrue(result.message?.contains("Connection refused") == true)
    }
}
