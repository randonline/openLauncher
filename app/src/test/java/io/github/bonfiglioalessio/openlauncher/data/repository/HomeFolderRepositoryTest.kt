package io.github.bonfiglioalessio.openlauncher.data.repository

import android.os.Process
import androidx.room.Room
import io.github.bonfiglioalessio.openlauncher.data.db.FavoriteDao
import io.github.bonfiglioalessio.openlauncher.data.db.FolderDao
import io.github.bonfiglioalessio.openlauncher.data.db.OpenLauncherDatabase
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.FavoriteApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.FolderShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.HomeEntry
import io.github.bonfiglioalessio.openlauncher.data.model.HomeFolder
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.LiveShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.StoredHomeWidget
import io.github.bonfiglioalessio.openlauncher.data.model.WidgetCarouselHeight
import io.github.bonfiglioalessio.openlauncher.data.model.buildFolderEntries
import io.github.bonfiglioalessio.openlauncher.data.model.buildHomeEntries
import io.github.bonfiglioalessio.openlauncher.data.model.topLevelHomeShortcuts
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditDraft
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditEntry
import kotlinx.coroutines.flow.first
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
class HomeFolderRepositoryTest {

    private lateinit var db: OpenLauncherDatabase
    private lateinit var favoriteDao: FavoriteDao
    private lateinit var folderDao: FolderDao
    private lateinit var repo: HomeFolderRepository
    private val userHandle = Process.myUserHandle()

    private fun app(
        label: String,
        pkg: String,
        serial: Long = 0L,
        isWork: Boolean = serial > 0L,
        isPrivate: Boolean = false,
    ) = AppInfo(
        appLabel = label,
        packageName = pkg,
        activityClassName = "$pkg.Main",
        userHandle = userHandle,
        userSerialNumber = serial,
        isWorkProfile = isWork,
        isPrivateSpace = isPrivate,
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            OpenLauncherDatabase::class.java,
        ).allowMainThreadQueries().build()
        favoriteDao = db.favoriteDao()
        folderDao = db.folderDao()
        repo = HomeFolderRepository(db, favoriteDao, folderDao)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `toggleTopLevelFavorite preserves interleaved folder positions and avoids PK collision`() = runTest {
        folderDao.insertFolder(HomeFolder(name = "Folder0", position = 0))
        favoriteDao.insertOrReplace(FavoriteApp(position = 1, packageName = "com.one", displayName = "One", userHandleString = "0"))

        val two = app("Two", "com.two")
        repo.toggleTopLevelFavorite(two)

        val favsAfterAdd = favoriteDao.getAllFavoritesOnce()
        assertEquals(listOf(1 to "com.one", 2 to "com.two"), favsAfterAdd.map { it.position to it.packageName })
        assertEquals(0, folderDao.getAllFoldersOnce().single().position)

        // Removing "com.one" must delete only its row, leaving folder at 0 and "com.two" at 2
        repo.toggleTopLevelFavorite(app("One", "com.one"))
        val favsAfterRemove = favoriteDao.getAllFavoritesOnce()
        assertEquals(listOf(2 to "com.two"), favsAfterRemove.map { it.position to it.packageName })
        assertEquals(0, folderDao.getAllFoldersOnce().single().position)
    }

    @Test
    fun `moveAppToFolder deletes legacy empty userHandleString favorite row`() = runTest {
        favoriteDao.insertOrReplace(FavoriteApp(position = 0, packageName = "com.chat", displayName = "Chat", userHandleString = ""))
        val folderId = repo.createFolder("Comms", emptyList(), "Folder")

        repo.moveAppToFolder(app("Chat", "com.chat", serial = 0L), folderId)

        assertTrue(favoriteDao.getAllFavoritesOnce().isEmpty())
        val inFolder = folderDao.getAppsForFolder(folderId)
        assertEquals(1, inFolder.size)
        assertEquals("com.chat", inFolder[0].packageName)
        assertEquals("0", inFolder[0].userHandleString)
    }

    @Test
    fun `updateFolder preserves unresolved paused Work Profile apps and dedupes top-level favorites`() = runTest {
        val personal = app("Slack", "com.slack", serial = 0L)
        val folderId = repo.createFolder("Work", listOf(personal), "Folder")
        favoriteDao.insertOrReplace(FavoriteApp(position = 3, packageName = "com.mail", displayName = "Mail", userHandleString = "0"))

        val pausedWorkRow = FolderApp(folderId = folderId, position = 1, packageName = "com.work.docs", displayName = "Docs", userHandleString = "10")
        val updatedApps = listOf(
            FolderApp(folderId = folderId, position = 0, packageName = "com.slack", displayName = "Slack", userHandleString = "0"),
            pausedWorkRow,
            FolderApp(folderId = folderId, position = 2, packageName = "com.mail", displayName = "Mail", userHandleString = "0"),
        )
        repo.updateFolder(folderId, "Work Renamed", updatedApps, "Folder")

        assertEquals("Work Renamed", folderDao.getFolderById(folderId)?.name)
        assertEquals(listOf("com.slack|0", "com.work.docs|10", "com.mail|0"), folderDao.getAppsForFolder(folderId).map { it.appKey })
        assertTrue(favoriteDao.getAllFavoritesOnce().isEmpty())
    }

    @Test
    fun `private space apps are never persisted by any folder or favorite mutation`() = runTest {
        val secret = app("Vault", "com.secret", serial = 15L, isWork = false, isPrivate = true)
        val folderId = repo.createFolder("Mixed", listOf(secret), "Folder")
        repo.toggleTopLevelFavorite(secret)
        repo.moveAppToFolder(secret, folderId)
        assertFalse(repo.toggleAppInFolder(secret, folderId))
        repo.updateFolder(
            folderId,
            "Mixed",
            listOf(FolderApp(folderId, 0, "com.secret", null, "Vault", "15")),
            "Folder",
            privateKeys = setOf(secret.appKey),
        )

        assertTrue(favoriteDao.getAllFavoritesOnce().isEmpty())
        assertTrue(folderDao.getAppsForFolder(folderId).isEmpty())
    }

    @Test
    fun `ungroupFolder skips apps already pinned at top-level and compacts positions cleanly`() = runTest {
        val fav0 = app("WhatsApp", "com.whatsapp")
        val fav1 = app("Chrome", "com.chrome")
        repo.toggleTopLevelFavorite(fav0) // pos 0
        val folderId = repo.createFolder("Tools", listOf(fav0, fav1), "Folder") // pos 1 -> deletes fav0? No, let's re-pin fav0 explicitly after!
        repo.toggleTopLevelFavorite(fav0) // explicit top-level pin at pos 2 (one-way exclusivity!)

        repo.ungroupFolder(folderId)

        assertTrue(folderDao.getAllFoldersOnce().isEmpty())
        assertTrue(folderDao.getAllFolderAppsOnce().isEmpty())
        val finalFavs = favoriteDao.getAllFavoritesOnce()
        // Order: folder slot (position 1) expanded [Chrome] before explicit fav0 (position 2), or compacted [Chrome(0), WhatsApp(1)]
        assertEquals(listOf(0 to "com.chrome", 1 to "com.whatsapp"), finalFavs.map { it.position to it.packageName })
    }

    @Test
    fun `saveHomeLayout atomically commits mixed positions new folders merges and deletions`() = runTest {
        val a = app("A", "com.a")
        val b = app("B", "com.b")
        val c = app("C", "com.c")
        val folderKeep = repo.createFolder("Keep", listOf(a), "Folder")
        val folderDelete = repo.createFolder("DeleteMe", listOf(b), "Folder")
        repo.toggleTopLevelFavorite(c)

        val rawDraft = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
        )
        // Reorder Keep -> folderDelete, delete folderDelete (index 1), create new draft folder with C, reorder new folder first
        val withoutDeleted = rawDraft.removeEntry(1)
        val withNewFolder = withoutDeleted.createDraftFolder(
            name = "Fresh",
            apps = listOf(FolderApp(0L, 0, c.packageName, c.activityClassName, c.appLabel, "0")),
            fallbackName = "Folder",
        ).moveEntry(1, 0)

        repo.saveHomeLayout(withNewFolder, "Folder")

        val savedFolders = folderDao.getAllFoldersOnce()
        assertEquals(2, savedFolders.size)
        assertEquals("Fresh", savedFolders[0].name)
        assertEquals(0, savedFolders[0].position)
        assertEquals("Keep", savedFolders[1].name)
        assertEquals(1, savedFolders[1].position)
        assertTrue(favoriteDao.getAllFavoritesOnce().isEmpty())
        assertEquals(listOf("com.c|0"), folderDao.getAppsForFolder(savedFolders[0].id).map { it.appKey })
        assertEquals(listOf("com.a|0"), folderDao.getAppsForFolder(folderKeep).map { it.appKey })
        assertTrue(folderDao.getAppsForFolder(folderDelete).isEmpty())
    }

    @Test
    fun `pruneRemovedApp deletes entries only when profile is unlocked`() = runTest {
        val work = app("Work", "com.work", serial = 10L)
        val folderId = repo.createFolder("Work", listOf(work), "Folder")
        repo.toggleTopLevelFavorite(work)

        repo.pruneRemovedApp("com.work", 10L, isProfilePaused = true)
        assertEquals(1, folderDao.getAppsForFolder(folderId).size)
        assertEquals(1, favoriteDao.getAllFavoritesOnce().size)

        repo.pruneRemovedApp("com.work", 10L, isProfilePaused = false)
        assertTrue(folderDao.getAppsForFolder(folderId).isEmpty())
        assertTrue(favoriteDao.getAllFavoritesOnce().isEmpty())
    }

    private fun shortcut(pkg: String, id: String, serial: String = "0") =
        HomeShortcut(position = 0, packageName = pkg, shortcutId = id, label = id, userHandleString = serial)

    @Test
    fun `addHomeShortcut appends after favorites and folders and ignores duplicates`() = runTest {
        repo.toggleTopLevelFavorite(app("A", "com.a"))
        repo.createFolder("F", listOf(app("B", "com.b")), "Folder")

        assertTrue(repo.addHomeShortcut(shortcut("com.macro", "m1")))
        assertFalse(repo.addHomeShortcut(shortcut("com.macro", "m1")))
        // Same id in the Work profile is another shortcut.
        assertTrue(repo.addHomeShortcut(shortcut("com.macro", "m1", serial = "10")))
        repo.toggleTopLevelFavorite(app("C", "com.c"))

        val shortcuts = db.homeShortcutDao().getAllOnce()
        assertEquals(listOf(2, 3), shortcuts.map { it.position })
        assertEquals(4, favoriteDao.getAllFavoritesOnce().maxOf { it.position })

        repo.removeHomeShortcut("com.macro", "m1", "10")
        assertEquals(listOf("com.macro|0|m1"), db.homeShortcutDao().getAllOnce().map { it.shortcutKey })
    }

    @Test
    fun `saveHomeLayout persists reordered and removed shortcuts`() = runTest {
        repo.toggleTopLevelFavorite(app("A", "com.a"))
        repo.addHomeShortcut(shortcut("com.macro", "m1"))
        repo.addHomeShortcut(shortcut("com.macro", "m2"))

        val draft = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            shortcuts = db.homeShortcutDao().getAllOnce(),
        )
        assertEquals(
            listOf("app:com.a|0", "shortcut:com.macro|0|m1", "shortcut:com.macro|0|m2"),
            draft.entries.map { it.stableKey },
        )
        repo.saveHomeLayout(draft.moveEntry(2, 0).removeEntry(2), "Folder")

        assertEquals(
            listOf(0 to "com.macro|0|m2"),
            db.homeShortcutDao().getAllOnce().map { it.position to it.shortcutKey },
        )
        assertEquals(listOf(1), favoriteDao.getAllFavoritesOnce().map { it.position })
    }

    @Test
    fun `ungroupFolder restore and prune keep shortcuts consistent`() = runTest {
        val folderId = repo.createFolder("F", listOf(app("A", "com.a"), app("B", "com.b")), "Folder")
        repo.addHomeShortcut(shortcut("com.macro", "m1"))

        repo.ungroupFolder(folderId)
        assertEquals(listOf(0, 1), favoriteDao.getAllFavoritesOnce().map { it.position })
        assertEquals(listOf(2), db.homeShortcutDao().getAllOnce().map { it.position })

        // A restored backup has no shortcuts: they move after the restored items.
        repo.replaceHomeLayout(
            favorites = (0..3).map {
                FavoriteApp(position = it, packageName = "com.r$it", displayName = "R$it", userHandleString = "0")
            },
            folders = emptyList(),
        )
        assertEquals(listOf(4), db.homeShortcutDao().getAllOnce().map { it.position })

        repo.pruneRemovedApp("com.macro", 0L, isProfilePaused = false)
        assertTrue(db.homeShortcutDao().getAllOnce().isEmpty())
    }

    @Test
    fun `folder placement defaults to home and can be changed later`() = runTest {
        val homeId = repo.createFolder("Home", emptyList(), "Folder")
        val drawerId = repo.createFolder("Drawer", emptyList(), "Folder", placement = FolderPlacement.DRAWER)

        assertEquals(FolderPlacement.HOME.id, folderDao.getFolderById(homeId)!!.placement)
        assertEquals(FolderPlacement.DRAWER.id, folderDao.getFolderById(drawerId)!!.placement)

        repo.updateFolder(homeId, "Home", emptyList(), "Folder", placement = FolderPlacement.BOTH)
        assertEquals(FolderPlacement.BOTH.id, folderDao.getFolderById(homeId)!!.placement)

        repo.updateFolder(drawerId, "Drawer", emptyList(), "Folder")
        assertEquals(FolderPlacement.DRAWER.id, folderDao.getFolderById(drawerId)!!.placement)
    }

    @Test
    fun `saveHomeLayout keeps drawer-only folders and applies placement changes from the draft`() = runTest {
        val homeId = repo.createFolder("Home", emptyList(), "Folder")
        val drawerId = repo.createFolder("Drawer", emptyList(), "Folder", placement = FolderPlacement.DRAWER)
        val draft = HomeEditDraft.fromStored(
            favorites = emptyList(),
            folders = listOf(folderDao.getFolderById(homeId)!!),
            folderAppsByFolderId = emptyMap(),
        )

        repo.saveHomeLayout(draft, "Folder")

        assertEquals("Drawer", folderDao.getFolderById(drawerId)?.name)
        assertEquals(FolderPlacement.DRAWER.id, folderDao.getFolderById(drawerId)!!.placement)
        assertEquals(listOf("Home"), folderDao.getAllFoldersOnce().filter { it.isOnHome }.map { it.name })

        val moved = draft.updateDraftFolder(
            folderId = homeId,
            name = "Home",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.DRAWER,
        )
        repo.saveHomeLayout(moved, "Folder")

        assertEquals(FolderPlacement.DRAWER.id, folderDao.getFolderById(homeId)!!.placement)
        assertTrue(folderDao.getAllFoldersOnce().none { it.isOnHome })
    }
    @Test
    fun `folder custom icon defaults to null and can be set and cleared`() = runTest {
        val homeId = repo.createFolder("Icons", emptyList(), "Folder")
        val drawerId = repo.createFolder("Custom", emptyList(), "Folder", placement = FolderPlacement.DRAWER, customIcon = "outline:FOLDER_FILES")

        assertEquals(null, folderDao.getFolderById(homeId)!!.customIcon)
        assertEquals("outline:FOLDER_FILES", folderDao.getFolderById(drawerId)!!.customIcon)

        repo.updateFolder(homeId, "Icons", emptyList(), "Folder", customIcon = "outline:PHOTOS")
        assertEquals("outline:PHOTOS", folderDao.getFolderById(homeId)!!.customIcon)
        assertEquals(FolderPlacement.HOME.id, folderDao.getFolderById(homeId)!!.placement)

        repo.updateFolder(homeId, "Icons", emptyList(), "Folder", customIcon = null)
        assertEquals(null, folderDao.getFolderById(homeId)!!.customIcon)
    }

    @Test
    fun `saveHomeLayout carries folder custom icons from the draft`() = runTest {
        val homeId = repo.createFolder("Icons", emptyList(), "Folder", customIcon = "outline:PHOTOS")
        val draft = HomeEditDraft.fromStored(
            favorites = emptyList(),
            folders = listOf(folderDao.getFolderById(homeId)!!),
            folderAppsByFolderId = emptyMap(),
        )
        assertEquals("outline:PHOTOS", draft.entries.filterIsInstance<HomeEditEntry.Folder>().single().customIcon)

        repo.saveHomeLayout(
            draft.updateDraftFolder(
                folderId = homeId,
                name = "Icons",
                apps = emptyList(),
                fallbackName = "Folder",
                customIcon = "outline:FOLDER_FILES",
            ),
            "Folder",
        )
        assertEquals("outline:FOLDER_FILES", folderDao.getFolderById(homeId)!!.customIcon)

        repo.saveHomeLayout(
            draft.updateDraftFolder(
                folderId = homeId,
                name = "Icons",
                apps = emptyList(),
                fallbackName = "Folder",
                customIcon = null,
            ),
            "Folder",
        )
        assertEquals(null, folderDao.getFolderById(homeId)!!.customIcon)
    }

    @Test
    fun `setFolderWidget, clearFolderWidget, and setFolderWidgetHeight persist and return replaced widget id`() = runTest {
        val folderId = repo.createFolder("Weather", emptyList(), "Folder")
        val missing = repo.setFolderWidget(999L, StoredHomeWidget(10, "com.weather", 0L))
        assertFalse(missing.applied)
        assertNull(missing.previousWidgetId)

        val first = repo.setFolderWidget(folderId, StoredHomeWidget(11, "com.weather", 0L))
        assertTrue(first.applied)
        assertNull(first.previousWidgetId)
        assertEquals(StoredHomeWidget(11, "com.weather", 0L), folderDao.getFolderById(folderId)!!.storedWidget)

        repo.setFolderWidgetHeight(folderId, WidgetCarouselHeight.LARGE)
        assertEquals(WidgetCarouselHeight.LARGE, folderDao.getFolderById(folderId)!!.resolvedWidgetHeight)

        // Replacing keeps existing height and returns previous widget ID for cleanup.
        val second = repo.setFolderWidget(folderId, StoredHomeWidget(12, "com.calendar", 0L))
        assertTrue(second.applied)
        assertEquals(11, second.previousWidgetId)
        assertEquals(StoredHomeWidget(12, "com.calendar", 0L), folderDao.getFolderById(folderId)!!.storedWidget)
        assertEquals(WidgetCarouselHeight.LARGE, folderDao.getFolderById(folderId)!!.resolvedWidgetHeight)

        val cleared = repo.clearFolderWidget(folderId)
        assertEquals(12, cleared)
        assertNull(folderDao.getFolderById(folderId)!!.storedWidget)
    }

    @Test
    fun `deleteFolder, ungroupFolder, saveHomeLayout, and replaceHomeLayout return removed widget ids`() = runTest {
        val f1 = repo.createFolder("One", emptyList(), "Folder")
        val f2 = repo.createFolder("Two", listOf(app("A", "com.a")), "Folder")
        val f3 = repo.createFolder("Three", emptyList(), "Folder")
        val drawerFolder = repo.createFolder("Drawer", emptyList(), "Folder", placement = FolderPlacement.DRAWER)
        repo.setFolderWidget(f1, StoredHomeWidget(101, "com.w1", 0L))
        repo.setFolderWidget(f2, StoredHomeWidget(102, "com.w2", 0L))
        repo.setFolderWidget(f3, StoredHomeWidget(103, "com.w3", 0L))
        repo.setFolderWidget(drawerFolder, StoredHomeWidget(104, "com.w4", 0L))

        assertEquals(101, repo.deleteFolder(f1))
        assertEquals(102, repo.ungroupFolder(f2))

        val draftWithoutF3 = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce().filter { it.isOnHome },
            folderApps = folderDao.getAllFolderAppsOnce(),
        ).removeEntry(1) // remove f3 after expanded app A at index 0
        val removedFromSave = repo.saveHomeLayout(draftWithoutF3, "Folder")
        assertEquals(listOf(103), removedFromSave)
        // Drawer-only folder and its widget survive Home layout save.
        assertEquals(104, folderDao.getFolderById(drawerFolder)?.widgetId)

        val removedFromReplace = repo.replaceHomeLayout(emptyList(), emptyList())
        assertEquals(listOf(104), removedFromReplace)
    }

    @Test
    fun `browser web app shortcuts moved and saved into a folder stay in observed rows and resolve on Home`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grokId = "3d254311-1111-4111-8111-111111111111"
        val octopusId = "c233490c-2222-4222-8222-222222222222"
        val grok = HomeShortcut(
            position = 0,
            packageName = browser.packageName,
            shortcutId = grokId,
            label = "Grok",
            userHandleString = "0",
        )
        val octopus = HomeShortcut(
            position = 1,
            packageName = browser.packageName,
            shortcutId = octopusId,
            label = "Octopus",
            userHandleString = "0",
        )
        repo.addHomeShortcut(grok)
        repo.addHomeShortcut(octopus)
        val folderId = repo.createFolder("AI", listOf(browser), "Folder")

        // Move one shortcut through Add to Folder, then save both through the folder editor.
        val storedGrok = db.homeShortcutDao().getAllOnce().first { it.shortcutId == grokId }
        assertTrue(repo.toggleShortcutInFolder(storedGrok, folderId))
        repo.setFolderShortcuts(
            folderId = folderId,
            shortcuts = listOf(
                FolderShortcut(folderId, 0, browser.packageName, grokId, "0"),
                FolderShortcut(folderId, 1, browser.packageName, octopusId, "0"),
            ),
        )

        // Saving the Home layout must keep the folder members and their observed shortcut rows.
        val draft = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            shortcuts = db.homeShortcutDao().getAllOnce().filter { it.isOnHome },
        )
        repo.saveHomeLayout(draft, "Folder")

        val observedShortcuts = repo.observeAllShortcutRows().first()
        assertEquals(
            listOf(grok.shortcutKey, octopus.shortcutKey).sorted(),
            observedShortcuts.map { it.shortcutKey }.sorted(),
        )
        assertEquals(listOf("0", "0"), observedShortcuts.map { it.userSerial })
        assertEquals(listOf(grokId, octopusId), folderDao.getShortcutsForFolder(folderId).map { it.shortcutId })

        // The Home folder model resolves both shortcut members (icons, labels, owner app).
        val folders = folderDao.getAllFoldersOnce()
        val folderApps = folderDao.getAllFolderAppsOnce()
        val folderShortcuts = folderDao.getAllFolderShortcutsOnce()
        val shortcutRows = repo.observeHomeShortcuts().first()
        val live = mapOf(
            grok.shortcutKey to LiveShortcut(label = "Grok"),
            octopus.shortcutKey to LiveShortcut(label = "Octopus"),
        )
        val folderEntry = buildFolderEntries(
            folders = folders,
            folderApps = folderApps,
            allApps = listOf(browser),
            folderShortcuts = folderShortcuts,
            shortcuts = shortcutRows,
            liveShortcuts = live,
        ).single()
        assertEquals(folderId, folderEntry.id)
        assertEquals(listOf(grokId, octopusId), folderEntry.shortcuts.map { it.shortcut.shortcutId })
        assertEquals(listOf("Grok", "Octopus"), folderEntry.shortcuts.map { it.label })
        assertTrue(folderEntry.shortcuts.all { it.app.appKey == browser.appKey })

        val homeFolder = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folders,
            folderApps = folderApps,
            allApps = listOf(browser),
            shortcuts = shortcutRows,
            liveShortcuts = live,
            folderShortcuts = folderShortcuts,
        ).filterIsInstance<HomeEntry.Folder>().single()
        assertEquals(listOf(grokId, octopusId), homeFolder.shortcuts.map { it.shortcut.shortcutId })
    }

    private fun webShortcut(id: String, label: String = id) = HomeShortcut(
        position = 0,
        packageName = "app.vanadium.browser",
        shortcutId = id,
        label = label,
        userHandleString = "0",
    )

    @Test
    fun `adding a newly discovered web app stores exactly one canonical row and repairs legacy duplicates`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        assertTrue(repo.addHomeShortcut(grok))
        assertFalse(repo.addHomeShortcut(grok.copy(label = "Grok again")))
        assertEquals(1, db.homeShortcutDao().getAllOnce().size)

        // A legacy blank-serial duplicate of the same shortcut must collapse into the canonical row.
        db.homeShortcutDao().upsert(grok.copy(userHandleString = "", placement = ShortcutPlacement.FOLDER_ONLY.id))
        assertEquals(2, db.homeShortcutDao().getAllOnce().size)
        repo.addHomeShortcut(grok)
        val rows = db.homeShortcutDao().getAllOnce()
        assertEquals(1, rows.size)
        assertEquals("0", rows.single().userHandleString)
        assertEquals(ShortcutPlacement.HOME, rows.single().resolvedPlacement)

        // A legacy folder-only membership without a home_shortcuts row becomes one stored row that
        // stays folder-only (it is already on Home inside the folder, never duplicated top-level).
        val folderId = repo.createFolder("singularity", emptyList(), "Folder")
        val octopusId = "web-octopus"
        folderDao.upsertFolderShortcuts(
            listOf(FolderShortcut(folderId, 0, browser.packageName, octopusId, "0")),
        )
        val octopus = webShortcut(octopusId, "Octopus")
        assertTrue(repo.addHomeShortcut(octopus))
        val afterLegacy = db.homeShortcutDao().getAllOnce().first { it.shortcutId == octopusId }
        assertEquals(ShortcutPlacement.FOLDER_ONLY, afterLegacy.resolvedPlacement)
        val allRows = db.homeShortcutDao().getAllOnce()
        val folders = folderDao.getAllFoldersOnce()
        val memberships = folderDao.getAllFolderShortcutsOnce()
        assertEquals(listOf(grok.shortcutKey), topLevelHomeShortcuts(allRows, folders, memberships).map { it.shortcutKey })
        val resolved = buildFolderEntries(
            folders = folders,
            folderApps = emptyList(),
            allApps = listOf(browser),
            folderShortcuts = memberships,
            shortcuts = allRows,
            liveShortcuts = mapOf(octopus.shortcutKey to LiveShortcut(label = "Octopus")),
        ).single()
        assertEquals(listOf(octopusId), resolved.shortcuts.map { it.shortcut.shortcutId })
    }

    @Test
    fun `saving a dragged shortcut into a folder downgrades its row and reload stays folder-only`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        val octopus = webShortcut("web-octopus", "Octopus")
        repo.addHomeShortcut(grok)
        repo.addHomeShortcut(octopus)
        val folderId = repo.createFolder("singularity", emptyList(), "Folder")

        val initialRows = db.homeShortcutDao().getAllOnce()
        val draft = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            shortcuts = initialRows,
            folderShortcutsByFolderId = mapOf(folderId to emptyList()),
        )
        val folderIndex = draft.entries.indexOfFirst { it is HomeEditEntry.Folder }
        val grokIndex = draft.entries.indexOfFirst {
            it is HomeEditEntry.Shortcut && it.shortcut.shortcutId == "web-grok"
        }
        repo.saveHomeLayout(draft.mergeAppIntoFolder(grokIndex, folderIndex), "Folder")

        val afterMoveRows = db.homeShortcutDao().getAllOnce()
        assertEquals(2, afterMoveRows.size)
        val storedGrok = afterMoveRows.first { it.shortcutId == "web-grok" }
        assertEquals(ShortcutPlacement.FOLDER_ONLY, storedGrok.resolvedPlacement)
        assertEquals(
            listOf(octopus.shortcutKey),
            topLevelHomeShortcuts(afterMoveRows, folderDao.getAllFoldersOnce(), folderDao.getAllFolderShortcutsOnce())
                .map { it.shortcutKey },
        )
        assertEquals(listOf("web-grok"), folderDao.getShortcutsForFolder(folderId).map { it.shortcutId })
        val home = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            shortcuts = afterMoveRows,
            liveShortcuts = mapOf(
                grok.shortcutKey to LiveShortcut(label = "Grok"),
                octopus.shortcutKey to LiveShortcut(label = "Octopus"),
            ),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertEquals(listOf("web-octopus"), home.filterIsInstance<HomeEntry.Shortcut>().map { it.shortcut.shortcutId })
        assertEquals(
            listOf("web-grok"),
            home.filterIsInstance<HomeEntry.Folder>().single().shortcuts.map { it.shortcut.shortcutId },
        )

        // Reload from storage: the folder member is not a top-level entry and saving again is stable.
        val reloadedRows = db.homeShortcutDao().getAllOnce()
        val membershipRows = folderDao.getAllFolderShortcutsOnce()
        val reloaded = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            shortcuts = reloadedRows,
            folderShortcutsByFolderId = membershipRows.groupBy { it.folderId },
        )
        assertEquals(
            listOf("shortcut:app.vanadium.browser|0|web-octopus", "folder:$folderId"),
            reloaded.entries.map { it.stableKey },
        )
        repo.saveHomeLayout(reloaded, "Folder")
        assertEquals(2, db.homeShortcutDao().getAllOnce().size)
        assertEquals(listOf("web-grok"), folderDao.getShortcutsForFolder(folderId).map { it.shortcutId })

        // Removing the top-level shortcut from Settings deletes only its row; the folder member stays.
        val octopusIndex = reloaded.entries.indexOfFirst {
            it is HomeEditEntry.Shortcut && it.shortcut.shortcutId == "web-octopus"
        }
        repo.saveHomeLayout(reloaded.removeEntry(octopusIndex), "Folder")
        assertEquals(
            listOf("web-grok"),
            db.homeShortcutDao().getAllOnce().map { it.shortcutId },
        )
        assertEquals(ShortcutPlacement.FOLDER_ONLY, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)
    }

    @Test
    fun `removing a shortcut from a Home folder returns it to top-level Home and keeps its row`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        val folderId = repo.createFolder("singularity", emptyList(), "Folder")
        repo.addHomeShortcut(grok)
        repo.setFolderShortcuts(
            folderId,
            listOf(FolderShortcut(folderId, 0, browser.packageName, "web-grok", "0")),
        )
        assertEquals(ShortcutPlacement.FOLDER_ONLY, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)

        repo.setFolderShortcuts(folderId, emptyList())
        val afterRemoval = db.homeShortcutDao().getAllOnce().single()
        assertEquals(ShortcutPlacement.HOME, afterRemoval.resolvedPlacement)
        assertTrue(folderDao.getShortcutsForFolder(folderId).isEmpty())
        assertEquals(
            listOf(grok.shortcutKey),
            topLevelHomeShortcuts(
                db.homeShortcutDao().getAllOnce(),
                folderDao.getAllFoldersOnce(),
                folderDao.getAllFolderShortcutsOnce(),
            ).map { it.shortcutKey },
        )

        // Drawer-only folder membership never changes Home placement: add and remove via a Drawer folder.
        repo.setFolderShortcuts(
            folderId,
            listOf(FolderShortcut(folderId, 0, browser.packageName, "web-grok", "0")),
        )
        repo.updateFolder(folderId, "singularity", emptyList(), "Folder", placement = FolderPlacement.DRAWER)
        val movedToDrawer = db.homeShortcutDao().getAllOnce().single()
        assertEquals(ShortcutPlacement.HOME, movedToDrawer.resolvedPlacement)
        assertEquals(
            listOf(grok.shortcutKey),
            topLevelHomeShortcuts(
                db.homeShortcutDao().getAllOnce(),
                folderDao.getAllFoldersOnce(),
                folderDao.getAllFolderShortcutsOnce(),
            ).map { it.shortcutKey },
        )
        repo.setFolderShortcuts(folderId, emptyList())
        assertEquals(ShortcutPlacement.HOME, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)
    }

    @Test
    fun `drawer-only shortcut in a Home folder stays drawer-only after removal`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok").copy(placement = ShortcutPlacement.DRAWER.id)
        repo.addHomeShortcut(grok)
        val folderId = repo.createFolder("AI", emptyList(), "Folder")
        val shortcutDao = db.homeShortcutDao()

        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.HOME,
            shortcuts = listOf(FolderShortcut(folderId, 0, browser.packageName, "web-grok", "0")),
        )

        val inFolder = shortcutDao.getAllOnce().single()
        assertEquals(ShortcutPlacement.FOLDER_ONLY, inFolder.resolvedPlacement)
        assertTrue(inFolder.isInDrawer)
        assertTrue(
            topLevelHomeShortcuts(
                shortcutDao.getAllOnce(),
                folderDao.getAllFoldersOnce(),
                folderDao.getAllFolderShortcutsOnce(),
            ).isEmpty(),
        )
        val renderedInFolder = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            shortcuts = shortcutDao.getAllOnce(),
            liveShortcuts = mapOf(grok.shortcutKey to LiveShortcut(label = "Grok")),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertEquals(
            listOf("web-grok"),
            renderedInFolder.filterIsInstance<HomeEntry.Folder>().single().shortcuts.map { it.shortcut.shortcutId },
        )

        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.HOME,
            shortcuts = emptyList(),
        )

        val afterRemoval = shortcutDao.getAllOnce().single()
        assertEquals(ShortcutPlacement.DRAWER, afterRemoval.resolvedPlacement)
        assertTrue(topLevelHomeShortcuts(
            shortcutDao.getAllOnce(),
            folderDao.getAllFoldersOnce(),
            folderDao.getAllFolderShortcutsOnce(),
        ).isEmpty())
        val renderedAfterRemoval = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            shortcuts = shortcutDao.getAllOnce(),
            liveShortcuts = mapOf(grok.shortcutKey to LiveShortcut(label = "Grok")),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertTrue(renderedAfterRemoval.filterIsInstance<HomeEntry.Shortcut>().isEmpty())
    }

    @Test
    fun `drawer-only shortcut added to multiple Home folders stays drawer-only after leaving them`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok").copy(placement = ShortcutPlacement.DRAWER.id)
        repo.addHomeShortcut(grok)
        val folderA = repo.createFolder("A", emptyList(), "Folder")
        val folderB = repo.createFolder("B", emptyList(), "Folder")
        val membership = FolderShortcut(folderA, 0, browser.packageName, "web-grok", "0")

        repo.updateFolder(folderA, "A", emptyList(), "Folder", shortcuts = listOf(membership))
        repo.updateFolder(
            folderB,
            "B",
            emptyList(),
            "Folder",
            shortcuts = listOf(FolderShortcut(folderB, 0, browser.packageName, "web-grok", "0")),
        )
        assertEquals(ShortcutPlacement.FOLDER_ONLY, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)

        repo.updateFolder(folderA, "A", emptyList(), "Folder", shortcuts = emptyList())
        // Still inside folder B: stays folder-only and remembers Drawer.
        val stillInFolder = db.homeShortcutDao().getAllOnce().single()
        assertEquals(ShortcutPlacement.FOLDER_ONLY, stillInFolder.resolvedPlacement)
        assertTrue(stillInFolder.isInDrawer)

        repo.updateFolder(folderB, "B", emptyList(), "Folder", shortcuts = emptyList())
        assertEquals(ShortcutPlacement.DRAWER, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)
    }

    @Test
    fun `mixed app and shortcut order survives updateFolder and reload with shared positions`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val hermes = app("Hermes Agent", "com.hermes")
        val grokBot = app("Grok Bot", "com.grok.bot")
        val folderId = repo.createFolder("AI", emptyList(), "Folder")
        repo.addHomeShortcut(webShortcut("web-grok", "Grok"))
        repo.addHomeShortcut(webShortcut("web-octopus", "Octopus"))

        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = listOf(
                FolderApp(folderId, 0, hermes.packageName, hermes.activityClassName, hermes.appLabel, "0"),
                FolderApp(folderId, 2, grokBot.packageName, grokBot.activityClassName, grokBot.appLabel, "0"),
            ),
            fallbackName = "Folder",
            shortcuts = listOf(
                FolderShortcut(folderId, 1, browser.packageName, "web-grok", "0"),
                FolderShortcut(folderId, 3, browser.packageName, "web-octopus", "0"),
            ),
        )

        val folder = folderDao.getFolderById(folderId)!!
        val entries = buildFolderEntries(
            folders = listOf(folder),
            folderApps = folderDao.getAppsForFolder(folderId),
            allApps = listOf(browser, hermes, grokBot),
            folderShortcuts = folderDao.getShortcutsForFolder(folderId),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(
                "app.vanadium.browser|0|web-grok" to LiveShortcut(label = "Grok"),
                "app.vanadium.browser|0|web-octopus" to LiveShortcut(label = "Octopus"),
            ),
        ).single()

        assertEquals(
            listOf("Hermes Agent", "Grok", "Grok Bot", "Octopus"),
            entries.mixedItems.map { item ->
                when (item) {
                    is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.App -> item.app.appLabel
                    is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.Shortcut -> item.shortcut.label
                }
            },
        )
        assertEquals(listOf(0, 2), folderDao.getAppsForFolder(folderId).map { it.position })
        assertEquals(listOf(1, 3), folderDao.getShortcutsForFolder(folderId).map { it.position })

        // Moving the folder Home -> Drawer preserves the mixed order and positions.
        repo.updateFolder(folderId, "AI", folderDao.getAppsForFolder(folderId), "Folder", placement = FolderPlacement.DRAWER)
        val afterMove = buildFolderEntries(
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAppsForFolder(folderId),
            allApps = listOf(browser, hermes, grokBot),
            folderShortcuts = folderDao.getShortcutsForFolder(folderId),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(
                "app.vanadium.browser|0|web-grok" to LiveShortcut(label = "Grok"),
                "app.vanadium.browser|0|web-octopus" to LiveShortcut(label = "Octopus"),
            ),
        ).single()
        assertEquals(
            listOf("Hermes Agent", "Grok", "Grok Bot", "Octopus"),
            afterMove.mixedItems.map { item ->
                when (item) {
                    is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.App -> item.app.appLabel
                    is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.Shortcut -> item.shortcut.label
                }
            },
        )
    }

    @Test
    fun `updateFolder saves folder metadata and selected shortcut atomically while moving Home to Drawer`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        repo.addHomeShortcut(grok)
        val folderId = repo.createFolder("AI", emptyList(), "Folder")

        repo.updateFolder(
            folderId = folderId,
            name = "AI Drawer",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.DRAWER,
            customIcon = "outline:FOLDER_FILES",
            shortcuts = listOf(FolderShortcut(folderId, 0, browser.packageName, "web-grok", "0")),
        )

        val updatedFolder = folderDao.getFolderById(folderId)!!
        assertEquals("AI Drawer", updatedFolder.name)
        assertEquals(FolderPlacement.DRAWER, updatedFolder.resolvedPlacement)
        assertEquals("outline:FOLDER_FILES", updatedFolder.customIcon)
        assertEquals(listOf("web-grok"), folderDao.getShortcutsForFolder(folderId).map { it.shortcutId })
        // The shortcut was selected while the folder left Home: it must remain top-level on Home.
        val stored = db.homeShortcutDao().getAllOnce().single()
        assertEquals(ShortcutPlacement.HOME, stored.resolvedPlacement)
        assertEquals(
            listOf(grok.shortcutKey),
            topLevelHomeShortcuts(
                db.homeShortcutDao().getAllOnce(),
                folderDao.getAllFoldersOnce(),
                folderDao.getAllFolderShortcutsOnce(),
            ).map { it.shortcutKey },
        )
        val drawerFolder = buildFolderEntries(
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(grok.shortcutKey to LiveShortcut(label = "Grok")),
        ).single()
        assertEquals(listOf("web-grok"), drawerFolder.shortcuts.map { it.shortcut.shortcutId })
        val home = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(grok.shortcutKey to LiveShortcut(label = "Grok")),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertEquals(listOf("web-grok"), home.filterIsInstance<HomeEntry.Shortcut>().map { it.shortcut.shortcutId })
        assertTrue(home.filterIsInstance<HomeEntry.Folder>().isEmpty())
    }

    @Test
    fun `selecting and removing a shortcut in a Home folder via updateFolder keeps top-level placement consistent`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        repo.addHomeShortcut(grok)
        val folderId = repo.createFolder("AI", emptyList(), "Folder")

        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.HOME,
            shortcuts = listOf(FolderShortcut(folderId, 0, browser.packageName, "web-grok", "0")),
        )

        assertEquals(ShortcutPlacement.FOLDER_ONLY, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)
        assertTrue(topLevelHomeShortcuts(
            db.homeShortcutDao().getAllOnce(),
            folderDao.getAllFoldersOnce(),
            folderDao.getAllFolderShortcutsOnce(),
        ).isEmpty())
        val homeWithFolder = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(grok.shortcutKey to LiveShortcut(label = "Grok")),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertTrue(homeWithFolder.filterIsInstance<HomeEntry.Shortcut>().isEmpty())
        assertEquals(
            listOf("web-grok"),
            homeWithFolder.filterIsInstance<HomeEntry.Folder>().single().shortcuts.map { it.shortcut.shortcutId },
        )

        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.HOME,
            shortcuts = emptyList(),
        )

        assertEquals(ShortcutPlacement.HOME, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)
        assertTrue(folderDao.getShortcutsForFolder(folderId).isEmpty())
        val homeAfterRemoval = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(grok.shortcutKey to LiveShortcut(label = "Grok")),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertEquals(
            listOf("web-grok"),
            homeAfterRemoval.filterIsInstance<HomeEntry.Shortcut>().map { it.shortcut.shortcutId },
        )
    }

    @Test
    fun `drawer-only folder membership add and remove does not change Home placement`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val homeShortcut = webShortcut("web-home", "Home")
        val drawerShortcut = webShortcut("web-drawer", "Drawer").copy(
            placement = ShortcutPlacement.DRAWER.id,
        )
        repo.addHomeShortcut(homeShortcut)
        repo.addHomeShortcut(drawerShortcut)
        val drawerFolder = repo.createFolder("Drawer", emptyList(), "Folder", placement = FolderPlacement.DRAWER)

        repo.updateFolder(
            folderId = drawerFolder,
            name = "Drawer",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.DRAWER,
            shortcuts = listOf(
                FolderShortcut(drawerFolder, 0, browser.packageName, "web-home", "0"),
                FolderShortcut(drawerFolder, 1, browser.packageName, "web-drawer", "0"),
            ),
        )

        val afterAdd = db.homeShortcutDao().getAllOnce().associateBy { it.shortcutId }
        assertEquals(ShortcutPlacement.HOME, afterAdd.getValue("web-home").resolvedPlacement)
        assertEquals(ShortcutPlacement.DRAWER, afterAdd.getValue("web-drawer").resolvedPlacement)
        assertEquals(
            listOf("web-home"),
            topLevelHomeShortcuts(
                db.homeShortcutDao().getAllOnce(),
                folderDao.getAllFoldersOnce(),
                folderDao.getAllFolderShortcutsOnce(),
            ).map { it.shortcutId },
        )

        repo.updateFolder(
            folderId = drawerFolder,
            name = "Drawer",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.DRAWER,
            shortcuts = emptyList(),
        )

        val afterRemove = db.homeShortcutDao().getAllOnce().associateBy { it.shortcutId }
        assertEquals(ShortcutPlacement.HOME, afterRemove.getValue("web-home").resolvedPlacement)
        assertEquals(ShortcutPlacement.DRAWER, afterRemove.getValue("web-drawer").resolvedPlacement)
        assertTrue(folderDao.getShortcutsForFolder(drawerFolder).isEmpty())
    }

    @Test
    fun `folder picker save adds an existing top-level Home shortcut once in mixed order and removes the standalone copy`() = runTest {
        val hermes = app("Hermes Agent", "com.hermes")
        val grokBot = app("Grok Bot", "com.grok.bot")
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        val octopus = webShortcut("web-octopus", "Octopus")
        repo.addHomeShortcut(grok)
        repo.addHomeShortcut(octopus)
        val folderId = repo.createFolder("AI", emptyList(), "Folder")
        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = listOf(
                FolderApp(folderId, 0, hermes.packageName, hermes.activityClassName, hermes.appLabel, "0"),
                FolderApp(folderId, 2, grokBot.packageName, grokBot.activityClassName, grokBot.appLabel, "0"),
            ),
            fallbackName = "Folder",
            shortcuts = listOf(FolderShortcut(folderId, 1, browser.packageName, "web-grok", "0")),
        )
        assertEquals(1, folderDao.getShortcutsForFolder(folderId).size)

        // Simulate the folder editor picker result: the standalone top-level Octopus is checked and saved.
        val currentContent = listOf(
            FolderEditorOrderItem.App(hermes.appKey, "Hermes Agent"),
            FolderEditorOrderItem.Shortcut(grok.shortcutKey, "Grok"),
            FolderEditorOrderItem.App(grokBot.appKey, "Grok Bot"),
        )
        val availableShortcuts = listOf(grok, octopus)
            .map { FolderEditorOrderItem.Shortcut(it.shortcutKey, it.label) }
        val applied = io.github.bonfiglioalessio.openlauncher.data.model.applyFolderPickerSelection(
            current = currentContent,
            selectedAppKeys = setOf(hermes.appKey, grokBot.appKey),
            selectedShortcutKeys = setOf(grok.shortcutKey, octopus.shortcutKey),
            appKeyOf = { item -> (item as? FolderEditorOrderItem.App)?.key },
            shortcutKeyOf = { item -> (item as? FolderEditorOrderItem.Shortcut)?.key },
            app = { null },
            shortcut = { key -> availableShortcuts.firstOrNull { it.key == key } },
            appOrder = emptyList(),
            shortcutOrder = availableShortcuts.map { it.key },
        )
        assertEquals(
            listOf("Hermes Agent", "Grok", "Grok Bot", "Octopus"),
            applied.map {
                when (it) {
                    is FolderEditorOrderItem.App -> it.label
                    is FolderEditorOrderItem.Shortcut -> it.label
                }
            },
        )
        val savedApps = applied.mapIndexedNotNull { index, item ->
            when (item) {
                is FolderEditorOrderItem.App -> null
                is FolderEditorOrderItem.Shortcut -> null
            }
        }.ifEmpty { folderDao.getAppsForFolder(folderId) }
        val savedShortcuts = applied.mapIndexedNotNull { index, item ->
            when (item) {
                is FolderEditorOrderItem.App -> null
                is FolderEditorOrderItem.Shortcut -> FolderShortcut(
                    folderId = folderId,
                    position = index,
                    packageName = browser.packageName,
                    shortcutId = item.key.substringAfterLast('|'),
                    userHandleString = "0",
                )
            }
        }
        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = savedApps,
            fallbackName = "Folder",
            shortcuts = savedShortcuts,
        )

        assertEquals(listOf("web-grok", "web-octopus"), folderDao.getShortcutsForFolder(folderId).map { it.shortcutId })
        assertEquals(listOf(1, 3), folderDao.getShortcutsForFolder(folderId).map { it.position })
        val savedOrder = buildFolderEntries(
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAppsForFolder(folderId),
            allApps = listOf(browser, hermes, grokBot),
            folderShortcuts = folderDao.getShortcutsForFolder(folderId),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(
                grok.shortcutKey to LiveShortcut(label = "Grok"),
                octopus.shortcutKey to LiveShortcut(label = "Octopus"),
            ),
        ).single().mixedItems.map { item ->
            when (item) {
                is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.App -> item.app.appLabel
                is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.Shortcut -> item.shortcut.label
            }
        }
        assertEquals(listOf("Hermes Agent", "Grok", "Grok Bot", "Octopus"), savedOrder)
        val stored = db.homeShortcutDao().getAllOnce().single { it.shortcutId == "web-octopus" }
        assertEquals(ShortcutPlacement.FOLDER_ONLY, stored.resolvedPlacement)
        assertTrue(
            topLevelHomeShortcuts(
                db.homeShortcutDao().getAllOnce(),
                folderDao.getAllFoldersOnce(),
                folderDao.getAllFolderShortcutsOnce(),
            ).isEmpty(),
        )
        val rendered = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser, hermes, grokBot),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(
                grok.shortcutKey to LiveShortcut(label = "Grok"),
                octopus.shortcutKey to LiveShortcut(label = "Octopus"),
            ),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertEquals(
            listOf("Grok", "Octopus"),
            rendered.filterIsInstance<HomeEntry.Folder>().single().shortcuts.map { it.label },
        )
        assertTrue(rendered.filterIsInstance<HomeEntry.Shortcut>().isEmpty())

        // Reload from persistence: one membership and the same mixed order survive reopening.
        val reloaded = buildFolderEntries(
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser, hermes, grokBot),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            liveShortcuts = mapOf(
                grok.shortcutKey to LiveShortcut(label = "Grok"),
                octopus.shortcutKey to LiveShortcut(label = "Octopus"),
            ),
        ).single()
        assertEquals(
            listOf("Hermes Agent", "Grok", "Grok Bot", "Octopus"),
            reloaded.mixedItems.map { item ->
                when (item) {
                    is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.App -> item.app.appLabel
                    is io.github.bonfiglioalessio.openlauncher.data.model.MixedFolderItem.Shortcut -> item.shortcut.label
                }
            },
        )
        assertEquals(1, folderDao.getShortcutsForFolder(folderId).count { it.shortcutId == "web-octopus" })
    }

    @Test
    fun `updateFolder and setFolderShortcuts collapse legacy duplicate shortcut rows`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        val folderId = repo.createFolder("AI", emptyList(), "Folder")
        val shortcutDao = db.homeShortcutDao()

        // Seed legacy duplicate rows with blank and canonical serials.
        shortcutDao.upsert(grok.copy(position = 0, userHandleString = "0"))
        shortcutDao.upsert(grok.copy(position = 1, userHandleString = "", placement = ShortcutPlacement.FOLDER_ONLY.id))
        assertEquals(2, shortcutDao.getAllOnce().size)

        repo.updateFolder(
            folderId = folderId,
            name = "AI",
            apps = emptyList(),
            fallbackName = "Folder",
            placement = FolderPlacement.HOME,
            shortcuts = listOf(FolderShortcut(folderId, 0, browser.packageName, "web-grok", "0")),
        )

        val afterUpdate = shortcutDao.getAllOnce()
        assertEquals(1, afterUpdate.size)
        assertEquals("0", afterUpdate.single().userHandleString)
        assertEquals(ShortcutPlacement.FOLDER_ONLY, afterUpdate.single().resolvedPlacement)
        assertEquals(listOf("web-grok"), folderDao.getShortcutsForFolder(folderId).map { it.shortcutId })
        assertEquals(listOf("0"), folderDao.getShortcutsForFolder(folderId).map { it.userHandleString })

        // setFolderShortcuts must collapse both home_shortcuts and folder_shortcuts duplicates.
        shortcutDao.upsert(grok.copy(position = 2, userHandleString = "", placement = ShortcutPlacement.FOLDER_ONLY.id))
        folderDao.upsertFolderShortcuts(
            listOf(FolderShortcut(folderId, 1, browser.packageName, "web-grok", "")),
        )
        repo.setFolderShortcuts(
            folderId,
            listOf(FolderShortcut(folderId, 0, browser.packageName, "web-grok", "")),
        )
        val afterSet = shortcutDao.getAllOnce()
        assertEquals(1, afterSet.size)
        assertEquals("0", afterSet.single().userHandleString)
        assertEquals(ShortcutPlacement.FOLDER_ONLY, afterSet.single().resolvedPlacement)
        assertEquals(listOf("0"), folderDao.getShortcutsForFolder(folderId).map { it.userHandleString })
        val observed = repo.observeAllShortcutRows().first()
        assertEquals(listOf("web-grok"), observed.map { it.shortcutId })
        assertEquals(listOf("0"), observed.map { it.userSerial })
        val rendered = buildHomeEntries(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            allApps = listOf(browser),
            shortcuts = afterSet,
            liveShortcuts = mapOf(grok.shortcutKey to LiveShortcut(label = "Grok")),
            folderShortcuts = folderDao.getAllFolderShortcutsOnce(),
        )
        assertEquals(
            listOf("web-grok"),
            rendered.filterIsInstance<HomeEntry.Folder>().single().shortcuts.map { it.shortcut.shortcutId },
        )
    }

    @Test
    fun `saveHomeLayout keeps selected shortcut on Home when draft moves folder to Drawer and restores removed member`() = runTest {
        val browser = app("Vanadium", "app.vanadium.browser")
        val grok = webShortcut("web-grok", "Grok")
        repo.addHomeShortcut(grok)
        val folderId = repo.createFolder("AI", emptyList(), "Folder")
        val draft = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            folderShortcutsByFolderId = mapOf(folderId to emptyList()),
        )
        val selected = FolderShortcut(folderId, 0, browser.packageName, "web-grok", "0")

        repo.saveHomeLayout(
            draft.applyFolderEdit(
                folderId = folderId,
                name = "AI",
                apps = emptyList(),
                fallbackName = "Folder",
                placement = FolderPlacement.DRAWER,
                shortcuts = listOf(selected),
            ),
            "Folder",
        )

        assertEquals(FolderPlacement.DRAWER, folderDao.getFolderById(folderId)!!.resolvedPlacement)
        assertEquals(listOf("web-grok"), folderDao.getShortcutsForFolder(folderId).map { it.shortcutId })
        assertEquals(ShortcutPlacement.HOME, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)
        assertEquals(
            listOf(grok.shortcutKey),
            topLevelHomeShortcuts(
                db.homeShortcutDao().getAllOnce(),
                folderDao.getAllFoldersOnce(),
                folderDao.getAllFolderShortcutsOnce(),
            ).map { it.shortcutKey },
        )

        // Removing the member from the drawer folder through the draft leaves Home placement alone.
        val reloaded = HomeEditDraft.fromStored(
            favorites = favoriteDao.getAllFavoritesOnce(),
            folders = folderDao.getAllFoldersOnce(),
            folderApps = folderDao.getAllFolderAppsOnce(),
            shortcuts = db.homeShortcutDao().getAllOnce(),
            folderShortcutsByFolderId = mapOf(folderId to folderDao.getShortcutsForFolder(folderId)),
        )
        repo.saveHomeLayout(
            reloaded.applyFolderEdit(
                folderId = folderId,
                name = "AI",
                apps = emptyList(),
                fallbackName = "Folder",
                placement = FolderPlacement.DRAWER,
                shortcuts = emptyList(),
            ),
            "Folder",
        )
        assertTrue(folderDao.getShortcutsForFolder(folderId).isEmpty())
        assertEquals(ShortcutPlacement.HOME, db.homeShortcutDao().getAllOnce().single().resolvedPlacement)
    }

    @Test
    fun `drawer-only folder mutations preserve top-level Home favorites`() = runTest {
        val a = app("A", "com.a")
        val b = app("B", "com.b")
        repo.toggleTopLevelFavorite(a)
        repo.toggleTopLevelFavorite(b)

        val drawerId = repo.createFolder("Drawer", listOf(a), "Folder", placement = FolderPlacement.DRAWER)
        assertEquals(listOf("com.a", "com.b"), favoriteDao.getAllFavoritesOnce().map { it.packageName })

        repo.moveAppToFolder(b, drawerId)
        assertEquals(listOf("com.a", "com.b"), favoriteDao.getAllFavoritesOnce().map { it.packageName })

        // Toggling B off then back on in a drawer-only folder leaves favorites untouched.
        assertFalse(repo.toggleAppInFolder(b, drawerId))
        assertTrue(repo.toggleAppInFolder(b, drawerId))
        assertEquals(listOf("com.a", "com.b"), favoriteDao.getAllFavoritesOnce().map { it.packageName })

        // Switching placement from Drawer to Home removes contained apps from top-level favorites.
        repo.updateFolder(
            folderId = drawerId,
            name = "HomeNow",
            apps = folderDao.getAppsForFolder(drawerId),
            fallbackName = "Folder",
            placement = FolderPlacement.HOME,
        )
        assertTrue(favoriteDao.getAllFavoritesOnce().isEmpty())
    }

}
sealed interface FolderEditorOrderItem {
    val key: String
    data class App(override val key: String, val label: String) : FolderEditorOrderItem
    data class Shortcut(override val key: String, val label: String) : FolderEditorOrderItem
}
