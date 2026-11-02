package sh.haven.app

import dagger.Lazy
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.haven.core.ssh.SshSessionManager
import javax.inject.Inject

class HavenAppColdStartTest {

    @Test
    fun `HavenApp heavy singleton fields are injected via dagger Lazy`() {
        val eagerAllowed = setOf(
            "preferencesRepository",
            "workerFactory",
            "sshTerminalEmulatorOwner",
            "launcherShortcutManager",
            "agentConsentManager",
        )
        val injectedFields = HavenApp::class.java.declaredFields
            .filter { it.isAnnotationPresent(Inject::class.java) }

        assertTrue("Expected @Inject fields on HavenApp", injectedFields.isNotEmpty())

        val eagerHeavy = injectedFields
            .filter { it.name !in eagerAllowed && it.type != Lazy::class.java }
            .map { "${it.name}:${it.type.simpleName}" }

        assertEquals(
            "Heavy @Singleton collaborators on HavenApp must use dagger.Lazy<T> to avoid cold-start instantiation",
            emptyList<String>(),
            eagerHeavy,
        )
    }

}
