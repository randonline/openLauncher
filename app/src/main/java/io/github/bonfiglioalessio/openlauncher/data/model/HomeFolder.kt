package io.github.bonfiglioalessio.openlauncher.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.bonfiglioalessio.openlauncher.data.notification.AppNotificationPreview

const val MAX_FOLDER_NAME_LENGTH = 24

/** Where a folder is shown: on Home, in the app drawer, or both. */
enum class FolderPlacement(val id: String) {
    HOME("home"),
    DRAWER("drawer"),
    BOTH("both");

    val isOnHome: Boolean get() = this != DRAWER
    val isInDrawer: Boolean get() = this != HOME

    companion object {
        fun fromId(id: String?): FolderPlacement =
            entries.firstOrNull { it.id == id?.trim() } ?: HOME
    }
}

/** How folders placed in the drawer are listed. */
enum class DrawerFoldersMode(val id: String) {
    /** Each folder sits in the A–Z list under its own name, between the apps. */
    SORTED("sorted"),

    /** Folders are collected in their own section above the Work profile. */
    SECTION("section");

    companion object {
        fun fromId(id: String?): DrawerFoldersMode =
            entries.firstOrNull { it.id == id?.trim() } ?: SORTED
    }
}

/** How folder icons are drawn: on the rounded card or as a bare icon with no backdrop or border. */
enum class FolderIconStyle(val id: String) {
    CARD("card"),
    BARE("bare");

    companion object {
        fun fromId(id: String?): FolderIconStyle =
            entries.firstOrNull { it.id == id?.trim() } ?: CARD
    }
}

/** How a folder opens when tapped: bottom sheet or centered popup window. */
enum class FolderOpenStyle(val id: String) {
    BOTTOM_SHEET("bottom_sheet"),
    POPUP("popup");

    companion object {
        fun fromId(id: String?): FolderOpenStyle =
            entries.firstOrNull { it.id == id?.trim() } ?: BOTTOM_SHEET
    }
}

@Immutable
@Entity(tableName = "home_folders")
data class HomeFolder(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val position: Int,
    val placement: String = FolderPlacement.HOME.id,
    /** Optional [AppIconOverride] id for the folder icon; null shows the app preview. */
    val customIcon: String? = null,
    val widgetId: Int? = null,
    val widgetPackageName: String? = null,
    val widgetUserSerial: Long? = null,
    val widgetHeight: String? = null,
) {
    val resolvedPlacement: FolderPlacement get() = FolderPlacement.fromId(placement)

    val isOnHome: Boolean get() = resolvedPlacement.isOnHome

    val isInDrawer: Boolean get() = resolvedPlacement.isInDrawer

    val storedWidget: StoredHomeWidget?
        get() {
            val id = widgetId ?: return null
            val pkg = widgetPackageName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val serial = widgetUserSerial ?: return null
            if (id <= 0 || serial < 0L) return null
            return StoredHomeWidget(
                appWidgetId = id,
                packageName = pkg,
                userSerialNumber = serial,
            )
        }

    val resolvedWidgetHeight: WidgetCarouselHeight
        get() = WidgetCarouselHeight.fromId(widgetHeight)
}

@Immutable
@Entity(
    tableName = "folder_apps",
    primaryKeys = ["folderId", "packageName", "userHandleString"],
    indices = [Index(value = ["folderId"])],
)
data class FolderApp(
    val folderId: Long,
    val position: Int,
    val packageName: String,
    val activityClassName: String? = null,
    val displayName: String,
    val userHandleString: String = "0",
) {
    val appKey: String get() = "$packageName|${userHandleString.ifBlank { "0" }}"
}

@Immutable
@Entity(
    tableName = "folder_shortcuts",
    primaryKeys = ["folderId", "packageName", "shortcutId", "userHandleString"],
    indices = [Index(value = ["folderId"])],
)
data class FolderShortcut(
    val folderId: Long,
    val position: Int,
    val packageName: String,
    val shortcutId: String,
    val userHandleString: String = "0",
) {
    val userSerial: String get() = userHandleString.ifBlank { "0" }
    val appKey: String get() = "$packageName|$userSerial"
    val shortcutKey: String get() = homeShortcutKey(packageName, userSerial, shortcutId)
}



/**
 * Result of applying the folder picker's checkbox selection to the current mixed folder order.
 * Existing rows keep their order; newly checked apps and shortcuts append in picker order.
 */
fun <T> applyFolderPickerSelection(
    current: List<T>,
    selectedAppKeys: Set<String>,
    selectedShortcutKeys: Set<String>,
    appKeyOf: (T) -> String?,
    shortcutKeyOf: (T) -> String?,
    app: (String) -> T?,
    shortcut: (String) -> T?,
    appOrder: List<String>,
    shortcutOrder: List<String>,
    keepMissingApps: (T) -> Boolean = { false },
): List<T> {
    val kept = current.filter { item ->
        val appKey = appKeyOf(item)
        if (appKey != null) appKey in selectedAppKeys || keepMissingApps(item)
        else shortcutKeyOf(item) in selectedShortcutKeys
    }
    val keptApps = kept.mapNotNull(appKeyOf).toHashSet()
    val keptShortcuts = kept.mapNotNull(shortcutKeyOf).toHashSet()
    val addedApps = appOrder.asSequence()
        .filter { it in selectedAppKeys && it !in keptApps }
        .mapNotNull(app)
        .toList()
    val addedShortcuts = shortcutOrder.asSequence()
        .filter { it in selectedShortcutKeys && it !in keptShortcuts }
        .mapNotNull(shortcut)
        .toList()
    return kept + addedApps + addedShortcuts
}

@Immutable
sealed interface MixedFolderItem {
    val stableKey: String

    @Immutable
    data class App(
        val app: AppInfo,
        val position: Int = 0,
        override val stableKey: String = "app:${app.appKey}",
    ) : MixedFolderItem

    @Immutable
    data class Shortcut(
        val shortcut: HomeEntry.Shortcut,
        val position: Int = shortcut.position,
        override val stableKey: String = shortcut.stableKey,
    ) : MixedFolderItem
}

@Immutable
sealed interface HomeEntry {
    val position: Int
    val stableKey: String

    @Immutable
    data class App(
        override val position: Int,
        val appInfo: AppInfo,
    ) : HomeEntry {
        override val stableKey: String get() = "app:${appInfo.appKey}"
    }

    @Immutable
    data class Folder(
        val id: Long,
        val name: String,
        override val position: Int,
        val apps: List<AppInfo>,
        val totalStoredCount: Int,
        val customIcon: String? = null,
        val widget: StoredHomeWidget? = null,
        val widgetHeight: WidgetCarouselHeight = WidgetCarouselHeight.MEDIUM,
        val shortcuts: List<HomeEntry.Shortcut> = emptyList(),
        /** Unified folder order: each app or shortcut appears exactly once, in stored order. */
        val mixedItems: List<MixedFolderItem> = buildMixedFolderItems(apps, shortcuts),
    ) : HomeEntry {
        override val stableKey: String get() = "folder:$id"
        val totalItemCount: Int get() = mixedItems.size
    }

    /** An app shortcut on Home, in a folder, or in the app list; [app] is the installed app that owns it. */
    @Immutable
    data class Shortcut(
        override val position: Int,
        val shortcut: HomeShortcut,
        val app: AppInfo,
        val label: String,
        val isEnabled: Boolean = true,
        val disabledMessage: String? = null,
        val systemLabel: String = label,
    ) : HomeEntry {
        override val stableKey: String get() = "shortcut:${shortcut.shortcutKey}"
    }
}

private fun HomeEntry.typeOrder(): Int = when (this) {
    is HomeEntry.App -> 0
    is HomeEntry.Shortcut -> 1
    is HomeEntry.Folder -> 2
}

fun normalizeFolderName(raw: String, fallback: String): String =
    raw.trim()
        .take(MAX_FOLDER_NAME_LENGTH)
        .trim()
        .ifEmpty { fallback.take(MAX_FOLDER_NAME_LENGTH).ifEmpty { "Folder" } }

private fun resolveAppForPersistedKey(
    packageName: String,
    userHandleString: String,
    appsByKey: Map<String, AppInfo>,
    personalByPackage: Map<String, AppInfo>,
): AppInfo? {
    val normalizedSerial = userHandleString.ifBlank { "0" }
    val key = "$packageName|$normalizedSerial"
    return appsByKey[key]
        ?: if (normalizedSerial == "0") personalByPackage[packageName] else null
}

/**
 * Resolves stored shortcuts against the installed apps, skipping paused, absent, or Private Space
 * owning apps, and dropping shortcuts the system no longer reports when [liveShortcuts] is non-null.
 */
fun resolveShortcutEntries(
    shortcuts: List<HomeShortcut>,
    allApps: List<AppInfo>,
    liveShortcuts: Map<String, LiveShortcut>? = null,
): List<HomeEntry.Shortcut> {
    if (shortcuts.isEmpty() || allApps.isEmpty()) return emptyList()
    val appsByKey = HashMap<String, AppInfo>(allApps.size)
    val personalByPackage = HashMap<String, AppInfo>(allApps.size)
    for (app in allApps) {
        if (app.isPrivateSpace || app.isProfilePaused) continue
        appsByKey[app.appKey] = app
        if (app.userSerialNumber == 0L) {
            personalByPackage.putIfAbsent(app.packageName, app)
        }
    }
    val seenShortcutKeys = HashSet<String>(shortcuts.size)
    val result = ArrayList<HomeEntry.Shortcut>(shortcuts.size)
    for (shortcut in shortcuts) {
        val app = resolveAppForPersistedKey(
            packageName = shortcut.packageName,
            userHandleString = shortcut.userHandleString,
            appsByKey = appsByKey,
            personalByPackage = personalByPackage,
        ) ?: continue
        val key = shortcut.shortcutKey
        if (!seenShortcutKeys.add(key)) continue
        val live = if (liveShortcuts != null) liveShortcuts[key] ?: continue else null
        val systemLabel = live?.label?.takeIf { it.isNotBlank() } ?: shortcut.label
        result.add(
            HomeEntry.Shortcut(
                position = shortcut.position,
                shortcut = shortcut,
                app = app,
                label = shortcut.effectiveLabel(live?.label),
                isEnabled = live?.isEnabled ?: true,
                disabledMessage = live?.disabledMessage,
                systemLabel = systemLabel,
            ),
        )
    }
    return result
}

/**
 * Resolves every given folder and its stored apps and shortcuts against the installed apps,
 * merging both streams by their shared position so apps and shortcuts can interleave. Paused,
 * absent, and Private Space apps are skipped. Shared by Home and the app drawer.
 */
fun buildFolderEntries(
    folders: List<HomeFolder>,
    folderApps: List<FolderApp>,
    allApps: List<AppInfo>,
    folderShortcuts: List<FolderShortcut> = emptyList(),
    shortcuts: List<HomeShortcut> = emptyList(),
    liveShortcuts: Map<String, LiveShortcut>? = null,
): List<HomeEntry.Folder> {
    val appsByKey = HashMap<String, AppInfo>(allApps.size)
    val personalByPackage = HashMap<String, AppInfo>(allApps.size)
    for (app in allApps) {
        if (app.isPrivateSpace || app.isProfilePaused) continue
        appsByKey[app.appKey] = app
        if (app.userSerialNumber == 0L) {
            personalByPackage.putIfAbsent(app.packageName, app)
        }
    }

    val groupedFolderApps = folderApps
        .sortedBy { it.position }
        .groupBy { it.folderId }
    val resolvedShortcutsByKey = if (folderShortcuts.isEmpty() || shortcuts.isEmpty()) {
        emptyMap()
    } else {
        resolveShortcutEntries(shortcuts, allApps, liveShortcuts).associateBy { it.shortcut.shortcutKey }
    }
    val groupedFolderShortcuts = folderShortcuts
        .sortedBy { it.position }
        .groupBy { it.folderId }

    return folders.map { folder ->
        val rawFolderApps = groupedFolderApps[folder.id].orEmpty()
        val rawFolderShortcuts = groupedFolderShortcuts[folder.id].orEmpty()
        val resolvedAppsByKey = LinkedHashMap<String, AppInfo>(rawFolderApps.size)
        val resolvedShortcutsByKeyForFolder = LinkedHashMap<String, HomeEntry.Shortcut>(rawFolderShortcuts.size)
        val mixedEntries = ArrayList<Triple<String, Int, MixedFolderItem>>(
            rawFolderApps.size + rawFolderShortcuts.size,
        )
        // Apps and shortcuts live in separate tables; a shared position is the cross-type order.
        for (item in rawFolderApps.sortedWith(compareBy<FolderApp> { it.position }.thenBy { it.appKey })) {
            val resolved = resolveAppForPersistedKey(
                packageName = item.packageName,
                userHandleString = item.userHandleString,
                appsByKey = appsByKey,
                personalByPackage = personalByPackage,
            ) ?: continue
            if (resolvedAppsByKey.putIfAbsent(resolved.appKey, resolved) != null) continue
            val key = "app:${resolved.appKey}"
            mixedEntries.add(Triple(key, item.position, MixedFolderItem.App(resolved, position = item.position)))
        }
        for (item in rawFolderShortcuts.sortedWith(compareBy<FolderShortcut> { it.position }.thenBy { it.shortcutKey })) {
            val resolved = resolvedShortcutsByKey[item.shortcutKey] ?: continue
            if (resolvedShortcutsByKeyForFolder.putIfAbsent(item.shortcutKey, resolved) != null) continue
            val key = "shortcut:${resolved.stableKey}"
            mixedEntries.add(
                Triple(
                    key,
                    item.position,
                    MixedFolderItem.Shortcut(resolved.copy(position = item.position), position = item.position),
                ),
            )
        }
        val mixed = mixedEntries
            .sortedWith(
                compareBy<Triple<String, Int, MixedFolderItem>> { it.second }
                    .thenBy { if (it.third is MixedFolderItem.App) 0 else 1 }
                    .thenBy { it.first },
            )
            .map { it.third }
        HomeEntry.Folder(
            id = folder.id,
            name = folder.name,
            position = folder.position,
            apps = resolvedAppsByKey.values.toList(),
            totalStoredCount = rawFolderApps.size + rawFolderShortcuts.size,
            customIcon = folder.customIcon,
            widget = folder.storedWidget,
            widgetHeight = folder.resolvedWidgetHeight,
            shortcuts = resolvedShortcutsByKeyForFolder.values.toList(),
            mixedItems = mixed,
        )
    }
}

/** Builds the default unified order for callers that construct a folder directly. */
fun buildMixedFolderItems(
    apps: List<AppInfo>,
    shortcuts: List<HomeEntry.Shortcut>,
): List<MixedFolderItem> {
    val merged = ArrayList<Triple<Int, Int, MixedFolderItem>>(apps.size + shortcuts.size)
    apps.forEachIndexed { idx, app -> merged.add(Triple(idx, 0, MixedFolderItem.App(app, position = idx))) }
    shortcuts.forEachIndexed { idx, shortcut ->
        merged.add(Triple(apps.size + idx, 1, MixedFolderItem.Shortcut(shortcut, position = apps.size + idx)))
    }
    return merged.sortedWith(
        compareBy<Triple<Int, Int, MixedFolderItem>> { it.first }.thenBy { it.second },
    ).map { it.third }
}

/** Keys of shortcuts that belong to a folder shown on Home (their folder row is their Home entry). */
internal fun homeFolderShortcutKeys(
    folders: List<HomeFolder>,
    folderShortcuts: List<FolderShortcut>,
): Set<String> {
    if (folderShortcuts.isEmpty()) return emptySet()
    val homeFolderIds = folders.filter { it.isOnHome }.mapTo(HashSet()) { it.id }
    return folderShortcuts
        .asSequence()
        .filter { it.folderId in homeFolderIds }
        .mapTo(HashSet()) { it.shortcutKey }
}

/**
 * Shortcuts shown at top level on Home: [HomeShortcut.isOnHome] rows that are not already members
 * of a Home folder. Legacy/promoted folder-member rows keep their single row but never duplicate
 * at top level; drawer-only folders do not hide a Home shortcut.
 */
fun topLevelHomeShortcuts(
    shortcuts: List<HomeShortcut>,
    folders: List<HomeFolder>,
    folderShortcuts: List<FolderShortcut>,
): List<HomeShortcut> {
    val inHomeFolder = homeFolderShortcutKeys(folders, folderShortcuts)
    val seen = HashSet<String>(shortcuts.size)
    return shortcuts.filter { shortcut ->
        shortcut.isOnHome &&
            shortcut.shortcutKey !in inHomeFolder &&
            seen.add(shortcut.shortcutKey)
    }
}

fun buildHomeEntries(
    favorites: List<FavoriteApp>,
    folders: List<HomeFolder>,
    folderApps: List<FolderApp>,
    allApps: List<AppInfo>,
    shortcuts: List<HomeShortcut> = emptyList(),
    /** Shortcuts the system still knows, by [HomeShortcut.shortcutKey]; null when it cannot be asked. */
    liveShortcuts: Map<String, LiveShortcut>? = null,
    folderShortcuts: List<FolderShortcut> = emptyList(),
): List<HomeEntry> {
    val appsByKey = HashMap<String, AppInfo>(allApps.size)
    val personalByPackage = HashMap<String, AppInfo>(allApps.size)
    for (app in allApps) {
        if (app.isPrivateSpace || app.isProfilePaused) continue
        appsByKey[app.appKey] = app
        if (app.userSerialNumber == 0L) {
            personalByPackage.putIfAbsent(app.packageName, app)
        }
    }

    val seenFavKeys = HashSet<String>(favorites.size)
    val topLevelApps = ArrayList<HomeEntry>(favorites.size)
    for (fav in favorites) {
        val resolved = resolveAppForPersistedKey(
            packageName = fav.packageName,
            userHandleString = fav.userHandleString,
            appsByKey = appsByKey,
            personalByPackage = personalByPackage,
        ) ?: continue
        if (!seenFavKeys.add(resolved.appKey)) continue
        topLevelApps.add(HomeEntry.App(position = fav.position, appInfo = resolved))
    }

    val folderEntries = buildFolderEntries(
        folders = folders.filter { it.isOnHome },
        folderApps = folderApps,
        allApps = allApps,
        folderShortcuts = folderShortcuts,
        shortcuts = shortcuts,
        liveShortcuts = liveShortcuts,
    )

    val hiddenByHomeFolder = homeFolderShortcutKeys(folders, folderShortcuts)
    val shortcutEntries = resolveShortcutEntries(
        shortcuts = shortcuts.filter { it.isOnHome && it.shortcutKey !in hiddenByHomeFolder },
        allApps = allApps,
        liveShortcuts = liveShortcuts,
    )

    return (topLevelApps + shortcutEntries + folderEntries).sortedWith(
        compareBy<HomeEntry> { it.position }
            .thenBy { it.typeOrder() }
            .thenBy { it.stableKey }
    )
}

fun aggregateFolderNotifications(
    folderApps: List<AppInfo>,
    previews: Map<String, AppNotificationPreview>,
    showPreviews: Boolean,
): Int {
    if (!showPreviews || folderApps.isEmpty() || previews.isEmpty()) return 0
    var total = 0
    for (app in folderApps) {
        total += previews[app.appKey]?.count ?: 0
    }
    return total
}
