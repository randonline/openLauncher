package io.github.bonfiglioalessio.openlauncher.data.model

import android.os.Process
import androidx.room.Room
import io.github.bonfiglioalessio.openlauncher.data.db.OpenLauncherDatabase
import io.github.bonfiglioalessio.openlauncher.data.repository.HomeFolderRepository
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditDraft
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditEntry
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ShortcutPlacementAndFolderTest {

    private lateinit var db: OpenLauncherDatabase
    private lateinit var repo: HomeFolderRepository

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, OpenLauncherDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = HomeFolderRepository(db, db.favoriteDao(), db.folderDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun app(
        pkg: String,
        label: String,
        serial: Long = 0L,
        isWork: Boolean = false,
    ) = AppInfo(
        packageName = pkg,
        activityClassName = "$pkg.MainActivity",
        appLabel = label,
        userHandle = Process.myUserHandle(),
        userSerialNumber = serial,
        isWorkProfile = isWork,
    )

    @Test
    fun `buildFolderEntries supports multiple shortcuts from same package and custom labels`() {
        val chrome = app("com.android.chrome", "Chrome")
        val docs = HomeShortcut(
            position = 0,
            packageName = "com.android.chrome",
            shortcutId = "pwa_docs",
            label = "Docs",
            placement = ShortcutPlacement.FOLDER_ONLY.id,
            customLabel = "Alpha Docs",
            customIcon = "outline:FOLDER_FILES",
        )
        val sheets = HomeShortcut(
            position = 1,
            packageName = "com.android.chrome",
            shortcutId = "pwa_sheets",
            label = "Sheets",
            placement = ShortcutPlacement.BOTH.id,
        )
        val folder = HomeFolder(id = 1L, name = "Web", position = 0)
        val folderShortcuts = listOf(
            FolderShortcut(folderId = 1L, position = 0, packageName = "com.android.chrome", shortcutId = "pwa_sheets"),
            FolderShortcut(folderId = 1L, position = 1, packageName = "com.android.chrome", shortcutId = "pwa_docs"),
        )

        val entries = buildFolderEntries(
            folders = listOf(folder),
            folderApps = emptyList(),
            allApps = listOf(chrome),
            folderShortcuts = folderShortcuts,
            shortcuts = listOf(docs, sheets),
        )

        assertEquals(1, entries.size)
        val resolved = entries.single()
        assertEquals(2, resolved.totalItemCount)
        assertEquals(2, resolved.totalStoredCount)
        assertEquals(listOf("pwa_sheets", "pwa_docs"), resolved.shortcuts.map { it.shortcut.shortcutId })
        assertEquals("Alpha Docs", resolved.shortcuts[1].label)
        assertEquals("Docs", resolved.shortcuts[1].systemLabel)
        assertEquals("outline:FOLDER_FILES", resolved.shortcuts[1].shortcut.customIcon)
    }

    @Test
    fun `buildHomeEntries hides drawer-only and folder-only shortcuts from top-level Home`() {
        val chrome = app("com.android.chrome", "Chrome")
        val homeOnly = HomeShortcut(0, "com.android.chrome", "s_home", "Home Sc", placement = ShortcutPlacement.HOME.id)
        val drawerOnly = HomeShortcut(1, "com.android.chrome", "s_drawer", "Drawer Sc", placement = ShortcutPlacement.DRAWER.id)
        val folderOnly = HomeShortcut(2, "com.android.chrome", "s_folder", "Folder Sc", placement = ShortcutPlacement.FOLDER_ONLY.id)
        val both = HomeShortcut(3, "com.android.chrome", "s_both", "Both Sc", placement = ShortcutPlacement.BOTH.id)
        val folder = HomeFolder(id = 10L, name = "Work Web", position = 5)

        val entries = buildHomeEntries(
            favorites = emptyList(),
            folders = listOf(folder),
            folderApps = emptyList(),
            allApps = listOf(chrome),
            shortcuts = listOf(homeOnly, drawerOnly, folderOnly, both),
            folderShortcuts = listOf(
                FolderShortcut(folderId = 10L, position = 0, packageName = "com.android.chrome", shortcutId = "s_folder"),
            ),
        )

        val topShortcuts = entries.filterIsInstance<HomeEntry.Shortcut>()
        assertEquals(listOf("s_home", "s_both"), topShortcuts.map { it.shortcut.shortcutId })
        val resolvedFolder = entries.filterIsInstance<HomeEntry.Folder>().single()
        assertEquals(listOf("s_folder"), resolvedFolder.shortcuts.map { it.shortcut.shortcutId })
    }

    @Test
    fun `a Home folder membership hides a stale top-level row while a drawer folder does not`() {
        val chrome = app("com.android.chrome", "Chrome")
        val folderOnly = HomeShortcut(
            0,
            "com.android.chrome",
            "s_folder",
            "Folder Sc",
            placement = ShortcutPlacement.HOME.id,
        )
        val drawerMember = HomeShortcut(
            1,
            "com.android.chrome",
            "s_drawer_member",
            "Drawer Member",
            placement = ShortcutPlacement.HOME.id,
        )
        val homeFolder = HomeFolder(id = 1L, name = "Home", position = 0)
        val drawerFolder = HomeFolder(
            id = 2L,
            name = "Drawer",
            position = 1,
            placement = FolderPlacement.DRAWER.id,
        )
        val memberships = listOf(
            FolderShortcut(1L, 0, "com.android.chrome", "s_folder", "0"),
            FolderShortcut(2L, 0, "com.android.chrome", "s_drawer_member", "0"),
        )

        assertTrue(
            topLevelHomeShortcuts(listOf(folderOnly, drawerMember), listOf(homeFolder, drawerFolder), memberships)
                .map { it.shortcutId } == listOf("s_drawer_member"),
        )
        val entries = buildHomeEntries(
            favorites = emptyList(),
            folders = listOf(homeFolder, drawerFolder),
            folderApps = emptyList(),
            allApps = listOf(chrome),
            shortcuts = listOf(folderOnly, drawerMember),
            folderShortcuts = memberships,
        )
        assertEquals(
            listOf("s_drawer_member"),
            entries.filterIsInstance<HomeEntry.Shortcut>().map { it.shortcut.shortcutId },
        )
        assertEquals(
            listOf("s_folder"),
            entries.filterIsInstance<HomeEntry.Folder>().single().shortcuts.map { it.shortcut.shortcutId },
        )
    }

    @Test
    fun `buildAppIndex merges personal shortcuts by custom label and creates work section for work shortcuts`() {
        val alpha = app("com.example.alpha", "Alpha")
        val chrome = app("com.android.chrome", "Chrome")
        val workChrome = app("com.android.chrome", "Chrome", serial = 10L, isWork = true)
        val personalShortcut = HomeEntry.Shortcut(
            position = 0,
            shortcut = HomeShortcut(0, "com.android.chrome", "pwa_b", "Zebra", placement = ShortcutPlacement.DRAWER.id, customLabel = "Beta PWA"),
            app = chrome,
            label = "Beta PWA",
        )
        val workShortcut = HomeEntry.Shortcut(
            position = 1,
            shortcut = HomeShortcut(1, "com.android.chrome", "pwa_w", "CRM", userHandleString = "10", placement = ShortcutPlacement.DRAWER.id),
            app = workChrome,
            label = "CRM",
        )

        val index = buildAppIndex(
            apps = listOf(alpha, chrome),
            drawerShortcuts = listOf(personalShortcut, workShortcut),
        )

        assertTrue(index.sections.contains('B'))
        val bRows = index.flatRows.filterIsInstance<AlphabetListRow.Shortcut>()
        assertEquals(listOf("Beta PWA"), bRows.map { it.entry.label })
        assertTrue(index.railEntries.contains(RailEntry.Work))
        assertEquals(
            listOf("CRM"),
            index.flatRows.filterIsInstance<AlphabetListRow.WorkShortcut>().map { it.entry.label },
        )
    }

    @Test
    fun `HomeFolderRepository widens placement, prunes orphaned folder-only shortcuts, and promotes on ungroup`() = runTest {
        val sc = HomeShortcut(
            position = 0,
            packageName = "com.android.chrome",
            shortcutId = "pwa_1",
            label = "Docs",
            placement = ShortcutPlacement.HOME.id,
        )
        assertTrue(repo.addHomeShortcut(sc))
        assertFalse(repo.addHomeShortcut(sc))
        assertTrue(repo.addHomeShortcut(sc.copy(placement = ShortcutPlacement.DRAWER.id)))
        assertEquals(ShortcutPlacement.BOTH, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)

        val folderId = repo.createFolderWithShortcut(
            name = "Web",
            shortcut = db.homeShortcutDao().getAllOnce().single(),
            fallbackName = "Folder",
            placement = FolderPlacement.HOME,
        )
        // Inside a Home folder the stored row is folder-only; the Drawer flag is remembered and
        // restored once the shortcut leaves the folder.
        val inFolder = db.homeShortcutDao().getAllOnce().single()
        assertEquals(ShortcutPlacement.FOLDER_ONLY, inFolder.resolvedPlacement)
        assertTrue(inFolder.isInDrawer)

        // Turning off Drawer leaves it FOLDER_ONLY while still inside the folder.
        val stored = db.homeShortcutDao().getAllOnce().single()
        repo.setShortcutPlacement(stored, onHome = false, inDrawer = false)
        assertEquals(ShortcutPlacement.FOLDER_ONLY, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)

        // Removing from a Home folder restores the pre-folder placement; a shortcut that was
        // promoted from folder-only has no top-level Home to return to and is pruned.
        assertFalse(repo.toggleShortcutInFolder(db.homeShortcutDao().getAllOnce().single(), folderId))
        assertTrue(db.homeShortcutDao().getAllOnce().isEmpty())
        assertTrue(db.folderDao().getAllFolderShortcutsOnce().isEmpty())

        // Create again, put in folder, ungroup promotes it back to Home.
        repo.addHomeShortcut(sc.copy(placement = ShortcutPlacement.FOLDER_ONLY.id))
        val reAdded = db.homeShortcutDao().getAllOnce().single()
        assertTrue(repo.toggleShortcutInFolder(reAdded, folderId))
        repo.ungroupFolder(folderId)
        val afterUngroup = db.homeShortcutDao().getAllOnce().single()
        assertEquals(ShortcutPlacement.HOME, afterUngroup.resolvedPlacement)
        assertTrue(db.folderDao().getAllFolderShortcutsOnce().isEmpty())
    }

    @Test
    fun `HomeFolderRepository rename, custom icon, saveHomeLayout, deleteFolder, and replaceHomeLayout`() = runTest {
        val scDrawer = HomeShortcut(0, "com.android.chrome", "s_drawer", "Drawer", placement = ShortcutPlacement.DRAWER.id)
        val scFolder = HomeShortcut(1, "com.android.chrome", "s_folder", "Folder", placement = ShortcutPlacement.HOME.id)
        repo.addHomeShortcut(scDrawer)
        repo.addHomeShortcut(scFolder)

        repo.renameShortcut(scDrawer, "  Renamed  ")
        repo.setShortcutCustomIcon(scDrawer, "outline:STAR")
        var storedDrawer = db.homeShortcutDao().getAllOnce().first { it.shortcutId == "s_drawer" }
        assertEquals("Renamed", storedDrawer.customLabel)
        assertEquals("outline:STAR", storedDrawer.customIcon)

        repo.renameShortcut(scDrawer, "   ")
        storedDrawer = db.homeShortcutDao().getAllOnce().first { it.shortcutId == "s_drawer" }
        assertNull(storedDrawer.customLabel)

        val folderId = repo.createFolderWithShortcut("Web", scFolder, "Folder", FolderPlacement.HOME)
        // saveHomeLayout with empty draft preserves DRAWER and FOLDER_ONLY shortcuts.
        val draft = HomeEditDraft(
            entries = listOf(HomeEditEntry.Folder(id = folderId, name = "Web", placement = FolderPlacement.HOME.id)),
            folderApps = emptyMap(),
        )
        repo.saveHomeLayout(draft, "Folder")
        val afterSave = db.homeShortcutDao().getAllOnce().associateBy { it.shortcutId }
        assertEquals(ShortcutPlacement.DRAWER, afterSave.getValue("s_drawer").resolvedPlacement)
        assertEquals(ShortcutPlacement.FOLDER_ONLY, afterSave.getValue("s_folder").resolvedPlacement)

        // replaceHomeLayout promotes FOLDER_ONLY to HOME so backup restore never drops shortcuts.
        repo.replaceHomeLayout(emptyList(), emptyList())
        val afterRestore = db.homeShortcutDao().getAllOnce().associateBy { it.shortcutId }
        assertEquals(ShortcutPlacement.DRAWER, afterRestore.getValue("s_drawer").resolvedPlacement)
        assertEquals(ShortcutPlacement.HOME, afterRestore.getValue("s_folder").resolvedPlacement)
        assertTrue(db.folderDao().getAllFolderShortcutsOnce().isEmpty())
    }
}
