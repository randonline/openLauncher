package io.github.bonfiglioalessio.openlauncher.data.repository

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.UserHandle
import android.os.UserManager
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.FolderShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.HomeFolder
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.buildFolderEntries
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class HomeShortcutRepositoryResumeTest {

    private val primaryProfile = mockk<UserHandle>()

    private fun queryTestFlags(query: LauncherApps.ShortcutQuery): Int {
        val fields = query.javaClass.declaredFields
        for (field in fields) {
            field.isAccessible = true
            val value = runCatching { field.get(query) }.getOrNull()
            if (value is Int) return value
        }
        return 0
    }
    private val browserPackage = "app.vanadium.browser"
    private val shortcutId = "web-grok"

    private val shortcutRow = HomeShortcut(
        position = 0,
        packageName = browserPackage,
        shortcutId = shortcutId,
        label = "Grok",
        userHandleString = "0",
        placement = ShortcutPlacement.FOLDER_ONLY.id,
    )

    private fun fakeShortcutInfo(pkg: String, id: String, label: String): ShortcutInfo =
        mockk(relaxed = true) {
            every { this@mockk.id } returns id
            every { this@mockk.`package` } returns pkg
            every { this@mockk.shortLabel } returns label
            every { this@mockk.longLabel } returns null
            every { this@mockk.isEnabled } returns true
            every { this@mockk.disabledMessage } returns null
        }

    private fun browserApp(): AppInfo = AppInfo(
        appLabel = "Vanadium",
        packageName = browserPackage,
        activityClassName = "$browserPackage.Main",
        userHandle = primaryProfile,
        userSerialNumber = 0L,
        isWorkProfile = false,
    )

    @Test
    fun `resume re-pins stored folder web-app shortcuts when host permission becomes available`() {
        val permission = AtomicBoolean(false)
        val initialPermissionChecked = CountDownLatch(1)
        val pinnedByPackage = ConcurrentHashMap<String, Set<String>>()
        val pinCalls = CopyOnWriteArrayList<Pair<String, Set<String>>>()
        val queryFlags = CopyOnWriteArrayList<Int>()

        val launcherApps = mockk<LauncherApps>(relaxed = true) {
            every { hasShortcutHostPermission() } answers {
                val result = permission.get()
                initialPermissionChecked.countDown()
                result
            }
            every { profiles } returns listOf(primaryProfile)
            every { getShortcuts(any(), any()) } answers {
                val query = firstArg<LauncherApps.ShortcutQuery>()
                val user = secondArg<UserHandle>()
                queryFlags += queryTestFlags(query)
                if (user != primaryProfile) {
                    emptyList()
                } else {
                    val flags = queryFlags.last()
                    // Android's ShortcutQuery match flags (stable platform constants):
                    // FLAG_MATCH_PINNED = 1, FLAG_MATCH_DYNAMIC = 2, FLAG_MATCH_MANIFEST = 4,
                    // FLAG_MATCH_CACHED = 8 (API 30+).
                    val includesCached = flags and 8 != 0
                    val includesPinned = flags and 1 != 0
                    val pinned = if (includesPinned) {
                        pinnedByPackage.flatMap { (pkg, ids) ->
                            ids.map { id -> fakeShortcutInfo(pkg, id, "Live $id") }
                        }
                    } else {
                        emptyList()
                    }
                    // Simulate Android's cached shortcut entry: it is returned by a cached query
                    // after the launcher switch even while OpenLauncher's own pinned set is empty.
                    val cached = if (includesCached) {
                        listOf(fakeShortcutInfo(browserPackage, shortcutId, "Cached Grok"))
                    } else {
                        emptyList()
                    }
                    pinned + cached
                }
            }
            every { pinShortcuts(any(), any(), any()) } answers {
                val pkg = firstArg<String>()
                val ids = secondArg<List<String>>().toSet()
                pinnedByPackage[pkg] = ids
                pinCalls += pkg to ids
            }
        }
        val userManager = mockk<UserManager>(relaxed = true) {
            every { getSerialNumberForUser(primaryProfile) } returns 0L
            every { getUserForSerialNumber(0L) } returns primaryProfile
        }
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.LAUNCHER_APPS_SERVICE) } returns launcherApps
            every { getSystemService(Context.USER_SERVICE) } returns userManager
        }
        val rowsFlow = MutableStateFlow(listOf(shortcutRow))
        val homeFolderRepository = mockk<HomeFolderRepository>(relaxed = true) {
            every { observeHomeShortcuts() } returns rowsFlow
            every { observeAllShortcutRows() } returns rowsFlow
        }
        val appRepository = mockk<AppRepository>(relaxed = true) {
            every { privateProfileSerials() } returns emptySet()
        }

        // Repository starts before OpenLauncher is the default launcher: the initial row sync must
        // see no host permission and must not touch the pinned set.
        val repository = HomeShortcutRepository(context, homeFolderRepository, appRepository)
        assertTrue(
            "initial stored-row sync should check host permission",
            initialPermissionChecked.await(2, TimeUnit.SECONDS),
        )
        assertTrue(pinCalls.isEmpty())
        assertNull(runBlocking { repository.liveShortcuts(listOf(shortcutRow)) })

        // The user then selects OpenLauncher as default; resume runs the lifecycle sync.
        permission.set(true)
        val synced = runBlocking { repository.syncStoredShortcutsOnResume() }
        assertTrue(synced)
        assertEquals(listOf(browserPackage to setOf(shortcutId)), pinCalls)

        // A later resume with unchanged permission must not pin again.
        assertFalse(runBlocking { repository.syncStoredShortcutsOnResume() })
        assertEquals(1, pinCalls.size)

        // The folder web-app row is returned by live lookup (including cached flags) and still
        // resolves in its folder after the host-permission transition.
        val live = runBlocking { repository.liveShortcuts(listOf(shortcutRow)) }
        assertEquals(
            "cached flag missing; flags=$queryFlags",
            setOf(shortcutRow.shortcutKey),
            live?.keys,
        )
        val folder = HomeFolder(id = 7L, name = "AI", position = 0)
        val membership = FolderShortcut(
            folderId = 7L,
            position = 0,
            packageName = browserPackage,
            shortcutId = shortcutId,
            userHandleString = "0",
        )
        val resolved = buildFolderEntries(
            folders = listOf(folder),
            folderApps = emptyList(),
            allApps = listOf(browserApp()),
            folderShortcuts = listOf(membership),
            shortcuts = listOf(shortcutRow),
            liveShortcuts = live,
        )
        assertEquals(listOf(shortcutId), resolved.single().shortcuts.map { it.shortcut.shortcutId })
    }
}
