package sh.haven.core.tunnel

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class TunnelInboundAndDeadlineTest {

    @Test
    fun tunneledSocketDelegatesSetSoTimeoutToConnection() {
        var recordedTimeout = -1
        val conn = object : TunneledConnection {
            override val inputStream: InputStream = ByteArrayInputStream(ByteArray(0))
            override val outputStream: OutputStream = ByteArrayOutputStream()
            override fun setSoTimeoutMs(timeoutMs: Int) {
                recordedTimeout = timeoutMs
            }
            override fun close() {}
        }
        val socket = TunneledSocket(conn, "10.0.0.2", 8730)
        socket.soTimeout = 7_500
        assertEquals(7_500, recordedTimeout)
        assertEquals(7_500, socket.soTimeout)
    }
}
