package io.github.bonfiglioalessio.openlauncher.data.db

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.di.MIGRATION_12_13
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class Migration12To13Test {

    private fun createV12Database(
        dbName: String,
        personalSchema: Boolean,
        oldHomeShortcuts: Boolean = false,
    ): SupportSQLiteDatabase {
        val context = RuntimeEnvironment.getApplication()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE favorite_apps (
                                position INTEGER NOT NULL PRIMARY KEY,
                                packageName TEXT NOT NULL,
                                activityClassName TEXT,
                                displayName TEXT NOT NULL,
                                userHandleString TEXT NOT NULL DEFAULT '0'
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE search_history (
                                appKey TEXT NOT NULL PRIMARY KEY,
                                packageName TEXT NOT NULL,
                                activityClassName TEXT,
                                userHandleString TEXT NOT NULL DEFAULT '0',
                                searchCount INTEGER NOT NULL DEFAULT 1,
                                lastSearchedAt INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE todo_tasks (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                text TEXT NOT NULL,
                                isDone INTEGER NOT NULL,
                                scheduledAt INTEGER,
                                allDay INTEGER NOT NULL,
                                createdAt INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "CREATE TABLE home_folders (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                "name TEXT NOT NULL, position INTEGER NOT NULL, placement TEXT NOT NULL DEFAULT 'home', " +
                                "customIcon TEXT, widgetId INTEGER, widgetPackageName TEXT, widgetUserSerial INTEGER, widgetHeight TEXT)"
                        )
                        if (personalSchema) {
                            db.execSQL(
                                "CREATE TABLE folder_apps (folderId INTEGER NOT NULL, position INTEGER NOT NULL, " +
                                    "packageName TEXT NOT NULL, activityClassName TEXT, displayName TEXT NOT NULL, " +
                                    "userHandleString TEXT NOT NULL DEFAULT '0', shortcutId TEXT NOT NULL DEFAULT '', " +
                                    "PRIMARY KEY(folderId, packageName, userHandleString, shortcutId))"
                            )
                        } else {
                            db.execSQL(
                                "CREATE TABLE folder_apps (folderId INTEGER NOT NULL, position INTEGER NOT NULL, " +
                                    "packageName TEXT NOT NULL, activityClassName TEXT, displayName TEXT NOT NULL, " +
                                    "userHandleString TEXT NOT NULL DEFAULT '0', " +
                                    "PRIMARY KEY(folderId, packageName, userHandleString))"
                            )
                            db.execSQL(
                                "CREATE TABLE folder_shortcuts (folderId INTEGER NOT NULL, position INTEGER NOT NULL, " +
                                    "packageName TEXT NOT NULL, shortcutId TEXT NOT NULL, " +
                                    "userHandleString TEXT NOT NULL DEFAULT '0', " +
                                    "PRIMARY KEY(folderId, packageName, shortcutId, userHandleString))"
                            )
                            db.execSQL("CREATE INDEX index_folder_shortcuts_folderId ON folder_shortcuts(folderId)")
                        }
                        db.execSQL("CREATE INDEX index_folder_apps_folderId ON folder_apps(folderId)")
                        if (oldHomeShortcuts) {
                            db.execSQL(
                                "CREATE TABLE home_shortcuts (position INTEGER NOT NULL, packageName TEXT NOT NULL, " +
                                    "shortcutId TEXT NOT NULL, label TEXT NOT NULL, " +
                                    "userHandleString TEXT NOT NULL DEFAULT '0', " +
                                    "PRIMARY KEY(packageName, shortcutId, userHandleString))"
                            )
                        } else {
                            db.execSQL(
                                "CREATE TABLE home_shortcuts (position INTEGER NOT NULL, packageName TEXT NOT NULL, " +
                                    "shortcutId TEXT NOT NULL, label TEXT NOT NULL, " +
                                    "userHandleString TEXT NOT NULL DEFAULT '0', placement TEXT NOT NULL DEFAULT 'home', " +
                                    "customLabel TEXT, customIcon TEXT, " +
                                    "PRIMARY KEY(packageName, shortcutId, userHandleString))"
                            )
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        return helper.writableDatabase
    }

    @Test
    fun `migrate upstream v12 to 13 keeps folders and folder shortcuts untouched`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val dbName = "migration_12_13_upstream_${System.nanoTime()}.db"
        val rawDb = createV12Database(dbName, personalSchema = false)
        rawDb.execSQL("INSERT INTO home_folders (id, name, position, placement) VALUES (1, 'Web', 0, 'home')")
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString) " +
                "VALUES (1, 0, 'com.whatsapp', 'com.whatsapp.Main', 'WhatsApp', '0')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_shortcuts (folderId, position, packageName, shortcutId, userHandleString) " +
                "VALUES (1, 1, 'com.android.chrome', 'pwa_1', '0')"
        )
        rawDb.execSQL(
            "INSERT INTO home_shortcuts (position, packageName, shortcutId, label, userHandleString, placement, customLabel, customIcon) " +
                "VALUES (2, 'com.android.chrome', 'pwa_1', 'Docs', '0', 'folder_only', 'My Docs', 'outline:LINK')"
        )
        rawDb.close()

        val roomDb = Room.databaseBuilder(context, OpenLauncherDatabase::class.java, dbName)
            .addMigrations(MIGRATION_12_13)
            .allowMainThreadQueries()
            .build()

        try {
            assertEquals(listOf("Web"), roomDb.folderDao().getAllFoldersOnce().map { it.name })
            assertEquals(
                listOf("com.whatsapp"),
                roomDb.folderDao().getAppsForFolder(1L).map { it.packageName },
            )
            val folderShortcut = roomDb.folderDao().getAllFolderShortcutsOnce().single()
            assertEquals("com.android.chrome", folderShortcut.packageName)
            assertEquals("pwa_1", folderShortcut.shortcutId)
            val shortcut = roomDb.homeShortcutDao().getAllOnce().single()
            assertEquals("Docs", shortcut.label)
            assertEquals("My Docs", shortcut.customLabel)
            assertEquals(ShortcutPlacement.FOLDER_ONLY, shortcut.resolvedPlacement)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `migrate personal v12 to 13 moves shortcut members to folder_shortcuts without losing data`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val dbName = "migration_12_13_personal_${System.nanoTime()}.db"
        val rawDb = createV12Database(dbName, personalSchema = true)
        rawDb.execSQL(
            "INSERT INTO favorite_apps (position, packageName, activityClassName, displayName, userHandleString) " +
                "VALUES (0, 'com.favorite', NULL, 'Favorite', '0')"
        )
        rawDb.execSQL(
            "INSERT INTO search_history (appKey, packageName, activityClassName, userHandleString, searchCount, lastSearchedAt) " +
                "VALUES ('com.searched|0', 'com.searched', NULL, '0', 4, 12345)"
        )
        rawDb.execSQL(
            "INSERT INTO todo_tasks (text, isDone, scheduledAt, allDay, createdAt) VALUES ('Task', 0, NULL, 0, 100)"
        )
        rawDb.execSQL("INSERT INTO home_folders (id, name, position, placement) VALUES (1, 'Web', 0, 'home')")
        rawDb.execSQL("INSERT INTO home_folders (id, name, position, placement) VALUES (2, 'Work', 1, 'drawer')")
        rawDb.execSQL(
            "INSERT INTO home_shortcuts (position, packageName, shortcutId, label, userHandleString, placement, customLabel, customIcon) " +
                "VALUES (2, 'com.android.chrome', 'pwa_existing', 'Docs', '0', 'home', 'My Docs', 'outline:LINK')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (1, 0, 'com.whatsapp', 'com.whatsapp.Main', 'WhatsApp', '0', '')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (1, 1, 'com.android.chrome', NULL, 'Docs', '0', 'pwa_existing')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (1, 2, 'com.android.chrome', NULL, 'Only In Folder', '0', 'pwa_only')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (2, 0, 'com.work.docs', NULL, 'Work Docs', '10', '')"
        )
        rawDb.close()

        val roomDb = Room.databaseBuilder(context, OpenLauncherDatabase::class.java, dbName)
            .addMigrations(MIGRATION_12_13)
            .allowMainThreadQueries()
            .build()

        try {
            assertEquals(listOf("Favorite"), roomDb.favoriteDao().getAllFavoritesOnce().map { it.displayName })
            assertEquals("Task", roomDb.todoTaskDao().getAllOnce().single().text)
            assertEquals(4, roomDb.searchHistoryDao().getByAppKey("com.searched|0")?.searchCount)
            assertEquals(listOf("Web", "Work"), roomDb.folderDao().getAllFoldersOnce().map { it.name })

            // Plain folder apps keep their folder and profile.
            val webApps = roomDb.folderDao().getAppsForFolder(1L)
            assertEquals(listOf("com.whatsapp"), webApps.map { it.packageName })
            val workApps = roomDb.folderDao().getAppsForFolder(2L)
            assertEquals(listOf("com.work.docs"), workApps.map { it.packageName })
            assertEquals("10", workApps.single().userHandleString)

            // Shortcut members moved to folder_shortcuts with their folder positions.
            val folderShortcuts = roomDb.folderDao().getAllFolderShortcutsOnce()
            assertEquals(listOf("pwa_existing", "pwa_only"), folderShortcuts.map { it.shortcutId })
            assertEquals(listOf(1, 2), folderShortcuts.map { it.position })

            // Existing shortcut metadata is untouched; a folder-only member that personal v12 kept
            // without a home_shortcuts row gets a FOLDER_ONLY row so the clean UI can resolve it.
            val shortcuts = roomDb.homeShortcutDao().getAllOnce().associateBy { it.shortcutId }
            assertEquals(setOf("pwa_existing", "pwa_only"), shortcuts.keys)
            val existing = shortcuts.getValue("pwa_existing")
            assertEquals("home", existing.placement)
            assertEquals("My Docs", existing.customLabel)
            assertEquals("outline:LINK", existing.customIcon)
            val folderOnly = shortcuts.getValue("pwa_only")
            assertEquals("Only In Folder", folderOnly.label)
            assertEquals(ShortcutPlacement.FOLDER_ONLY, folderOnly.resolvedPlacement)
            assertNull(folderOnly.customLabel)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `migrate personal v12 with old home_shortcuts adds missing columns before moving folder shortcuts`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val dbName = "migration_12_13_personal_old_home_shortcuts_${System.nanoTime()}.db"
        val rawDb = createV12Database(dbName, personalSchema = true, oldHomeShortcuts = true)
        rawDb.execSQL(
            "INSERT INTO favorite_apps (position, packageName, activityClassName, displayName, userHandleString) " +
                "VALUES (0, 'com.favorite', NULL, 'Favorite', '0')"
        )
        rawDb.execSQL("INSERT INTO home_folders (id, name, position, placement) VALUES (1, 'Web', 0, 'home')")
        rawDb.execSQL(
            "INSERT INTO home_shortcuts (position, packageName, shortcutId, label, userHandleString) " +
                "VALUES (1, 'com.android.chrome', 'pwa_existing', 'Docs', '0')"
        )
        rawDb.execSQL(
            "INSERT INTO home_shortcuts (position, packageName, shortcutId, label, userHandleString) " +
                "VALUES (2, 'com.android.chrome', 'pwa_only', 'Only In Folder', '0')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (1, 0, 'com.whatsapp', 'com.whatsapp.Main', 'WhatsApp', '0', '')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (1, 1, 'com.android.chrome', NULL, 'Docs', '0', 'pwa_existing')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (1, 2, 'com.android.chrome', NULL, 'Only In Folder', '0', 'pwa_only')"
        )
        // Another folder-only shortcut has no home_shortcuts row at all.
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString, shortcutId) " +
                "VALUES (1, 3, 'com.android.chrome', NULL, 'Synthesized', '0', 'pwa_missing')"
        )
        rawDb.close()

        val roomDb = Room.databaseBuilder(context, OpenLauncherDatabase::class.java, dbName)
            .addMigrations(MIGRATION_12_13)
            .allowMainThreadQueries()
            .build()

        try {
            assertEquals(listOf("Favorite"), roomDb.favoriteDao().getAllFavoritesOnce().map { it.displayName })
            assertEquals(listOf("Web"), roomDb.folderDao().getAllFoldersOnce().map { it.name })
            assertEquals(
                listOf("com.whatsapp"),
                roomDb.folderDao().getAppsForFolder(1L).map { it.packageName },
            )
            assertEquals(
                listOf("pwa_existing", "pwa_only", "pwa_missing"),
                roomDb.folderDao().getAllFolderShortcutsOnce().map { it.shortcutId },
            )

            val shortcuts = roomDb.homeShortcutDao().getAllOnce().associateBy { it.shortcutId }
            assertEquals(setOf("pwa_existing", "pwa_only", "pwa_missing"), shortcuts.keys)
            val existing = shortcuts.getValue("pwa_existing")
            assertEquals("Docs", existing.label)
            assertEquals(ShortcutPlacement.HOME, existing.resolvedPlacement)
            assertNull(existing.customLabel)
            assertNull(existing.customIcon)
            assertEquals(ShortcutPlacement.HOME, shortcuts.getValue("pwa_only").resolvedPlacement)
            val synthesized = shortcuts.getValue("pwa_missing")
            assertEquals("Synthesized", synthesized.label)
            assertEquals(ShortcutPlacement.FOLDER_ONLY, synthesized.resolvedPlacement)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
