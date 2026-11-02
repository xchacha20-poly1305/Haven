package sh.haven.app.desktop

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Test
import sh.haven.core.rdp.RdpSession
import sh.haven.core.vnc.VncClient
import sh.haven.rdp.MouseButton

/**
 * Unit tests for the [RemoteDesktopSession] adapters introduced for
 * #128. These pin the verb-routing contract between the abstraction
 * and the underlying drivers — anything regressing the mapping
 * (button numbers, scroll-as-click-4/5, pause/resume direction)
 * surfaces here long before it reaches a connected VNC/RDP server.
 */
class RemoteDesktopSessionTest {

    // --- VncDesktopSession -------------------------------------------------

    @Test
    fun `vnc adapter forwards mouse move`() {
        val client = mockk<VncClient>(relaxed = true)
        VncDesktopSession(client).sendMouseMove(120, 240)
        verify(exactly = 1) { client.moveMouse(120, 240) }
    }

    @Test
    fun `vnc adapter forwards button press and release`() {
        val client = mockk<VncClient>(relaxed = true)
        val s = VncDesktopSession(client)
        s.sendMouseButton(button = 1, pressed = true)
        s.sendMouseButton(button = 1, pressed = false)
        verifyOrder {
            client.updateMouseButton(1, true)
            client.updateMouseButton(1, false)
        }
    }

    @Test
    fun `vnc adapter click is move plus click`() {
        val client = mockk<VncClient>(relaxed = true)
        VncDesktopSession(client).sendMouseClick(50, 75, button = 3)
        verifyOrder {
            client.moveMouse(50, 75)
            client.click(3)
        }
    }

    @Test
    fun `vnc adapter scroll up synthesises click on button 4`() {
        val client = mockk<VncClient>(relaxed = true)
        VncDesktopSession(client).sendMouseWheel(deltaY = 1)
        verify(exactly = 1) { client.click(4) }
    }

    @Test
    fun `vnc adapter scroll down synthesises click on button 5`() {
        val client = mockk<VncClient>(relaxed = true)
        VncDesktopSession(client).sendMouseWheel(deltaY = -1)
        verify(exactly = 1) { client.click(5) }
    }

    @Test
    fun `vnc adapter zero scroll is a no-op`() {
        val client = mockk<VncClient>(relaxed = true)
        VncDesktopSession(client).sendMouseWheel(deltaY = 0)
        verify(exactly = 0) { client.click(any()) }
    }

    @Test
    fun `vnc adapter forwards clipboard text`() {
        val client = mockk<VncClient>(relaxed = true)
        VncDesktopSession(client).sendClipboardText("hello")
        verify(exactly = 1) { client.copyText("hello") }
    }

    @Test
    fun `vnc adapter pause toggles paused property`() {
        val client = mockk<VncClient>(relaxed = true)
        every { client.paused = any() } returns Unit
        val s = VncDesktopSession(client)
        s.pause()
        s.resume()
        verifyOrder {
            client.paused = true
            client.paused = false
        }
    }

    @Test
    fun `vnc adapter close stops the client`() {
        val client = mockk<VncClient>(relaxed = true)
        VncDesktopSession(client).close()
        verify(exactly = 1) { client.stop() }
    }

    // --- RdpDesktopSession -------------------------------------------------

    @Test
    fun `rdp adapter forwards mouse move`() {
        val session = mockk<RdpSession>(relaxed = true)
        RdpDesktopSession(session).sendMouseMove(10, 20)
        verify(exactly = 1) { session.sendMouseMove(10, 20) }
    }

    @Test
    fun `rdp adapter maps x11 buttons 1 2 3 to LEFT MIDDLE RIGHT`() {
        val session = mockk<RdpSession>(relaxed = true)
        val adapter = RdpDesktopSession(session)
        adapter.sendMouseButton(button = 1, pressed = true)
        adapter.sendMouseButton(button = 2, pressed = true)
        adapter.sendMouseButton(button = 3, pressed = false)
        verify(exactly = 1) { session.sendMouseButton(MouseButton.LEFT, true) }
        verify(exactly = 1) { session.sendMouseButton(MouseButton.MIDDLE, true) }
        verify(exactly = 1) { session.sendMouseButton(MouseButton.RIGHT, false) }
    }

    @Test
    fun `rdp adapter sendMouseClick translates left middle and right button numbers`() {
        val session = mockk<RdpSession>(relaxed = true)
        val adapter = RdpDesktopSession(session)
        adapter.sendMouseClick(5, 6, button = 1)
        adapter.sendMouseClick(7, 8, button = 2)
        adapter.sendMouseClick(9, 10, button = 3)
        verify(exactly = 1) { session.sendMouseClick(5, 6, MouseButton.LEFT) }
        verify(exactly = 1) { session.sendMouseClick(7, 8, MouseButton.MIDDLE) }
        verify(exactly = 1) { session.sendMouseClick(9, 10, MouseButton.RIGHT) }
    }

    @Test
    fun `rdp adapter scroll up sends positive vertical wheel`() {
        val session = mockk<RdpSession>(relaxed = true)
        RdpDesktopSession(session).sendMouseWheel(deltaY = 1)
        verify(exactly = 1) { session.sendMouseWheel(true, 120) }
    }

    @Test
    fun `rdp adapter scroll down sends negative vertical wheel`() {
        val session = mockk<RdpSession>(relaxed = true)
        RdpDesktopSession(session).sendMouseWheel(deltaY = -1)
        verify(exactly = 1) { session.sendMouseWheel(true, -120) }
    }

    @Test
    fun `rdp adapter zero scroll is a no-op`() {
        val session = mockk<RdpSession>(relaxed = true)
        RdpDesktopSession(session).sendMouseWheel(deltaY = 0)
        verify(exactly = 0) { session.sendMouseWheel(any(), any()) }
    }

    @Test
    fun `rdp adapter forwards clipboard text`() {
        val session = mockk<RdpSession>(relaxed = true)
        RdpDesktopSession(session).sendClipboardText("hi")
        verify(exactly = 1) { session.sendClipboardText("hi") }
    }

    @Test
    fun `rdp adapter pause and resume are no-ops`() {
        // RDP has no client-side throttle — the abstraction's pause /
        // resume must not blow up, just no-op.
        val session = mockk<RdpSession>(relaxed = true)
        val s = RdpDesktopSession(session)
        s.pause()
        s.resume()
        // Verify nothing on the underlying session was called.
        verify(exactly = 0) { session.sendMouseMove(any(), any()) }
        verify(exactly = 0) { session.close() }
    }

    @Test
    fun `rdp adapter close calls session close`() {
        val session = mockk<RdpSession>(relaxed = true)
        RdpDesktopSession(session).close()
        verify(exactly = 1) { session.close() }
    }

    // --- GlkvmDesktopSession + DesktopToolProvider -------------------------

    @Test
    fun `glkvm refreshFrameIfNeeded pulls fresh snapshot after input or when paused`() {
        val client = mockk<sh.haven.core.glkvm.GlkvmClient>(relaxed = true)
        var snapshotCalls = 0
        val s = GlkvmDesktopSession(
            client = client,
            onFrame = {},
            onConnected = {},
            onError = {},
            onDisconnected = {},
            pollSnap = { snapshotCalls++ },
        )
        // Before any frame has been fetched, refreshFrameIfNeeded fetches once.
        s.refreshFrameIfNeeded(force = false, minSettleMs = 0L)
        org.junit.Assert.assertEquals(1, snapshotCalls)

        // With no subsequent input and not paused, a non-forced refresh is a no-op.
        s.refreshFrameIfNeeded(force = false, minSettleMs = 0L)
        org.junit.Assert.assertEquals(1, snapshotCalls)

        // After an input action completes, refreshFrameIfNeeded pulls a fresh frame.
        s.sendKey("PageUp", true)
        s.refreshFrameIfNeeded(force = false, minSettleMs = 0L)
        org.junit.Assert.assertEquals(2, snapshotCalls)

        // When paused, refreshFrameIfNeeded pulls a fresh frame even without new input.
        s.pause()
        s.refreshFrameIfNeeded(force = false, minSettleMs = 0L)
        org.junit.Assert.assertEquals(3, snapshotCalls)
    }

    @Test
    fun `glkvm sendMouseWheel reasserts last target mouse position after wobble window`() {
        val client = mockk<sh.haven.core.glkvm.GlkvmClient>(relaxed = true)
        val s = GlkvmDesktopSession(
            client = client,
            onFrame = {},
            onConnected = {},
            onError = {},
            onDisconnected = {},
        )
        s.sendMouseMove(640, 360)
        // Immediate wheel scroll does not need to re-send mouse move.
        s.sendMouseWheel(deltaY = -2)
        verifyOrder {
            client.sendMouseMove(640, 360)
            client.sendWheel(2)
        }
        verify(exactly = 1) { client.sendMouseMove(640, 360) }

        // After the wobble re-assert window, sendMouseWheel re-asserts (640, 360) before scrolling.
        Thread.sleep(GlkvmDesktopSession.GLKVM_WOBBLE_REASSERT_MS + 30L)
        s.sendMouseWheel(deltaY = -3)
        verify(exactly = 2) { client.sendMouseMove(640, 360) }
        verify(exactly = 1) { client.sendWheel(3) }
    }

    @Test
    fun `glkvm fetchAndDispatchFrame ensures stream session before polling snapshot`() {
        val client = mockk<sh.haven.core.glkvm.GlkvmClient>(relaxed = true)
        io.mockk.every { client.ensureStreamSession() } returns true
        io.mockk.every { client.snapshot() } returns ByteArray(0)
        io.mockk.every { client.videoState() } returns sh.haven.core.glkvm.GlkvmClient.VideoState(
            signal = true,
            resolution = "1920x1080",
        )
        val s = GlkvmDesktopSession(
            client = client,
            onFrame = {},
            onConnected = {},
            onError = {},
            onDisconnected = {},
        )
        runCatching { s.fetchAndDispatchFrame() }
        verifyOrder {
            client.ensureStreamSession()
            client.snapshot()
        }
    }

    @Test
    fun `glkvm frameBuffer reuses same bitmap when dimensions match and allocates fresh on resize`() {
        data class FakeBitmap(val w: Int, val h: Int, var updates: Int = 0)

        var freshAllocs = 0
        var reuseCalls = 0
        val boundsByPayload = mutableMapOf<ByteArray, Pair<Int, Int>>()
        val buf = GlkvmFrameBuffer<FakeBitmap>(
            decodeBounds = { bytes -> boundsByPayload[bytes] ?: (0 to 0) },
            decodeFresh = { bytes ->
                freshAllocs++
                val (w, h) = boundsByPayload[bytes]!!
                FakeBitmap(w, h, updates = 1)
            },
            decodeInto = { _, existing ->
                reuseCalls++
                existing.updates++
                existing
            },
            dimensionsOf = { it.w to it.h },
        )

        val f1 = byteArrayOf(1)
        val f2 = byteArrayOf(2)
        val f3 = byteArrayOf(3)
        boundsByPayload[f1] = 1920 to 1080
        boundsByPayload[f2] = 1920 to 1080
        boundsByPayload[f3] = 2560 to 1440

        val b1 = buf.decode(f1)!!
        val b2 = buf.decode(f2)!!
        org.junit.Assert.assertSame(b1, b2)
        org.junit.Assert.assertEquals(1, freshAllocs)
        org.junit.Assert.assertEquals(1, reuseCalls)
        org.junit.Assert.assertEquals(2, b1.updates)

        // Dimension change allocates a new bitmap instance.
        val b3 = buf.decode(f3)!!
        org.junit.Assert.assertNotSame(b1, b3)
        org.junit.Assert.assertEquals(2560, b3.w)
        org.junit.Assert.assertEquals(2, freshAllocs)

        // Clear drops cached reference so next decode allocates fresh even at same size.
        buf.clear()
        val f4 = byteArrayOf(4)
        boundsByPayload[f4] = 2560 to 1440
        val b4 = buf.decode(f4)!!
        org.junit.Assert.assertNotSame(b3, b4)
        org.junit.Assert.assertEquals(3, freshAllocs)
    }

    @Test
    fun `glkvm frameBuffer falls back to fresh decode when inBitmap reuse throws`() {
        data class FakeBitmap(val w: Int, val h: Int)

        var freshAllocs = 0
        val buf = GlkvmFrameBuffer<FakeBitmap>(
            decodeBounds = { 1920 to 1080 },
            decodeFresh = {
                freshAllocs++
                FakeBitmap(1920, 1080)
            },
            decodeInto = { _, _ -> throw IllegalArgumentException("inBitmap mismatch") },
            dimensionsOf = { it.w to it.h },
        )

        val b1 = buf.decode(byteArrayOf(1))!!
        val b2 = buf.decode(byteArrayOf(2))!!
        org.junit.Assert.assertNotSame(b1, b2)
        org.junit.Assert.assertEquals(2, freshAllocs)
    }

    @Test
    fun `glkvm frameSeq increments on each fetched frame`() {
        val client = mockk<sh.haven.core.glkvm.GlkvmClient>(relaxed = true)
        val s = GlkvmDesktopSession(
            client = client,
            onFrame = {},
            onConnected = {},
            onError = {},
            onDisconnected = {},
            pollSnap = {},
        )
        org.junit.Assert.assertEquals(0L, s.frameSeq.value)
        s.fetchAndDispatchFrame()
        org.junit.Assert.assertEquals(1L, s.frameSeq.value)
        s.fetchAndDispatchFrame()
        org.junit.Assert.assertEquals(2L, s.frameSeq.value)
    }

    @Test
    fun `glkvm sendShortcut dispatches client sendShortcut cleanly`() {
        val client = mockk<sh.haven.core.glkvm.GlkvmClient>(relaxed = true)
        val s = GlkvmDesktopSession(
            client = client,
            onFrame = {},
            onConnected = {},
            onError = {},
            onDisconnected = {},
            pollSnap = {},
        )
        s.sendShortcut(listOf("ShiftLeft", "KeyA"))
        io.mockk.verify(exactly = 1) { client.sendShortcut(listOf("ShiftLeft", "KeyA")) }
    }
}
