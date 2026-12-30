package io.github.bonfiglioalessio.openlauncher.data.db

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import io.github.bonfiglioalessio.openlauncher.data.model.FolderApp
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.di.MIGRATION_10_11
import io.github.bonfiglioalessio.openlauncher.di.MIGRATION_11_12
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class Migration11To12Test {

    private fun createV11Database(dbName: String): SupportSQLiteDatabase {
        val context = RuntimeEnvironment.getApplication()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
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
                            "CREATE TABLE home_folders (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, " +
                                "position INTEGER NOT NULL, placement TEXT NOT NULL DEFAULT 'home', customIcon TEXT, " +
                                "widgetId INTEGER, widgetPackageName TEXT, widgetUserSerial INTEGER, widgetHeight TEXT)"
                        )
                        db.execSQL(
                            "CREATE TABLE folder_apps (folderId INTEGER NOT NULL, position INTEGER NOT NULL, packageName TEXT NOT NULL, " +
                                "activityClassName TEXT, displayName TEXT NOT NULL, userHandleString TEXT NOT NULL DEFAULT '0', " +
                                "PRIMARY KEY(folderId, packageName, userHandleString))"
                        )
                        db.execSQL("CREATE INDEX index_folder_apps_folderId ON folder_apps(folderId)")
                        db.execSQL(
                            "CREATE TABLE home_shortcuts (position INTEGER NOT NULL, packageName TEXT NOT NULL, " +
                                "shortcutId TEXT NOT NULL, label TEXT NOT NULL, userHandleString TEXT NOT NULL DEFAULT '0', " +
                                "PRIMARY KEY(packageName, shortcutId, userHandleString))"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        return helper.writableDatabase
    }

    @Test
    fun `migrate 11 to 12 keeps folders and folder apps and adds shortcutId`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val dbName = "migration_11_12_${System.nanoTime()}.db"
        val rawDb = createV11Database(dbName)
        rawDb.execSQL("INSERT INTO home_folders (id, name, position, placement, customIcon) VALUES (1, 'Social', 0, 'home', NULL)")
        rawDb.execSQL("INSERT INTO home_folders (id, name, position, placement, customIcon) VALUES (2, 'Work', 1, 'drawer', NULL)")
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString) " +
                "VALUES (1, 0, 'com.whatsapp', 'com.whatsapp.Main', 'WhatsApp', '0')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString) " +
                "VALUES (1, 1, 'com.work.docs', NULL, 'Docs', '10')"
        )
        rawDb.execSQL(
            "INSERT INTO folder_apps (folderId, position, packageName, activityClassName, displayName, userHandleString) " +
                "VALUES (2, 0, 'com.telegram', 'com.telegram.Main', 'Telegram', '')"
        )
        rawDb.execSQL("INSERT INTO home_shortcuts (position, packageName, shortcutId, label, userHandleString) VALUES (1, 'com.android.chrome', 'pwa_1', 'Docs', '0')")
        rawDb.close()

        val roomDb = Room.databaseBuilder(context, OpenLauncherDatabase::class.java, dbName)
            .addMigrations(MIGRATION_10_11, MIGRATION_11_12)
            .allowMainThreadQueries()
            .build()

        try {
            // The folderId index is recreated and the table keeps the expected shape.
            val indexColumns = ArrayList<String>()
            roomDb.openHelper.readableDatabase
                .query("PRAGMA index_info(index_folder_apps_folderId)")
                .use { cursor ->
                    while (cursor.moveToNext()) indexColumns.add(cursor.getString(2))
                }
            assertEquals(listOf("folderId"), indexColumns)
            val pkColumns = ArrayList<String>()
            roomDb.openHelper.readableDatabase
                .query("PRAGMA table_info(folder_apps)")
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        if (cursor.getInt(cursor.getColumnIndexOrThrow("pk")) > 0) {
                            pkColumns.add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                        }
                    }
                }
            assertEquals(
                setOf("folderId", "packageName", "userHandleString", "shortcutId"),
                pkColumns.toSet(),
            )

            val folders = roomDb.folderDao().getAllFoldersOnce()
            assertEquals(listOf("Social", "Work"), folders.map { it.name })

            val socialApps = roomDb.folderDao().getAppsForFolder(1L)
            assertEquals(
                listOf(
                    Triple("com.whatsapp", "com.whatsapp.Main", "WhatsApp"),
                    Triple("com.work.docs", null, "Docs"),
                ),
                socialApps.map { Triple(it.packageName, it.activityClassName, it.displayName) },
            )
            socialApps.forEach { row ->
                assertEquals("", row.shortcutId)
                assertEquals(if (row.packageName == "com.work.docs") "10" else "0", row.userHandleString)
            }
            val workApps = roomDb.folderDao().getAppsForFolder(2L)
            assertEquals(1, workApps.size)
            assertEquals("com.telegram", workApps.single().packageName)
            // Legacy empty userHandleString is preserved as stored.
            assertEquals("", workApps.single().userHandleString)
            assertEquals("", workApps.single().shortcutId)

            // New shortcut members can coexist with the plain app of the same package.
            roomDaoInsertShortcutMember(roomDb, folderId = 1L, position = 2, shortcutId = "web-grok", label = "Grok")
            roomDaoInsertShortcutMember(roomDb, folderId = 1L, position = 3, shortcutId = "web-octopus", label = "Octopus")
            val after = roomDb.folderDao().getAppsForFolder(1L)
            assertEquals(4, after.size)
            assertEquals(
                listOf("com.whatsapp|0", "com.work.docs|10", "com.vanadium.browser|0|web-grok", "com.vanadium.browser|0|web-octopus"),
                after.map { it.memberKey },
            )
            // Deleting the plain app of a package leaves shortcut members alone.
            roomDb.folderDao().deleteAppFromFolder(1L, "com.whatsapp", "0")
            assertEquals(3, roomDb.folderDao().getAppsForFolder(1L).size)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `migrate 11 to 12 keeps shortcuts with home placement and folder shortcut members`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val dbName = "migration_11_12_shortcuts_${System.nanoTime()}.db"
        val rawDb = createV11Database(dbName)
        rawDb.execSQL("INSERT INTO home_folders (id, name, position, placement) VALUES (1, 'Web', 0, 'home')")
        rawDb.execSQL("INSERT INTO home_shortcuts (position, packageName, shortcutId, label, userHandleString) VALUES (1, 'com.android.chrome', 'pwa_1', 'Docs', '0')")
        rawDb.close()

        val roomDb = Room.databaseBuilder(context, OpenLauncherDatabase::class.java, dbName)
            .addMigrations(MIGRATION_10_11, MIGRATION_11_12)
            .allowMainThreadQueries()
            .build()

        try {
            val shortcuts = roomDb.homeShortcutDao().getAllOnce()
            assertEquals(1, shortcuts.size)
            assertEquals("Docs", shortcuts[0].label)
            assertEquals(ShortcutPlacement.HOME.id, shortcuts[0].placement)
            assertNull(shortcuts[0].customLabel)
            assertNull(shortcuts[0].customIcon)

            roomDb.homeShortcutDao().updatePlacement("com.android.chrome", "pwa_1", "0", ShortcutPlacement.BOTH.id)
            roomDb.homeShortcutDao().updateCustomLabel("com.android.chrome", "pwa_1", "0", "My Docs")
            roomDb.homeShortcutDao().updateCustomIcon("com.android.chrome", "pwa_1", "0", "outline:FOLDER_FILES")
            roomDb.folderDao().upsertFolderApps(
                listOf(
                    FolderApp(
                        folderId = 1L,
                        position = 0,
                        packageName = "com.android.chrome",
                        displayName = "Docs",
                        userHandleString = "0",
                        shortcutId = "pwa_1",
                    )
                )
            )

            val updated = roomDb.homeShortcutDao().getAllOnce().single()
            assertEquals(ShortcutPlacement.BOTH, updated.resolvedPlacement)
            assertEquals("My Docs", updated.customLabel)
            assertEquals("outline:FOLDER_FILES", updated.customIcon)
            val folderShortcutRows = roomDb.folderDao().getAllFolderShortcutsOnce()
            assertEquals(1, folderShortcutRows.size)
            assertEquals("com.android.chrome|0|pwa_1", folderShortcutRows.single().memberKey)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    private suspend fun roomDaoInsertShortcutMember(
        roomDb: OpenLauncherDatabase,
        folderId: Long,
        position: Int,
        shortcutId: String,
        label: String,
    ) {
        val app = FolderApp(
            folderId = folderId,
            position = position,
            packageName = "com.vanadium.browser",
            activityClassName = null,
            displayName = label,
            userHandleString = "0",
            shortcutId = shortcutId,
        )
        roomDb.folderDao().upsertFolderApps(listOf(app))
    }
}
