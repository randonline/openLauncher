package io.github.bonfiglioalessio.openlauncher.ui.home

import android.os.Process
import io.github.bonfiglioalessio.openlauncher.data.db.FavoriteDao
import io.github.bonfiglioalessio.openlauncher.data.db.FolderDao
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.FavoriteApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.FolderShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.HomeEntry
import io.github.bonfiglioalessio.openlauncher.data.model.HomeFolder
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.LiveShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.PrivateSpaceState
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.data.repository.AppRepository
import io.github.bonfiglioalessio.openlauncher.data.repository.HomeFolderRepository
import io.github.bonfiglioalessio.openlauncher.data.repository.HomePrefs
import io.github.bonfiglioalessio.openlauncher.data.repository.HomeShortcutRepository
import io.github.bonfiglioalessio.openlauncher.data.repository.PrefsRepository
import io.github.bonfiglioalessio.openlauncher.util.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HomeViewModelFolderTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val userHandle = Process.myUserHandle()
    private val appListFlow = MutableStateFlow<List<AppInfo>>(emptyList())
    private val favoritesFlow = MutableStateFlow<List<FavoriteApp>>(emptyList())
    private val foldersFlow = MutableStateFlow<List<HomeFolder>>(emptyList())
    private val folderAppsFlow = MutableStateFlow<List<FolderApp>>(emptyList())
    private val folderShortcutsFlow = MutableStateFlow<List<FolderShortcut>>(emptyList())
    private val homeShortcutsFlow = MutableStateFlow<List<HomeShortcut>>(emptyList())
    private val allShortcutRowsFlow = MutableStateFlow<List<HomeShortcut>>(emptyList())

    private lateinit var folderRepository: HomeFolderRepository
    private lateinit var shortcutRepository: HomeShortcutRepository
    private lateinit var viewModel: HomeViewModel

    private fun app(label: String, pkg: String, serial: Long = 0L) = AppInfo(
        appLabel = label,
        packageName = pkg,
        activityClassName = "$pkg.Main",
        userHandle = userHandle,
        userSerialNumber = serial,
        isWorkProfile = serial > 0L,
    )

    @Before
    fun setUp() {
        appListFlow.value = listOf(
            app("WhatsApp", "com.whatsapp"),
            app("Telegram", "org.telegram"),
            app("Spotify", "com.spotify"),
        )
        val appRepository = mockk<AppRepository>(relaxed = true) {
            every { appList } returns appListFlow
            every { privateSpaceState } returns MutableStateFlow(PrivateSpaceState.Absent)
        }
        val favoriteDao = mockk<FavoriteDao>(relaxed = true) {
            every { getAllFavorites() } returns favoritesFlow
        }
        val folderDao = mockk<FolderDao>(relaxed = true) {
            every { observeAllFolders() } returns foldersFlow
            every { observeAllFolderApps() } returns folderAppsFlow
        }
        folderRepository = mockk(relaxed = true) {
            every { observeAllShortcutRows() } returns allShortcutRowsFlow
            every { observeAllFolderShortcuts() } returns folderShortcutsFlow
        }
        shortcutRepository = mockk(relaxed = true) {
            every { shortcuts } returns homeShortcutsFlow
            every { changes } returns MutableStateFlow(0)
            coEvery { liveShortcuts(any()) } answers {
                firstArg<List<HomeShortcut>>().associate { it.shortcutKey to LiveShortcut(label = it.label, isEnabled = true) }
            }
        }
        val prefsRepository = mockk<PrefsRepository>(relaxed = true) {
            every { homePrefs } returns MutableStateFlow(HomePrefs())
            every { hiddenAppKeys } returns MutableStateFlow(emptySet())
        }

        viewModel = HomeViewModel(
            appRepository = appRepository,
            favoriteDao = favoriteDao,
            searchHistoryDao = mockk(relaxed = true) { every { observeAll() } returns MutableStateFlow(emptyList()) },
            todoTaskDao = mockk(relaxed = true) { every { observeAll() } returns MutableStateFlow(emptyList()) },
            calendarRepository = mockk(relaxed = true) {
                every { events } returns MutableStateFlow(emptyList())
                every { calendars } returns MutableStateFlow(emptyList())
                every { hasPermission } returns MutableStateFlow(false)
            },
            prefsRepository = prefsRepository,
            mediaPlaybackMonitor = mockk(relaxed = true) { every { playbackState } returns MutableStateFlow(null) },
            ioDispatcher = mainDispatcherRule.testDispatcher,
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            folderRepository = folderRepository,
            folderDao = folderDao,
            shortcutRepository = shortcutRepository,
        )
    }

    private fun browserApp(label: String, serial: Long = 0L) = AppInfo(
        appLabel = label,
        packageName = "app.vanadium.browser",
        activityClassName = "app.vanadium.browser.Main",
        userHandle = userHandle,
        userSerialNumber = serial,
        isWorkProfile = serial > 0L,
    )

    @Test
    fun `homeEntries and folderIdsByAppKey react to favorites folders and folderApps`() = runTest {
        favoritesFlow.value = listOf(FavoriteApp(position = 0, packageName = "com.spotify", displayName = "Spotify", userHandleString = "0"))
        foldersFlow.value = listOf(HomeFolder(id = 7L, name = "Social", position = 1))
        folderAppsFlow.value = listOf(
            FolderApp(folderId = 7L, position = 0, packageName = "com.whatsapp", displayName = "WhatsApp", userHandleString = "0"),
            FolderApp(folderId = 7L, position = 1, packageName = "org.telegram", displayName = "Telegram", userHandleString = "0"),
        )

        val entries = viewModel.homeEntries.value
        assertEquals(2, entries.size)
        assertEquals("app:com.spotify|0", (entries[0] as HomeEntry.App).stableKey)
        val folder = entries[1] as HomeEntry.Folder
        assertEquals("folder:7", folder.stableKey)
        assertEquals(listOf("com.whatsapp|0", "org.telegram|0"), folder.apps.map { it.appKey })

        assertEquals(setOf(7L), viewModel.folderIdsByAppKey.value["com.whatsapp|0"])
        assertEquals(emptySet<Long>(), viewModel.folderIdsByAppKey.value["com.spotify|0"].orEmpty())
    }

    @Test
    fun `fresh home resolves browser shortcut members from combined shortcut rows without top-level home_shortcuts rows`() = runTest {
        appListFlow.value = listOf(
            app("Vanadium", "app.vanadium.browser"),
            app("WhatsApp", "com.whatsapp"),
            app("Spotify", "com.spotify"),
        )
        foldersFlow.value = listOf(HomeFolder(id = 7L, name = "AI", position = 1))
        folderAppsFlow.value = listOf(
            FolderApp(folderId = 7L, position = 0, packageName = "com.whatsapp", displayName = "WhatsApp", userHandleString = "0"),
            FolderApp(folderId = 7L, position = 1, packageName = "com.spotify", displayName = "Spotify", userHandleString = "0"),
        )
        val grokId = "3d254311-1111-4111-8111-111111111111"
        val octopusId = "c233490c-2222-4222-8222-222222222222"
        folderShortcutsFlow.value = listOf(
            FolderShortcut(folderId = 7L, position = 0, packageName = "app.vanadium.browser", shortcutId = grokId, userHandleString = "0"),
            FolderShortcut(folderId = 7L, position = 1, packageName = "app.vanadium.browser", shortcutId = octopusId, userHandleString = "0"),
        )
        // Restart state: no top-level home_shortcuts row exists; the combined observation query
        // emits the folder members as folder-only rows.
        homeShortcutsFlow.value = emptyList()
        allShortcutRowsFlow.value = listOf(
            HomeShortcut(
                position = 0,
                packageName = "app.vanadium.browser",
                shortcutId = grokId,
                label = "",
                userHandleString = "0",
                placement = ShortcutPlacement.FOLDER_ONLY.id,
            ),
            HomeShortcut(
                position = 1,
                packageName = "app.vanadium.browser",
                shortcutId = octopusId,
                label = "",
                userHandleString = "0",
                placement = ShortcutPlacement.FOLDER_ONLY.id,
            ),
        )

        // Drive the eager flows like a fresh ViewModel, then inspect the values Home renders.
        val collectJob = launch {
            launch { viewModel.resolvedFolders.collect {} }
            launch { viewModel.homeEntries.collect {} }
        }
        val folder = withTimeout(5_000) { viewModel.resolvedFolders.first { it.isNotEmpty() }.single() }
        assertEquals(listOf(grokId, octopusId), viewModel.folderShortcuts.value.map { it.shortcutId })
        assertEquals(listOf(grokId, octopusId), viewModel.allShortcutRows.value.map { it.shortcutId })
        collectJob.cancel()

        assertEquals(listOf("com.whatsapp|0", "com.spotify|0"), folder.apps.map { it.appKey })
        assertEquals(listOf(grokId, octopusId), folder.shortcuts.map { it.shortcut.shortcutId })
        assertEquals(listOf("app.vanadium.browser", "app.vanadium.browser"), folder.shortcuts.map { it.app.packageName })
        assertEquals(listOf("0", "0"), folder.shortcuts.map { it.shortcut.userSerial })
        assertEquals(listOf(0L, 0L), folder.shortcuts.map { it.app.userSerialNumber })

        // Home's top-level rows still only contain shortcut data from home_shortcuts (none here).
        val homeEntries = withTimeout(5_000) {
            viewModel.homeEntries.first { entries -> entries.any { it is HomeEntry.Folder } }
        }
        assertEquals(emptyList<HomeEntry.Shortcut>(), homeEntries.filterIsInstance<HomeEntry.Shortcut>())
        assertEquals(
            listOf(grokId, octopusId),
            viewModel.allResolvedShortcuts.value.map { it.shortcut.shortcutId },
        )
    }

    @Test
    fun `resolved folders preserve live labels, custom fields and profile identity from combined shortcut rows`() = runTest {
        val workBrowser = browserApp("Vanadium Work", serial = 10L)
        appListFlow.value = listOf(
            app("Vanadium", "app.vanadium.browser"),
            workBrowser,
            app("WhatsApp", "com.whatsapp"),
        )
        foldersFlow.value = listOf(HomeFolder(id = 9L, name = "AI", position = 0))
        folderAppsFlow.value = listOf(
            FolderApp(folderId = 9L, position = 0, packageName = "com.whatsapp", displayName = "WhatsApp", userHandleString = "0"),
        )
        val grokId = "web-grok"
        folderShortcutsFlow.value = listOf(
            FolderShortcut(folderId = 9L, position = 1, packageName = "app.vanadium.browser", shortcutId = grokId, userHandleString = "0"),
            FolderShortcut(folderId = 9L, position = 2, packageName = "app.vanadium.browser", shortcutId = grokId, userHandleString = "10"),
        )
        allShortcutRowsFlow.value = listOf(
            HomeShortcut(
                position = 1,
                packageName = "app.vanadium.browser",
                shortcutId = grokId,
                label = "Grok",
                userHandleString = "0",
                placement = "folder_only",
                customLabel = "AI Grok",
                customIcon = "outline:STAR",
            ),
            HomeShortcut(
                position = 2,
                packageName = "app.vanadium.browser",
                shortcutId = grokId,
                label = "Grok Work",
                userHandleString = "10",
                placement = "folder_only",
            ),
        )

        val collectJob = launch {
            launch { viewModel.resolvedFolders.collect {} }
            launch { viewModel.homeEntries.collect {} }
            launch { viewModel.allResolvedShortcuts.collect {} }
        }
        val folder = withTimeout(5_000) { viewModel.resolvedFolders.first { it.isNotEmpty() }.single() }
        val homeEntries = withTimeout(5_000) {
            viewModel.homeEntries.first { entries -> entries.any { it is HomeEntry.Folder } }
        }
        val resolvedTopLevel = withTimeout(5_000) {
            viewModel.allResolvedShortcuts.first { it.size == 2 }
        }
        collectJob.cancel()

        assertEquals(listOf("com.whatsapp|0"), folder.apps.map { it.appKey })
        assertEquals(listOf("AI Grok", "Grok Work"), folder.shortcuts.map { it.label })
        assertEquals(listOf("0", "10"), folder.shortcuts.map { it.shortcut.userSerial })
        assertEquals(listOf("outline:STAR", null), folder.shortcuts.map { it.shortcut.customIcon })
        assertEquals(listOf(0L, 10L), folder.shortcuts.map { it.app.userSerialNumber })
        assertEquals(listOf(true, true), folder.shortcuts.map { it.isEnabled })

        // Top-level shortcut rows are unaffected by the combined folder view.
        assertEquals(emptyList<HomeEntry.Shortcut>(), homeEntries.filterIsInstance<HomeEntry.Shortcut>())
        assertEquals(2, resolvedTopLevel.size)
    }

    @Test
    fun `refreshAppsOnResume syncs stored shortcuts after host permission change`() = runTest {
        coEvery { shortcutRepository.syncStoredShortcutsOnResume() } returns true
        viewModel.refreshAppsOnResume(12_345L)
        coVerify(exactly = 1) { shortcutRepository.syncStoredShortcutsOnResume() }
    }

    @Test
    fun `folder mutations delegate cleanly to HomeFolderRepository`() = runTest {
        val wa = app("WhatsApp", "com.whatsapp")
        viewModel.toggleFavorite(wa)
        viewModel.createFolder("Social", listOf(wa), "Folder")
        viewModel.toggleAppInFolder(wa, 7L)
        viewModel.removeAppFromFolder(7L, wa)
        val membership = FolderShortcut(7L, 0, "app.vanadium.browser", "web-grok", "0")
        viewModel.updateFolder(
            folderId = 7L,
            name = "Social",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.DRAWER,
            shortcuts = listOf(membership),
        )
        viewModel.deleteFolder(7L)
        viewModel.ungroupFolder(7L)

        coVerify(exactly = 1) { folderRepository.toggleTopLevelFavorite(wa) }
        coVerify(exactly = 1) { folderRepository.createFolder("Social", listOf(wa), "Folder") }
        coVerify(exactly = 1) { folderRepository.toggleAppInFolder(wa, 7L) }
        coVerify(exactly = 1) { folderRepository.removeAppFromFolder(7L, "com.whatsapp", 0L) }
        coVerify(exactly = 1) {
            folderRepository.updateFolder(
                7L,
                "Social",
                emptyList(),
                "Folder",
                any(),
                FolderPlacement.DRAWER,
                null,
                listOf(membership),
            )
        }
        coVerify(exactly = 1) { folderRepository.deleteFolder(7L) }
        coVerify(exactly = 1) { folderRepository.ungroupFolder(7L) }
    }
}
