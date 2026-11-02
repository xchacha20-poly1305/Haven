package sh.haven.app.workspace

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.haven.core.data.db.entities.WorkspaceItem
import sh.haven.core.data.db.entities.WorkspaceProfile
import sh.haven.core.data.repository.ConnectionRepository
import sh.haven.core.data.repository.WorkspaceRepository
import sh.haven.core.session.SessionManagerRegistry
import sh.haven.core.session.SessionStatus
import sh.haven.core.session.Transport
import javax.inject.Inject

private const val TAG = "WorkspaceViewModel"

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val workspaceRepository: WorkspaceRepository,
    private val launcher: WorkspaceLauncher,
    private val sessionManagerRegistry: SessionManagerRegistry,
    private val connectionRepository: ConnectionRepository,
) : ViewModel() {

    val workspaces: StateFlow<List<WorkspaceProfile>> =
        workspaceRepository.observeAll().stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList(),
        )

    val launchState: StateFlow<WorkspaceLaunchState> = launcher.state

    /**
     * Live item list for [workspaceId]. Used by the workspace card UI
     * to render kind chips with counts that follow the repo even when
     * a referenced connection profile is deleted (FK SET NULL).
     */
    fun observeItems(workspaceId: String) =
        workspaceRepository.observeItems(workspaceId)

    fun launch(workspaceId: String) {
        viewModelScope.launch { launcher.launch(workspaceId) }
    }

    fun cancel() = launcher.cancel()

    fun acknowledge() = launcher.acknowledge()

    // Repo CRUD runs on the default viewModelScope dispatcher: the only
    // blocking work is the Room suspend DAOs, which already hop to Room's
    // own executor off the calling thread. Pinning these to Dispatchers.IO
    // offloaded nothing and made them untestable (a real thread pool the
    // test scheduler can't advance — see WorkspaceViewModelTest flakiness).
    fun delete(workspaceId: String) {
        viewModelScope.launch {
            workspaceRepository.delete(workspaceId)
        }
    }

    fun rename(workspaceId: String, newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            val existing = workspaceRepository.getWorkspace(workspaceId) ?: return@launch
            workspaceRepository.save(
                profile = existing.profile.copy(name = newName.trim()),
                items = existing.items,
            )
        }
    }

    /**
     * Persist [items] as a new or replacement workspace named [name].
     * The dialog typically calls this with the union of
     * [captureFromSingletons] and any manually-added items the user
     * selected.
     */
    fun save(
        name: String,
        items: List<WorkspaceItem>,
        existingId: String? = null,
    ) {
        if (name.isBlank()) return
        if (items.isEmpty()) return
        viewModelScope.launch {
            val profile = if (existingId != null) {
                workspaceRepository.getWorkspace(existingId)?.profile?.copy(name = name.trim())
                    ?: WorkspaceProfile(id = existingId, name = name.trim())
            } else {
                WorkspaceProfile(name = name.trim())
            }
            workspaceRepository.save(profile, items.map { it.copy(workspaceId = profile.id) })
        }
    }

    suspend fun captureFromSingletons(workspaceId: String): List<CapturedDraft> =
        withContext(Dispatchers.IO) {
            val sessions = sessionManagerRegistry.allSessions
                .filter { it.status == SessionStatus.CONNECTED }
            val drafts = mutableListOf<CapturedDraft>()

            for ((index, session) in sessions.withIndex()) {
                val kind = session.transport.toWorkspaceKind() ?: continue
                val isTerminal = kind == WorkspaceItem.Kind.TERMINAL
                val host = connectionRepository.getById(session.profileId)?.host
                    ?.takeIf { it.isNotBlank() }
                    ?: session.label
                drafts += CapturedDraft(
                    item = WorkspaceItem(
                        workspaceId = workspaceId,
                        kind = kind,
                        connectionProfileId = session.profileId,
                        // Remember the tmux/zellij session (terminals only) so restore
                        // reattaches to it by name rather than showing the picker.
                        sessionName = if (isTerminal) session.sessionName else null,
                        sortOrder = index,
                    ),
                    host = host,
                    sessionType = if (isTerminal) session.sessionManagerLabel else null,
                )
            }

            Log.d(TAG, "captureFromSingletons → ${drafts.size} draft items")
            drafts
        }

}

/**
 * A capture-time draft: the [WorkspaceItem] to persist, plus the display
 * bits the save dialog needs but the item doesn't store — the resolved
 * [host] and the terminal's session-manager type ([sessionType], e.g.
 * "tmux"). Together with [WorkspaceItem.sessionName] they render as
 * "<host> tmux <name>".
 */
data class CapturedDraft(
    val item: WorkspaceItem,
    val host: String?,
    val sessionType: String?,
)

private fun Transport.toWorkspaceKind(): WorkspaceItem.Kind? = when (this) {
    Transport.SSH, Transport.MOSH, Transport.ET,
    Transport.BTSERIAL, Transport.BLESERIAL, Transport.USBSERIAL, Transport.TELNET ->
        WorkspaceItem.Kind.TERMINAL
    Transport.SMB -> WorkspaceItem.Kind.FILE_BROWSER
    Transport.RDP -> WorkspaceItem.Kind.DESKTOP
    Transport.RETICULUM, Transport.LOCAL, Transport.MAIL,
    Transport.RCLONE, Transport.GUEST, Transport.OPENAI, Transport.TLS -> null
}
