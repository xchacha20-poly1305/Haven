package sh.haven.app.transport

import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import sh.haven.core.bleserial.BleSerialSessionManager
import sh.haven.core.btserial.BtSerialSessionManager
import sh.haven.core.et.EtSessionManager
import sh.haven.core.mosh.MoshSessionManager
import sh.haven.core.smb.SmbSessionManager
import sh.haven.core.session.ForegroundSessionParticipant
import sh.haven.core.ssh.SshSessionManager
import sh.haven.core.usbserial.UsbSerialSessionManager
import sh.haven.core.telnet.TelnetSessionManager

/**
 * Which transports count as "active connections" in the foreground
 * notification.
 *
 * Moved here from `:core:ssh` with the registry adapters (#510) — it named
 * `RdpSessionManager` directly, which was one of the two reasons `:core:ssh`
 * had a compile dependency on `:core:rdp`. RDP's participant now lives in
 * [DesktopTransportModule] so both of its registrations drop out of a
 * terminal-only build together.
 */
@Module
@InstallIn(SingletonComponent::class)
object ForegroundSessionParticipantModule {

    @Provides @IntoSet
    fun ssh(m: SshSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    @Provides @IntoSet
    fun mosh(m: MoshSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    @Provides @IntoSet
    fun et(m: EtSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    @Provides @IntoSet
    fun smb(m: SmbSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    @Provides @IntoSet
    fun btSerial(m: BtSerialSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    @Provides @IntoSet
    fun bleSerial(m: BleSerialSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    @Provides @IntoSet
    fun usbSerial(m: UsbSerialSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    @Provides @IntoSet
    fun tls(m: sh.haven.core.tunnel.StunnelProfileSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }

    /**
     * A telnet session is a live socket the user is typing into, so it keeps the
     * service up like the serial transports do. The server owns the PTY; there is
     * no local process to name, so the label is the profile's own.
     */
    @Provides @IntoSet
    fun telnet(m: TelnetSessionManager): ForegroundSessionParticipant = object : ForegroundSessionParticipant {
        override val activeSessions get() = m.activeSessions.map { SessionInfo(it.profileId, it.label) }
        override val changes get() = m.sessions.map { }
        override fun disconnectAll() = m.disconnectAll()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ForegroundKeepAliveModule {
    @dagger.multibindings.Multibinds
    abstract fun keepAlives(): Set<sh.haven.core.session.ForegroundKeepAlive>
}
