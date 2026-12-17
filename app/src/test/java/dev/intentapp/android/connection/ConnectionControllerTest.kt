package dev.intentapp.android.connection

import dev.intent.core.protocol.JsonRpcMessage
import dev.intent.core.protocol.WebSocketUpgradeException
import dev.intent.core.protocol.WssTransport
import dev.intent.core.protocol.pairing.CredentialBytes
import dev.intent.core.protocol.pairing.CredentialStore
import dev.intent.core.protocol.pairing.ManualPairingInput
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intent.core.protocol.session.SessionTransport
import dev.intent.tailcat.TunnelClient
import dev.intent.tailcat.TunnelClientFactory
import dev.intent.tailcat.UnavailableTunnelClientFactory
import dev.intentapp.android.conversation.ConversationSendStore
import dev.intentapp.android.conversation.RpcConversationCommands
import dev.intentapp.android.conversation.SendStatus
import dev.intentapp.android.workspaces.RpcWorkspaceSession
import dev.intentapp.android.workspaces.WorkspaceStore
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionControllerTest {
    @Test
    fun `rejected pairing stops retrying and keeps saved connection for repair`() {
        val repository = repository()
        val saved = repository.add(payload())
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.select(saved.id)
            val transport = transports.next()
            transport.listener.onFailure(WebSocketUpgradeException(401))
            await { controller.state.value.error?.startsWith("Pairing token rejected.") == true }
            assertNull(controller.state.value.activeId)
            assertNull(controller.state.value.session)
            assertEquals(saved.payload, repository.list().single().payload)
        }
    }

    @Test
    fun `admission saves reported name and last connection time without changing credentials`() {
        val repository = repository()
        val saved = repository.add(payload())
        val transports = LinkedBlockingQueue<FakeTransport>()
        val report = JsonObject(mapOf("prettyHostname" to JsonPrimitive(" Studio Mac ")))
        controller(repository, transports, report).use { controller ->
            controller.select(saved.id)
            admit(transports.next(), "person-a")
            await {
                controller.state.value.connections.singleOrNull()?.metadata?.name ==
                    "Studio Mac"
            }
            val persisted = repository.list().single()
            assertEquals(saved.payload, persisted.payload)
            assertTrue(requireNotNull(persisted.metadata.lastConnectedAt) > 0L)
            controller.disconnect()
            await { controller.state.value.activeId == null }
            assertEquals(persisted.metadata, repository.list().single().metadata)
            controller.forget(saved.id)
            await { repository.list().isEmpty() }
        }
    }

    @Test
    fun `system status refreshes a saved name when host status has no name`() {
        val repository = repository()
        val saved = repository.add(payload())
        repository.select(saved.id)
        repository.updateMetadata(saved, ConnectionMetadata("Old shared name"))
        val transports = LinkedBlockingQueue<FakeTransport>()
        ConnectionController(repository, { connection, callback ->
            createConnectionSession(connection, callback) { listener ->
                FakeTransport(
                    listener,
                    hostStatus = JsonObject(
                        mapOf("collaborationName" to JsonPrimitive("New name"))
                    ),
                    nameStatus = JsonObject(emptyMap())
                ).also(transports::add)
            }
        }).use { controller ->
            controller.restore()
            admit(transports.next(), "person-a")
            await {
                controller.state.value.connections.singleOrNull()?.metadata?.name == "New name"
            }
            assertEquals("New name", repository.list().single().displayName)
        }
    }

    @Test
    fun `late name response cannot rename a newly selected connection`() {
        val repository = repository()
        val first = repository.add(payload())
        val second = repository.add(payload().copy(hosts = listOf("second.local")))
        val transports = LinkedBlockingQueue<FakeTransport>()
        ConnectionController(repository, { saved, callback ->
            createConnectionSession(saved, callback) { listener ->
                FakeTransport(listener, deferName = true).also(transports::add)
            }
        }).use { controller ->
            controller.select(first.id)
            val old = transports.next()
            admit(old, "person-a")
            val delayed = old.requests.next()
            assertEquals("host.status", delayed.method)
            controller.select(second.id)
            val next = transports.next()
            admit(next, "person-a")
            val currentName = next.requests.next()
            old.reply(delayed, JsonObject(mapOf("prettyHostname" to JsonPrimitive("Old Mac"))))
            next.reply(currentName, JsonObject(mapOf("prettyHostname" to JsonPrimitive("New Mac"))))
            await { controller.state.value.connections.any { it.metadata.name == "New Mac" } }
            assertNull(repository.list().first { it.id == first.id }.metadata.name)
            assertEquals("New Mac", repository.list().first { it.id == second.id }.metadata.name)
        }
    }

    @Test
    fun `deep link requires confirmation before persistence or connection`() {
        val repository = repository()
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.prepareLink(
                "intent://pair?host=desktop.local&port=443&token=secret&fp=${"AB".repeat(32)}"
            )
            await { controller.state.value.pending != null }
            assertTrue(repository.list().isEmpty())
            assertTrue(transports.isEmpty())
            controller.cancelPairing()
            await { controller.state.value.pending == null }
            assertTrue(repository.list().isEmpty())
            controller.prepareLink(
                "intent://pair?host=desktop.local&port=443&token=secret&fp=${"AB".repeat(32)}"
            )
            await { controller.state.value.pending != null }
            controller.confirmPairing()
            val transport = transports.poll(2, TimeUnit.SECONDS)!!
            admit(transport, "person-a")
            await { controller.state.value.session != null }
            assertEquals("Connected", controller.state.value.status)
            assertEquals(1, repository.list().size)
            assertFalse(controller.state.value.cacheScope!!.contains("secret"))
        }
    }

    @Test
    fun `encrypted records round trip and selected connection bootstraps after restart`() {
        val repository = repository()
        val saved = repository.add(payload())
        repository.select(saved.id)
        assertEquals(saved, repository.list().single())
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.restore()
            val server = transports.poll(2, TimeUnit.SECONDS)!!
            val hello = server.requests.poll(2, TimeUnit.SECONDS)!!
            assertEquals("client.hello", hello.method)
            assertEquals(
                JsonPrimitive("android-${saved.id}"),
                (hello.params as JsonObject)["clientId"]
            )
            server.reply(hello, JsonObject(emptyMap()))
            val principal = server.requests.poll(2, TimeUnit.SECONDS)!!
            assertEquals("principal.me", principal.method)
            assertNull(controller.state.value.session)
            server.reply(principal, JsonObject(mapOf("id" to JsonPrimitive("person-a"))))
            await { controller.state.value.session != null }
            assertEquals(
                connectionCacheScope(payload(), "person-a"),
                controller.state.value.cacheScope
            )
            controller.disconnect()
            await { controller.state.value.activeId == null }
            assertNull(repository.activeId())
            assertEquals(1, repository.list().size)
        }
    }

    @Test
    fun `switch rejects delayed principal reply from previous connection`() {
        val repository = repository()
        val first = repository.add(payload())
        val second = repository.add(payload().copy(hosts = listOf("second.local")))
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.select(first.id)
            val old = transports.poll(2, TimeUnit.SECONDS)!!
            old.reply(old.requests.poll(2, TimeUnit.SECONDS)!!, JsonObject(emptyMap()))
            val delayed = old.requests.poll(2, TimeUnit.SECONDS)!!
            controller.select(second.id)
            val next = transports.poll(2, TimeUnit.SECONDS)!!
            old.reply(delayed, JsonObject(mapOf("id" to JsonPrimitive("wrong-person"))))
            admit(next, "right-person")
            await { controller.state.value.session != null }
            assertEquals(second.id, controller.state.value.activeId)
            assertEquals(
                connectionCacheScope(second.payload, "right-person"),
                controller.state.value.cacheScope
            )
            controller.forget(second.id)
            await { controller.state.value.activeId == null }
            assertEquals(listOf(first), repository.list())
        }
    }

    @Test
    fun `tunnel only links explain unavailable builds and redact tokens`() {
        ConnectionController(
            repository(),
            tunnels = UnavailableTunnelClientFactory
        ).use { controller ->
            controller.prepareLink("intent://pair?port=443&token=SECRET&tc=tunnel")
            await { controller.state.value.error != null }
            assertNull(controller.state.value.pending)
            assertFalse(controller.state.value.error!!.contains("SECRET"))
            assertEquals(TUNNEL_UNAVAILABLE_MESSAGE, controller.state.value.error)
            assertNull(controller.state.value.session)
        }
    }

    @Test
    fun `pinned tunnel only pairing requires confirmation before admission`() {
        val repository = repository()
        val transports = LinkedBlockingQueue<FakeTransport>()
        val tunnels = object : TunnelClientFactory {
            override val available = true
            override fun createClient(token: String): TunnelClient = error("No probe with a pin")
        }
        ConnectionController(repository, { saved, callback ->
            createConnectionSession(saved, callback) { listener ->
                FakeTransport(listener).also(transports::add)
            }
        }, tunnels = tunnels).use { controller ->
            controller.prepareLink(
                "intent://pair?port=5181&token=secret&tc=tunnel&fp=${"AB".repeat(32)}"
            )
            await { controller.state.value.pending != null }
            assertTrue(repository.list().isEmpty())
            assertTrue(transports.isEmpty())
            controller.confirmPairing()
            admit(transports.next(), "person-a")
            await { controller.state.value.session != null }
            assertTrue(repository.list().single().payload.hosts.isEmpty())
            assertEquals("tunnel", repository.list().single().payload.tcAddress)
        }
    }

    @Test
    fun `missing fingerprint needs a separate probe and trust action`() {
        val repository = repository()
        var probes = 0
        ConnectionController(repository, probe = { _, _ ->
            probes++
            "AB".repeat(32)
        }).use { controller ->
            controller.prepareLink("intent://pair?host=desktop.local&port=443&token=secret")
            await { controller.state.value.pending != null }
            assertEquals(0, probes)
            assertNull(controller.state.value.pending!!.certFingerprint)
            controller.probeCertificate()
            await { controller.state.value.pending?.certFingerprint != null }
            assertEquals(1, probes)
            assertTrue(repository.list().isEmpty())
            assertNull(controller.state.value.session)
            controller.cancelPairing()
            await { controller.state.value.pending == null }
            assertTrue(repository.list().isEmpty())
        }
    }

    @Test
    fun `intentd pair link with whitespace and node mode prepares normalized pending payload`() {
        val repository = repository()
        val transports = LinkedBlockingQueue<FakeTransport>()
        val colonFingerprint = List(32) { "ab" }.joinToString(":")
        controller(repository, transports).use { controller ->
            controller.prepareLink(
                "  intent://pair?v=1&host=100.114.49.28,fd00::1&port=5181" +
                    "&fp=$colonFingerprint&token=secret&mode=node&tc=tco2FwExample\n"
            )
            await { controller.state.value.pending != null }
            val pending = requireNotNull(controller.state.value.pending)
            assertEquals(listOf("100.114.49.28", "fd00::1"), pending.hosts)
            assertEquals(5181, pending.port)
            assertEquals(List(32) { "AB" }.joinToString(":"), pending.certFingerprint)
            assertEquals("tco2FwExample", pending.tcAddress)
        }
    }

    @Test
    fun `invalid and node invite qr links report clear redacted errors`() {
        ConnectionController(repository()).use { controller ->
            controller.prepareLink("intent://node?v=1&token=NODE_SECRET&host=10.0.0.2&port=5181")
            await { controller.state.value.error != null }
            assertNull(controller.state.value.pending)
            assertEquals(NODE_INVITE_QR_ERROR, controller.state.value.error)
            assertFalse(controller.state.value.error!!.contains("NODE_SECRET"))

            controller.prepareLink("https://example.com/secret-token")
            await { controller.state.value.error == INVALID_PAIRING_LINK_ERROR }
            assertNull(controller.state.value.pending)
            assertFalse(controller.state.value.error!!.contains("secret-token"))
        }
    }

    @Test
    fun `manual pairing probes certificate immediately before showing confirmation`() {
        val repository = repository()
        var probes = 0
        ConnectionController(repository, probe = { host, port ->
            probes++
            assertEquals("desktop.local", host)
            assertEquals(5181, port)
            "ab".repeat(32)
        }).use { controller ->
            controller.prepareManual(ManualPairingInput("desktop.local", "5181", "secret"))
            await { controller.state.value.pending != null }
            assertEquals(1, probes)
            assertEquals(
                List(32) { "AB" }.joinToString(":"),
                controller.state.value.pending!!.certFingerprint
            )
            assertFalse(controller.state.value.busy)
            assertTrue(repository.list().isEmpty())
            assertNull(controller.state.value.session)
        }
    }

    @Test
    fun `manual pairing probe failure reports an error without opening confirmation`() {
        val repository = repository()
        ConnectionController(repository, probe = { _, _ ->
            throw IOException("Connection refused")
        }).use { controller ->
            controller.prepareManual(ManualPairingInput("desktop.local", "5181", "secret"))
            await { !controller.state.value.busy && controller.state.value.error != null }
            assertNull(controller.state.value.pending)
            assertTrue(repository.list().isEmpty())
        }
    }

    @Test
    fun `missing principal fails closed without exposing a session or cache`() {
        val repository = repository()
        val saved = repository.add(payload())
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.select(saved.id)
            val server = transports.poll(2, TimeUnit.SECONDS)!!
            server.reply(server.requests.poll(2, TimeUnit.SECONDS)!!, JsonObject(emptyMap()))
            server.reply(server.requests.poll(2, TimeUnit.SECONDS)!!, JsonObject(emptyMap()))
            await { controller.state.value.error != null }
            assertNull(controller.state.value.session)
            assertNull(controller.state.value.cacheScope)
        }
    }

    @Test
    fun `cache identity isolates principals and certificates but survives token rotation`() {
        val original = connectionCacheScope(payload(), "person-a")
        assertEquals(original, connectionCacheScope(payload().copy(token = "rotated"), "person-a"))
        assertNotEquals(original, connectionCacheScope(payload(), "person-b"))
        assertNotEquals(
            original,
            connectionCacheScope(payload().copy(certFingerprint = "CD".repeat(32)), "person-a")
        )
        assertEquals(
            "wss://[::1]:443/ws",
            connectionEndpoint("::1", payload().port)
        )
    }

    @Test
    fun `transport reconnect retains conversation owner and pending send without replay`() {
        val repository = repository()
        val saved = repository.add(payload())
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.select(saved.id)
            val first = transports.poll(2, TimeUnit.SECONDS)!!
            admit(first, "person-a")
            await { controller.state.value.session != null }
            val admitted = controller.state.value
            assertFalse(admitted.isRecovering)
            val session = requireNotNull(admitted.session)
            ConversationSendStore(RpcConversationCommands(session, "workspace", "agent"), "agent")
                .use { sends ->
                    sends.start()
                    serveConversation(first)
                    await { !sends.state.value.checking }
                    sends.send("Hello")
                    val send = first.requests.poll(2, TimeUnit.SECONDS)!!
                    assertEquals("agent.sendMessage", send.method)
                    val id = (send.params as JsonObject)["messageId"] as JsonPrimitive
                    first.listener.onClosed(1006, "lost")
                    await { controller.state.value.isRecovering }
                    await { sends.state.value.attempts.single().status == SendStatus.UNCONFIRMED }
                    // These are the exact keys used by ConnectedContent and remember(session).
                    assertSame(session, controller.state.value.session)
                    assertEquals(admitted.cacheScope, controller.state.value.cacheScope)
                    assertEquals(id.content, sends.state.value.attempts.single().id)
                    val next = transports.poll(2, TimeUnit.SECONDS)!!
                    admit(next, "person-a")
                    serveConversation(next, id.content)
                    await { sends.state.value.attempts.isEmpty() }
                    await { !controller.state.value.isRecovering }
                    assertSame(session, controller.state.value.session)
                    assertEquals(admitted.cacheScope, controller.state.value.cacheScope)
                    assertEquals(1, first.methods.count { it == "agent.sendMessage" })
                    assertFalse(next.methods.contains("agent.sendMessage"))
                }
        }
    }

    @Test
    fun `changed principal closes retained session before restoring subscriptions`() {
        val repository = repository()
        val saved = repository.add(payload())
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.select(saved.id)
            val first = transports.poll(2, TimeUnit.SECONDS)!!
            admit(first, "person-a")
            await { controller.state.value.session != null }
            val session = requireNotNull(controller.state.value.session)
            ConversationSendStore(RpcConversationCommands(session, "workspace", "agent"), "agent")
                .use { sends ->
                    sends.start()
                    serveConversation(first)
                    first.listener.onClosed(1006, "lost")
                    val next = transports.poll(2, TimeUnit.SECONDS)!!
                    admit(next, "person-b")
                    await { controller.state.value.error != null }
                    assertNull(controller.state.value.session)
                    assertNull(controller.state.value.cacheScope)
                    assertEquals(listOf("client.hello", "principal.me"), next.methods.toList())
                }
        }
    }

    @Test
    fun `route persistence rejects a stale snapshot or a different active connection`() {
        val repository = repository()
        val first = repository.add(payload())
        val second = repository.add(payload().copy(hosts = listOf("other.local")))
        repository.select(first.id)
        val updated = first.payload.copy(hosts = listOf("desktop.local", "10.0.0.2"))
        assertTrue(repository.refresh(first, updated))
        assertFalse(repository.refresh(first, first.payload))
        repository.select(second.id)
        assertFalse(repository.refresh(first.copy(payload = updated), first.payload))
        assertEquals(updated, repository.list().first { it.id == first.id }.payload)
        assertEquals(2, repository.list().size)
    }

    @Test
    fun `admitted session refreshes saved routes without replacing the session`() {
        val repository = repository()
        val saved = repository.add(payload())
        val transports = LinkedBlockingQueue<FakeTransport>()
        val status = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"localIps":["10.0.0.2"],"tcAddress":"tunnel"}"""
        ) as JsonObject
        controller(repository, transports, status).use { controller ->
            controller.select(saved.id)
            val server = transports.poll(2, TimeUnit.SECONDS)!!
            assertFalse(server.methods.contains("system.status"))
            admit(server, "person-a")
            await { repository.list().single().payload.hosts.size == 2 }
            assertEquals(saved.id, repository.activeId())
            assertEquals("tunnel", repository.list().single().payload.tcAddress)
            assertEquals("secret", repository.list().single().payload.token)
            assertEquals(1, repository.list().size)
            assertTrue(controller.state.value.session != null)
        }
    }

    private fun serveConversation(server: FakeTransport, appId: String? = null) {
        repeat(4) {
            val request = server.requests.poll(2, TimeUnit.SECONDS)!!
            val text = when (request.method) {
                "events.subscribe" -> """{"subscriptionId":"events"}"""
                "agent.getQueue" -> """{"success":true,"queue":[]}"""
                "agent.get" -> """{"agent":{"id":"agent","name":"Agent"}}"""
                "agent.getConversation" -> {
                    val rows = if (appId == null) {
                        "[]"
                    } else {
                        """[{"id":"canonical","role":"user","appMessageId":"$appId"}]"""
                    }
                    """{"agentId":"agent","messages":$rows}"""
                }
                else -> error("Unexpected request: ${request.method}")
            }
            server.reply(
                request,
                kotlinx.serialization.json.Json.parseToJsonElement(text) as JsonObject
            )
        }
    }

    private fun payload() = PairingPayload(listOf("desktop.local"), 443, "secret", "AB".repeat(32))

    @Test
    fun `switch to same principal safely rejects stale screen subscription`() =
        switchWithStaleScreen("person-a")

    @Test
    fun `switch to different principal safely rejects stale screen subscription`() =
        switchWithStaleScreen("person-b")

    private fun switchWithStaleScreen(principal: String) {
        val repository = repository()
        val first = repository.add(payload())
        val second = repository.add(payload().copy(hosts = listOf("second.local")))
        val transports = LinkedBlockingQueue<FakeTransport>()
        controller(repository, transports).use { controller ->
            controller.select(first.id)
            val old = transports.poll(2, TimeUnit.SECONDS)!!
            admit(old, "person-a")
            await { controller.state.value.session != null }
            await { old.methods.contains("system.status") }
            val snapshot = controller.state.value
            val staleSession = requireNotNull(snapshot.session)
            controller.select(second.id)
            val next = transports.poll(2, TimeUnit.SECONDS)!!
            // The next endpoint has not admitted us yet (also covers an unreachable host).
            assertNull(controller.state.value.session)
            assertNull(controller.state.value.cacheScope)
            // Compose may start an effect with its previous collected state after select.
            WorkspaceStore(RpcWorkspaceSession(staleSession)).use { staleStore ->
                staleStore.start()
                assertFalse(staleStore.state.value.isLoading)
                assertTrue(staleStore.state.value.error != null)
                admit(next, principal)
                await { controller.state.value.session != null }
                assertNotEquals(staleSession, controller.state.value.session)
                assertEquals(second.id, controller.state.value.activeId)
                assertEquals(
                    connectionCacheScope(second.payload, principal),
                    controller.state.value.cacheScope
                )
                assertEquals(
                    listOf("client.hello", "principal.me", "host.status", "system.status"),
                    old.methods.toList()
                )
                assertTrue(staleStore.state.value.workspaces.isEmpty())
            }
        }
    }

    private fun controller(
        repository: ConnectionRepository,
        transports: LinkedBlockingQueue<FakeTransport>,
        hostStatus: JsonObject = JsonObject(emptyMap())
    ) = ConnectionController(repository, { saved, callback ->
        createConnectionSession(saved, callback) { listener ->
            FakeTransport(listener, hostStatus).also(transports::add)
        }
    })

    private fun repository(): SavedConnections {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val records = mutableMapOf<String, Bytes>()
        var active: String? = null
        val metadata = mutableMapOf<String, ConnectionMetadata>()
        return SavedConnections(
            { records.filterValues { it.value != null }.keys.toList() },
            { id -> CredentialStore(records.getOrPut(id) { Bytes() }) { key } },
            { active },
            { active = it },
            { metadata[it] ?: ConnectionMetadata() },
            { id, value -> if (value == null) metadata.remove(id) else metadata[id] = value }
        )
    }

    private fun admit(server: FakeTransport, principal: String) {
        server.reply(server.requests.poll(2, TimeUnit.SECONDS)!!, JsonObject(emptyMap()))
        val request = server.requests.poll(2, TimeUnit.SECONDS)!!
        assertEquals("principal.me", request.method)
        server.reply(request, JsonObject(mapOf("id" to JsonPrimitive(principal))))
    }

    @Test
    fun `android device name prefers configured name over manufacturer and model`() {
        assertEquals(
            "Clement's Pixel",
            resolveAndroidDeviceName(" Clement's Pixel ", "Google", "Pixel 9")
        )
        assertEquals(
            "Google Pixel 9",
            resolveAndroidDeviceName("   ", "Google", "Pixel 9")
        )
        assertEquals(
            "Google Pixel 9",
            resolveAndroidDeviceName(null, "Google", "Google Pixel 9")
        )
        assertEquals(
            "Pixel 9",
            resolveAndroidDeviceName(null, null, "Pixel 9")
        )
        assertNull(resolveAndroidDeviceName(null, "Google", "  "))
    }

    @Test
    fun `client hello sends prettyHostname when available and omits when blank`() {
        val saved = SavedConnection("dev-1", payload())
        val namedTransports = LinkedBlockingQueue<FakeTransport>()
        val namedSession = createConnectionSession(
            saved,
            onState = {},
            deviceName = { " Clement's Pixel 9 " },
            transport = { listener -> FakeTransport(listener).also(namedTransports::add) }
        )
        namedSession.connect()
        try {
            val transport = namedTransports.poll(2, TimeUnit.SECONDS)!!
            val hello = transport.requests.poll(2, TimeUnit.SECONDS)!!
            assertEquals("client.hello", hello.method)
            assertEquals(
                JsonPrimitive("Clement's Pixel 9"),
                (hello.params as JsonObject)["prettyHostname"]
            )
        } finally {
            namedSession.close()
        }

        val unnamedTransports = LinkedBlockingQueue<FakeTransport>()
        val unnamedSession = createConnectionSession(
            saved,
            onState = {},
            deviceName = { "   " },
            transport = { listener -> FakeTransport(listener).also(unnamedTransports::add) }
        )
        unnamedSession.connect()
        try {
            val transport = unnamedTransports.poll(2, TimeUnit.SECONDS)!!
            val hello = transport.requests.poll(2, TimeUnit.SECONDS)!!
            assertEquals("client.hello", hello.method)
            assertFalse("prettyHostname" in (hello.params as JsonObject))
        } finally {
            unnamedSession.close()
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue("Timed out waiting for connection state", condition())
    }

    private class Bytes : CredentialBytes {
        var value: ByteArray? = null
        override fun read(): ByteArray? = value
        override fun write(value: ByteArray) {
            this.value = value
        }
        override fun delete() {
            value = null
        }
    }

    private class FakeTransport(
        val listener: WssTransport.Listener,
        val hostStatus: JsonObject = JsonObject(emptyMap()),
        val deferName: Boolean = false,
        val nameStatus: JsonObject = hostStatus
    ) : SessionTransport {
        val requests = LinkedBlockingQueue<JsonRpcMessage.Request>()
        val methods = LinkedBlockingQueue<String>()
        override fun connect() = listener.onOpen()
        override fun send(message: JsonRpcMessage): Boolean {
            methods.add((message as JsonRpcMessage.Request).method)
            if (message.method == "system.status" ||
                (message.method == "host.status" && !deferName)
            ) {
                reply(message, if (message.method == "host.status") nameStatus else hostStatus)
            } else {
                requests.add(message)
            }
            return true
        }
        fun reply(request: JsonRpcMessage.Request, result: JsonObject) =
            listener.onMessage(JsonRpcMessage.Success(request.id, result))
        override fun close() = Unit
    }
}
