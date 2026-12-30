package io.github.bonfiglioalessio.openlauncher.ui.components

import android.os.Process
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.HomeEntry
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FolderPreviewItemsTest {

    private fun app(label: String, pkg: String) = AppInfo(
        appLabel = label,
        packageName = pkg,
        activityClassName = "$pkg.Main",
        userHandle = Process.myUserHandle(),
    )

    private fun shortcutItem(id: String, owner: AppInfo?) = HomeEntry.ShortcutItem(
        shortcut = HomeShortcut(
            position = 0,
            packageName = "com.vanadium.browser",
            shortcutId = id,
            label = id,
        ),
        app = owner,
        label = id,
    )

    @Test
    fun `folderPreviewItems takes apps first, then shortcut icons, capped at the limit`() {
        val vanadium = app("Vanadium", "com.vanadium.browser")
        val folder = HomeEntry.Folder(
            id = 1L,
            name = "AI",
            position = 0,
            apps = listOf(vanadium),
            totalStoredCount = 3,
            shortcutItems = listOf(shortcutItem("web-grok", vanadium), shortcutItem("web-octopus", null)),
        )

        val items = folderPreviewItems(folder, limit = 4)
        assertEquals(3, items.size)
        assertEquals(vanadium, (items[0] as FolderPreviewItem.App).app)
        assertEquals("web-grok", (items[1] as FolderPreviewItem.Shortcut).shortcutId)
        assertEquals(vanadium, (items[1] as FolderPreviewItem.Shortcut).app)
        assertEquals("web-octopus", (items[2] as FolderPreviewItem.Shortcut).shortcutId)
        assertNull((items[2] as FolderPreviewItem.Shortcut).app)

        val two = folderPreviewItems(folder, limit = 2)
        assertEquals(2, two.size)
        assertEquals(vanadium, (two[0] as FolderPreviewItem.App).app)
        assertEquals("web-grok", (two[1] as FolderPreviewItem.Shortcut).shortcutId)
    }
}
