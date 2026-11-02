package sh.haven.feature.sftp

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sh.haven.core.data.navigation.UiCommandBus
import sh.haven.core.data.preferences.UserPreferencesRepository
import sh.haven.feature.preview.video.MediaPlaybackPolicy
import sh.haven.feature.preview.video.PlaybackBackend

/**
 * Verifies #961 in-app Media3 player lifecycle in [SftpViewModel]:
 * - opens direct playback (local `file://` or loopback HTTP via [SftpStreamServer])
 * - surfaces playback errors directly without FFmpeg HLS fallback in lite builds
 * - releases published [SftpStreamServer] entries on close
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InAppVideoPlayerLifecycleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var streamServer: SftpStreamServer

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        streamServer = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(): SftpViewModel {
        val prefs = mockk<UserPreferencesRepository>(relaxed = true)
        every { prefs.sftpSortMode } returns flowOf("NAME_ASC")
        every { prefs.rootFilesEnabled } returns flowOf(false)
        every { prefs.mediaExtensions } returns flowOf(UserPreferencesRepository.DEFAULT_MEDIA_EXTENSIONS)
        val app = mockk<Context>(relaxed = true)
        every { app.cacheDir } returns tmp.root
        return SftpViewModel(
            sessionManager = mockk(relaxed = true),
            moshSessionManager = mockk(relaxed = true),
            etSessionManager = mockk(relaxed = true),
            smbSessionManager = mockk(relaxed = true),
            repository = mockk(relaxed = true),
            connectionLogRepository = mockk(relaxed = true),
            ageIdentityRepository = mockk(relaxed = true),
            preferencesRepository = prefs,
            transportSelector = mockk(relaxed = true),
            sftpStreamServer = streamServer,
            pasteQueueDao = mockk(relaxed = true),
            rootFsClient = mockk(relaxed = true),
            uiCommandBus = UiCommandBus(),
            attachCoordinator = mockk(relaxed = true),
            appContext = app,
        )
    }

    private fun setProfileMode(vm: SftpViewModel, local: Boolean, activeProfileId: String? = "prof-1") {
        val localField = SftpViewModel::class.java.getDeclaredField("_isLocalProfile")
        localField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (localField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = local

        val profileField = SftpViewModel::class.java.getDeclaredField("_activeProfileId")
        profileField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (profileField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<String?>).value = activeProfileId
    }

    private fun kotlinx.coroutines.test.TestScope.awaitUntil(
        timeoutMs: Long = 2_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            if (predicate()) return
            Thread.sleep(5)
        }
        advanceUntilIdle()
    }

    @Test
    fun `local file opens directly as file URI and close releases nothing remote`() = runTest(dispatcher) {
        val vm = newViewModel()
        setProfileMode(vm, local = true)

        val entry = SftpEntry(
            name = "My Clip #1.mp4",
            path = "/storage/emulated/0/Movies/My Clip #1.mp4",
            isDirectory = false,
            size = 4096,
            modifiedTime = 0L,
            permissions = "-rw-r--r--",
        )

        vm.openInAppPlayer(entry)
        advanceUntilIdle()

        val state = vm.videoPlayer.value
        assertNotNull(state)
        assertEquals("My Clip #1.mp4", state!!.fileName)
        assertEquals(
            "file:///storage/emulated/0/Movies/My%20Clip%20%231.mp4",
            state.sourceUri,
        )
        assertEquals(PlaybackBackend.DIRECT, state.backend)
        assertFalse(state.loading)
        assertFalse(state.hlsFallbackAvailable)
        assertNull(state.errorMessage)

        vm.closeInAppPlayer()
        assertNull(vm.videoPlayer.value)
        verify(exactly = 0) { streamServer.release(any()) }
    }

    @Test
    fun `sftp media publishes loopback stream and releases it on close`() = runTest(dispatcher) {
        every { streamServer.start(any()) } returns 41234
        every {
            streamServer.publish(
                path = any(),
                size = any(),
                contentType = any(),
                opener = any(),
                concurrentSafe = any(),
                onRelease = any(),
            )
        } returns "/tok123/movies/demo.mkv"

        val vm = newViewModel()
        setProfileMode(vm, local = false, activeProfileId = "ssh-1")

        val entry = SftpEntry(
            name = "demo.mkv",
            path = "/movies/demo.mkv",
            isDirectory = false,
            size = 10_000,
            modifiedTime = 0L,
            permissions = "-rw-r--r--",
        )

        vm.openInAppPlayer(entry)
        awaitUntil { vm.videoPlayer.value?.loading == false }

        val direct = vm.videoPlayer.value!!
        assertEquals("http://127.0.0.1:41234/tok123/movies/demo.mkv", direct.sourceUri)
        assertEquals(PlaybackBackend.DIRECT, direct.backend)
        assertFalse(direct.hlsFallbackAvailable)

        val decoderError = MediaPlaybackPolicy.FALLBACK_ERROR_CODES.first()
        vm.onVideoPlaybackError(decoderError, "Unsupported audio codec")
        advanceUntilIdle()
        assertEquals("Unsupported audio codec", vm.videoPlayer.value!!.errorMessage)

        vm.closeInAppPlayer()
        assertNull(vm.videoPlayer.value)
        verify(exactly = 1) { streamServer.release("/tok123/movies/demo.mkv") }
    }

    @Test
    fun `transport errors surface directly without fallback`() = runTest(dispatcher) {
        val vm = newViewModel()
        setProfileMode(vm, local = true)

        val entry = SftpEntry(
            name = "clip.mp4",
            path = "/storage/emulated/0/clip.mp4",
            isDirectory = false,
            size = 2048,
            modifiedTime = 0L,
            permissions = "-rw-r--r--",
        )

        vm.openInAppPlayer(entry)
        advanceUntilIdle()

        // 2004 = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        vm.onVideoPlaybackError(2004, "HTTP 404")
        advanceUntilIdle()

        val state = vm.videoPlayer.value!!
        assertEquals(PlaybackBackend.DIRECT, state.backend)
        assertEquals("HTTP 404", state.errorMessage)
    }

    @Test
    fun `openInAppPlayerUrl opens loopback HTTP stream directly`() = runTest(dispatcher) {
        val vm = newViewModel()

        vm.openInAppPlayerUrl("http://127.0.0.1:41234/tok/clip.mkv?foo=bar", fileName = null)
        advanceUntilIdle()

        val state = vm.videoPlayer.value
        assertNotNull(state)
        assertEquals("clip.mkv", state!!.fileName)
        assertEquals("http://127.0.0.1:41234/tok/clip.mkv?foo=bar", state.sourceUri)
        assertEquals(PlaybackBackend.DIRECT, state.backend)
        assertFalse(state.hlsFallbackAvailable)
        assertFalse(state.loading)
    }
}
