package io.github.bonfiglioalessio.openlauncher.ui.home

import android.os.Process
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.FavoriteApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderApp
import io.github.bonfiglioalessio.openlauncher.data.model.HomeFolder
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import java.text.Collator
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HomeLayoutDraftTest {

    private val userHandle = Process.myUserHandle()

    private fun app(label: String, pkg: String, serial: Long = 0L, isPrivate: Boolean = false) = AppInfo(
        appLabel = label,
        packageName = pkg,
        activityClassName = "$pkg.Main",
        userHandle = userHandle,
        userSerialNumber = serial,
        isWorkProfile = serial > 0L && !isPrivate,
        isPrivateSpace = isPrivate,
    )

    @Test
    fun `fromStored interleaves apps and folders and mergeAppIntoFolder moves without duplicates`() {
        val fav0 = FavoriteApp(position = 0, packageName = "com.whatsapp", displayName = "WhatsApp", userHandleString = "0")
        val fav2 = FavoriteApp(position = 2, packageName = "com.chrome", displayName = "Chrome", userHandleString = "0")
        val folder1 = HomeFolder(id = 5L, name = "Social", position = 1)
        val folderApps = listOf(
            FolderApp(folderId = 5L, position = 0, packageName = "com.telegram", displayName = "Telegram", userHandleString = "0"),
        )

        val initial = HomeEditDraft.fromStored(listOf(fav0, fav2), listOf(folder1), folderApps)
        assertEquals(listOf("app:com.whatsapp|0", "folder:5", "app:com.chrome|0"), initial.entries.map { it.stableKey })

        // Drag WhatsApp (index 0) onto folder Social (index 1)
        val merged = initial.mergeAppIntoFolder(fromIndex = 0, targetFolderIndex = 1)
        assertEquals(listOf("folder:5", "app:com.chrome|0"), merged.entries.map { it.stableKey })
        assertEquals(
            listOf("com.telegram|0", "com.whatsapp|0"),
            merged.folderApps[5L]?.map { it.appKey },
        )

        // Merging Chrome again when Telegram is already there deduplicates cleanly
        val afterDupMerge = merged.mergeAppIntoFolder(fromIndex = 1, targetFolderIndex = 0)
        assertEquals(1, afterDupMerge.entries.size)
        assertEquals(3, afterDupMerge.folderApps[5L]?.size)
    }

    @Test
    fun `createDraftFolder updateDraftFolder and ungroupDraftFolder maintain consistency and exclude duplicates`() {
        val fav0 = FavoriteApp(position = 0, packageName = "com.whatsapp", displayName = "WhatsApp", userHandleString = "0")
        val fav1 = FavoriteApp(position = 1, packageName = "com.spotify", displayName = "Spotify", userHandleString = "0")
        val draft0 = HomeEditDraft.fromStored(listOf(fav0, fav1), emptyList(), emptyMap())

        // Create new folder containing WhatsApp + Signal -> strips top-level WhatsApp
        val signal = app("Signal", "org.signal")
        val whatsapp = app("WhatsApp", "com.whatsapp")
        val secret = app("Secret", "com.secret", serial = 15L, isPrivate = true)
        val draft1 = draft0.createDraftFolder(
            name = "Chat",
            apps = listOf(
                FolderApp(0L, 0, whatsapp.packageName, whatsapp.activityClassName, whatsapp.appLabel, "0"),
                FolderApp(0L, 1, signal.packageName, signal.activityClassName, signal.appLabel, "0"),
                FolderApp(0L, 2, secret.packageName, secret.activityClassName, secret.appLabel, "15"),
            ),
            fallbackName = "Folder",
            privateKeys = setOf(secret.appKey),
        )
        assertEquals(listOf("app:com.spotify|0", "folder:-1"), draft1.entries.map { it.stableKey })
        assertEquals(listOf("com.whatsapp|0", "org.signal|0"), draft1.folderApps[-1L]?.map { it.appKey })

        // Re-add Spotify inside folder via updateDraftFolder -> strips top-level Spotify
        val draft2 = draft1.updateDraftFolder(
            folderId = -1L,
            name = "Media & Chat",
            apps = listOf(
                FolderApp(-1L, 0, "com.whatsapp", null, "WhatsApp", "0"),
                FolderApp(-1L, 1, "com.spotify", null, "Spotify", "0"),
            ),
            fallbackName = "Folder",
            privateKeys = setOf(secret.appKey),
        )
        assertEquals(listOf("folder:-1"), draft2.entries.map { it.stableKey })
        assertEquals("Media & Chat", (draft2.entries.single() as HomeEditEntry.Folder).name)

        // Add WhatsApp back at top level manually (simulating explicit fav outside) -> ungroup should skip dup WhatsApp
        val draftWithFav = draft2.copy(
            entries = listOf(
                HomeEditEntry.App(fav0),
                HomeEditEntry.Folder(-1L, "Media & Chat"),
            )
        )
        val ungrouped = draftWithFav.ungroupDraftFolder(-1L)
        assertFalse(ungrouped.folderApps.containsKey(-1L))
        assertEquals(listOf("app:com.whatsapp|0", "app:com.spotify|0"), ungrouped.entries.map { it.stableKey })
        assertTrue(ungrouped.ungroupedFolderIds.isEmpty()) // negative temp ID doesn't need DB ungroup
    }

    @Test
    fun `sortedAlphabetically sorts mixed apps, folders, and shortcuts with custom labels and collator`() {
        val emptyDraft = HomeEditDraft(entries = emptyList(), folderApps = emptyMap())
        assertSame(emptyDraft, emptyDraft.sortedAlphabetically(labelFor = { it.stableKey }))

        val favZ = FavoriteApp(position = 0, packageName = "com.z", displayName = "Zebra", userHandleString = "0")
        val favA = FavoriteApp(position = 1, packageName = "com.a", displayName = "éditor", userHandleString = "0")
        val folderM = HomeFolder(id = 2L, name = "Media", position = 2)
        val shortcutB = HomeShortcut(position = 3, packageName = "com.tools", shortcutId = "s1", label = "Backup")

        val draft = HomeEditDraft.fromStored(
            favorites = listOf(favZ, favA),
            folders = listOf(folderM),
            folderAppsByFolderId = emptyMap(),
            shortcuts = listOf(shortcutB),
        )
        val customLabels = mapOf("app:com.z|0" to "Alpha")
        val sorted = draft.sortedAlphabetically(
            labelFor = { entry ->
                when (entry) {
                    is HomeEditEntry.App -> {
                        val key = "app:${entry.favorite.packageName}|${entry.favorite.userHandleString}"
                        customLabels[key] ?: entry.favorite.displayName
                    }
                    is HomeEditEntry.Folder -> entry.name
                    is HomeEditEntry.Shortcut -> entry.shortcut.label
                }
            },
            collator = Collator.getInstance(Locale.US).apply { strength = Collator.PRIMARY },
        )

        assertEquals(
            listOf("app:com.z|0", "shortcut:com.tools|0|s1", "app:com.a|0", "folder:2"),
            sorted.entries.map { it.stableKey },
        )
        // Sorting an already-sorted draft returns the same instance.
        assertSame(
            sorted,
            sorted.sortedAlphabetically(
                labelFor = { entry ->
                    when (entry) {
                        is HomeEditEntry.App -> {
                            val key = "app:${entry.favorite.packageName}|${entry.favorite.userHandleString}"
                            customLabels[key] ?: entry.favorite.displayName
                        }
                        is HomeEditEntry.Folder -> entry.name
                        is HomeEditEntry.Shortcut -> entry.shortcut.label
                    }
                },
                collator = Collator.getInstance(Locale.US).apply { strength = Collator.PRIMARY },
            ),
        )
    }

    @Test
    fun `reorderedByHomeKeys moves listed entries into their home slots and keeps other entries in place`() {
        val favA = FavoriteApp(position = 0, packageName = "com.a", displayName = "A", userHandleString = "0")
        val favB = FavoriteApp(position = 1, packageName = "com.b", displayName = "B", userHandleString = "0")
        val folder = HomeFolder(id = 2L, name = "Folder", position = 2)
        val offHome = FavoriteApp(position = 3, packageName = "com.off", displayName = "Off", userHandleString = "0")

        val draft = HomeEditDraft.fromStored(
            favorites = listOf(favA, favB, offHome),
            folders = listOf(folder),
            folderAppsByFolderId = emptyMap(),
        )
        assertEquals(
            listOf("app:com.a|0", "app:com.b|0", "folder:2", "app:com.off|0"),
            draft.entries.map { it.stableKey },
        )

        val reordered = draft.reorderedByHomeKeys(
            listOf("folder:2", "app:com.b|0", "app:com.a|0"),
        )
        assertEquals(
            listOf("folder:2", "app:com.b|0", "app:com.a|0", "app:com.off|0"),
            reordered.entries.map { it.stableKey },
        )
        assertSame(draft, draft.reorderedByHomeKeys(listOf("app:com.a|0", "app:com.b|0", "folder:2")))
    }

    @Test
    fun `mergeAppIntoFolder accepts a pinned shortcut and keeps two web apps of one browser apart`() {
        val folder = HomeFolder(id = 7L, name = "AI", position = 0)
        val grok = HomeShortcut(position = 1, packageName = "com.vanadium.browser", shortcutId = "web-grok", label = "Grok")
        val octopus = HomeShortcut(position = 2, packageName = "com.vanadium.browser", shortcutId = "web-octopus", label = "Octopus")
        val vanadium = FavoriteApp(position = 3, packageName = "com.vanadium.browser", displayName = "Vanadium")

        val draft = HomeEditDraft.fromStored(
            favorites = listOf(vanadium),
            folders = listOf(folder),
            folderAppsByFolderId = emptyMap(),
            shortcuts = listOf(grok, octopus),
        )
        // Drag Grok onto folder (index 0 -> folder at index 1 after Grok)
        val withGrok = draft.mergeAppIntoFolder(fromIndex = 1, targetFolderIndex = 0)
        assertEquals(listOf("folder:7", "shortcut:com.vanadium.browser|0|web-octopus", "app:com.vanadium.browser|0"), withGrok.entries.map { it.stableKey })
        assertEquals(listOf("com.vanadium.browser|0|web-grok"), withGrok.folderApps[7L]?.map { it.memberKey })
        assertEquals("web-grok", withGrok.folderApps[7L]?.single()?.shortcutId)
        assertTrue(withGrok.folderApps[7L]?.single()?.activityClassName == null)

        // Drag Octopus in too; both shortcuts of com.vanadium.browser coexist.
        val withBoth = withGrok.mergeAppIntoFolder(fromIndex = 1, targetFolderIndex = 0)
        assertEquals(
            listOf("com.vanadium.browser|0|web-grok", "com.vanadium.browser|0|web-octopus"),
            withBoth.folderApps[7L]?.map { it.memberKey },
        )
        assertEquals(listOf(0, 1), withBoth.folderApps[7L]?.map { it.position })

        // Merging the same shortcut again is a no-op duplicate-wise.
        val again = withBoth.copy(entries = withBoth.entries + HomeEditEntry.Shortcut(grok))
        val duplicate = again.mergeAppIntoFolder(fromIndex = again.entries.lastIndex, targetFolderIndex = 0)
        assertEquals(2, duplicate.folderApps[7L]?.size)

        // The plain browser app is a distinct member from its web-app shortcuts.
        val withBrowser = duplicate.mergeAppIntoFolder(fromIndex = 1, targetFolderIndex = 0)
        assertEquals(
            listOf(
                "com.vanadium.browser|0|web-grok",
                "com.vanadium.browser|0|web-octopus",
                "com.vanadium.browser|0",
            ),
            withBrowser.folderApps[7L]?.map { it.memberKey },
        )
        assertEquals(listOf("folder:7"), withBrowser.entries.map { it.stableKey })
    }

    @Test
    fun `ungroupDraftFolder returns shortcut members to top-level Home and skips duplicates`() {
        val folder = HomeFolder(id = 9L, name = "AI", position = 0)
        val grok = HomeShortcut(position = 1, packageName = "com.vanadium.browser", shortcutId = "web-grok", label = "Grok")
        val octopus = HomeShortcut(position = 2, packageName = "com.vanadium.browser", shortcutId = "web-octopus", label = "Octopus")
        val draft = HomeEditDraft.fromStored(
            favorites = emptyList(),
            folders = listOf(folder),
            folderAppsByFolderId = mapOf(
                9L to listOf(
                    FolderApp(9L, 0, "com.whatsapp", "com.whatsapp.Main", "WhatsApp", "0"),
                    FolderApp(9L, 1, "com.vanadium.browser", null, "Grok", "0", shortcutId = "web-grok"),
                    FolderApp(9L, 2, "com.vanadium.browser", null, "Octopus", "0", shortcutId = "web-octopus"),
                )
            ),
            shortcuts = listOf(octopus),
        )
        val ungrouped = draft.ungroupDraftFolder(9L)
        assertFalse(ungrouped.folderApps.containsKey(9L))
        assertEquals(
            listOf(
                "app:com.whatsapp|0",
                "shortcut:com.vanadium.browser|0|web-grok",
                "shortcut:com.vanadium.browser|0|web-octopus",
            ),
            ungrouped.entries.map { it.stableKey },
        )
        assertEquals(listOf(9L), ungrouped.ungroupedFolderIds.toList())
        val ungroupedOctopus = ungrouped.entries.filterIsInstance<HomeEditEntry.Shortcut>()
            .first { it.shortcut.shortcutId == "web-octopus" }.shortcut
        assertEquals("Octopus", ungroupedOctopus.label)
    }

    @Test
    fun `createDraftFolder and updateDraftFolder remove pinned shortcuts added as members`() {
        val grok = HomeShortcut(position = 0, packageName = "com.vanadium.browser", shortcutId = "web-grok", label = "Grok")
        val draft = HomeEditDraft.fromStored(
            favorites = emptyList(),
            folders = emptyList(),
            folderAppsByFolderId = emptyMap(),
            shortcuts = listOf(grok),
        )
        val created = draft.createDraftFolder(
            name = "AI",
            apps = listOf(
                FolderApp(0L, 0, "com.vanadium.browser", null, "Grok", "0", shortcutId = "web-grok"),
            ),
            fallbackName = "Folder",
        )
        assertTrue(created.entries.none { it is HomeEditEntry.Shortcut })
        assertEquals(listOf("folder:-1"), created.entries.map { it.stableKey })
        assertEquals(listOf("com.vanadium.browser|0|web-grok"), created.folderApps[-1L]?.map { it.memberKey })

        // Adding a shortcut by editing a folder removes its top-level row as well.
        val edited = HomeEditDraft.fromStored(
            favorites = emptyList(),
            folders = listOf(HomeFolder(id = 4L, name = "AI", position = 0)),
            folderAppsByFolderId = emptyMap(),
            shortcuts = listOf(grok),
        ).updateDraftFolder(
            folderId = 4L,
            name = "AI",
            apps = listOf(
                FolderApp(4L, 0, "com.vanadium.browser", null, "Grok", "0", shortcutId = "web-grok"),
            ),
            fallbackName = "Folder",
        )
        assertTrue(edited.entries.none { it is HomeEditEntry.Shortcut })
    }

    @Test
    fun `fromStored does not re-add a shortcut that already is a folder member as top-level`() {
        val grok = HomeShortcut(position = 0, packageName = "com.vanadium.browser", shortcutId = "web-grok", label = "Grok")
        val octopus = HomeShortcut(position = 1, packageName = "com.vanadium.browser", shortcutId = "web-octopus", label = "Octopus")
        val draft = HomeEditDraft.fromStored(
            favorites = emptyList(),
            folders = listOf(HomeFolder(id = 3L, name = "AI", position = 2)),
            folderAppsByFolderId = mapOf(
                3L to listOf(
                    FolderApp(3L, 0, "com.vanadium.browser", null, "Grok", "0", shortcutId = "web-grok"),
                )
            ),
            // A stale top-level row for Grok must be ignored; Octopus stays top-level.
            shortcuts = listOf(grok, octopus),
        )
        assertEquals(
            listOf("shortcut:com.vanadium.browser|0|web-octopus", "folder:3"),
            draft.entries.map { it.stableKey },
        )
        assertEquals(listOf("com.vanadium.browser|0|web-grok"), draft.folderApps[3L]?.map { it.memberKey })
    }

    @Test
    fun `sanitizeFolderApps keeps same-package shortcuts distinct and drops private apps`() {
        val rows = listOf(
            FolderApp(1L, 0, "com.vanadium.browser", null, "Grok", "0", shortcutId = "web-grok"),
            FolderApp(1L, 1, "com.vanadium.browser", null, "Grok", "0", shortcutId = "web-grok"),
            FolderApp(1L, 2, "com.vanadium.browser", null, "Octopus", "0", shortcutId = "web-octopus"),
            FolderApp(1L, 3, "com.vanadium.browser", "com.vanadium.browser.Main", "Vanadium", "0"),
            FolderApp(1L, 4, "com.secret", "com.secret.Main", "Vault", "15"),
            FolderApp(1L, 5, "com.vanadium.browser", null, "Work Grok", "10", shortcutId = "web-grok"),
        )
        val clean = sanitizeFolderApps(
            folderId = 1L,
            apps = rows,
            privateKeys = setOf("com.secret|15"),
        )
        assertEquals(
            listOf(
                "com.vanadium.browser|0|web-grok",
                "com.vanadium.browser|0|web-octopus",
                "com.vanadium.browser|0",
                "com.vanadium.browser|10|web-grok",
            ),
            clean.map { it.memberKey },
        )
        assertEquals(listOf(0, 1, 2, 3), clean.map { it.position })
    }

    @Test
    fun `applySelectedApps updates top-level apps, preserves folders and shortcuts, and rejects Private Space`() {
        val favA = FavoriteApp(position = 0, packageName = "com.a", displayName = "Alpha", userHandleString = "0")
        val favB = FavoriteApp(position = 1, packageName = "com.b", displayName = "Beta", userHandleString = "0")
        val folder = HomeFolder(id = 2L, name = "Folder", position = 2)
        val shortcut = HomeShortcut(
            position = 3,
            packageName = "com.tools",
            shortcutId = "s1",
            label = "Timer",
            userHandleString = "0",
        )
        val draft = HomeEditDraft.fromStored(
            favorites = listOf(favA, favB),
            folders = listOf(folder),
            folderAppsByFolderId = emptyMap(),
            shortcuts = listOf(shortcut),
        )

        val appB = app("Beta", "com.b")
        val appC = app("Gamma", "com.c")
        val privateByFlag = app("Secret", "com.secret", isPrivate = true)
        val privateByKey = app("Vault", "com.vault", serial = 11L)

        val updated = draft.applySelectedApps(
            selectedApps = listOf(appC, appB, privateByFlag, privateByKey),
            privateKeys = setOf(privateByKey.appKey),
        )

        assertEquals(
            listOf("app:com.b|0", "folder:2", "shortcut:com.tools|0|s1", "app:com.c|0"),
            updated.entries.map { it.stableKey },
        )
        assertSame(
            updated,
            updated.applySelectedApps(listOf(appB, appC)),
        )
    }
}
