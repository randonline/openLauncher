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

/**
 * A member of a favorites folder: either an installed app ([shortcutId] is empty) or a pinned
 * app shortcut ([shortcutId] set, e.g. a browser web app owned by `app.vanadium.browser`).
 *
 * Rows are keyed by `(folderId, packageName, userHandleString, shortcutId)`; plain apps store
 * `""` as shortcutId (SQLite unique keys treat NULLs as distinct, so empty-string makes the key
 * airtight). Callers still dedupe by [memberKey].
 */
@Immutable
@Entity(
    tableName = "folder_apps",
    primaryKeys = ["folderId", "packageName", "userHandleString", "shortcutId"],
    indices = [Index(value = ["folderId"])],
)
data class FolderApp(
    val folderId: Long,
    val position: Int,
    val packageName: String,
    val activityClassName: String? = null,
    val displayName: String,
    val userHandleString: String = "0",
    /** Shortcut id when this member is a pinned shortcut; empty for the installed app itself. */
    val shortcutId: String = "",
) {
    val userSerial: String get() = userHandleString.ifBlank { "0" }

    /** Key of the owning app (`package|userSerial`), like [AppInfo.appKey]. */
    val appKey: String get() = "$packageName|$userSerial"

    /** True when this member is a pinned shortcut rather than the installed app itself. */
    val isShortcut: Boolean get() = shortcutId.isNotEmpty()

    /** Key of this member: the owning app for plain apps, package|serial|shortcutId for shortcuts. */
    val memberKey: String
        get() = if (isShortcut) homeShortcutKey(packageName, userSerial, shortcutId) else appKey
}

@Immutable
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
        /**
         * Shortcut members (pinned web apps etc.) in stored order. Empty for folders without
         * shortcuts; [apps] holds the plain app members in the same stored order.
         */
        val shortcutItems: List<ShortcutItem> = emptyList(),
    ) : HomeEntry {
        override val stableKey: String get() = "folder:$id"

        val hasMembers: Boolean get() = apps.isNotEmpty() || shortcutItems.isNotEmpty()

        /** Feature-branch alias: shortcut members as top-level [HomeEntry.Shortcut]s. */
        val shortcuts: List<HomeEntry.Shortcut>
            get() = shortcutItems.mapNotNull { item ->
                item.app?.let { owner ->
                    HomeEntry.Shortcut(
                        position = item.shortcut.position,
                        shortcut = item.shortcut,
                        app = owner,
                        label = item.label,
                        isEnabled = item.isEnabled,
                        disabledMessage = item.disabledMessage,
                        systemLabel = item.systemLabel,
                    )
                }
            }

        val totalItemCount: Int get() = apps.size + shortcutItems.size
    }

    /**
     * A shortcut member of a folder: the stored [shortcut], the installed app that owns it
     * ([app], null while the app is unavailable, e.g. paused or uninstalled) and its live state.
     */
    @Immutable
    data class ShortcutItem(
        val shortcut: HomeShortcut,
        val app: AppInfo?,
        val label: String,
        val isEnabled: Boolean = true,
        val disabledMessage: String? = null,
        val systemLabel: String = label,
    ) {
        val stableKey: String get() = "shortcut:${shortcut.shortcutKey}"
    }

    /** An app shortcut on Home; [app] is the installed app that owns it. */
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

private fun folderAppToShortcut(entry: FolderApp): HomeShortcut = HomeShortcut(
    position = entry.position,
    packageName = entry.packageName,
    shortcutId = entry.shortcutId,
    label = entry.displayName,
    userHandleString = entry.userSerial,
)

/**
 * Resolves every given folder and its stored members against the installed apps and the live
 * shortcut state, keeping stored order. Paused/absent/Private Space apps are skipped, and
 * shortcut members whose live shortcut was deleted are skipped too (like top-level shortcuts).
 * Shared by Home and the app drawer.
 */
fun buildFolderEntries(
    folders: List<HomeFolder>,
    folderApps: List<FolderApp>,
    allApps: List<AppInfo>,
    /** Shortcuts the system still knows, by [HomeShortcut.shortcutKey]; null when it cannot be asked. */
    liveShortcuts: Map<String, LiveShortcut>? = null,
    folderShortcuts: List<FolderShortcut> = emptyList(),
    shortcuts: List<HomeShortcut> = emptyList(),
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
        val seenInFolder = HashSet<String>(rawFolderApps.size)
        val resolvedInFolder = ArrayList<AppInfo>(rawFolderApps.size)
        val resolvedShortcuts = ArrayList<HomeEntry.ShortcutItem>()
        for (entry in rawFolderApps) {
            val owner = resolveAppForPersistedKey(
                packageName = entry.packageName,
                userHandleString = entry.userHandleString,
                appsByKey = appsByKey,
                personalByPackage = personalByPackage,
            )
            val shortcutId = entry.shortcutId.takeIf { it.isNotEmpty() }
            if (shortcutId == null) {
                val resolved = owner ?: continue
                if (seenInFolder.add(resolved.appKey)) {
                    resolvedInFolder.add(resolved)
                }
            } else {
                if (!seenInFolder.add(entry.memberKey)) continue
                val shortcut = folderAppToShortcut(entry)
                val live = if (liveShortcuts != null) liveShortcuts[shortcut.shortcutKey] ?: continue else null
                resolvedShortcuts.add(
                    HomeEntry.ShortcutItem(
                        shortcut = shortcut,
                        app = owner,
                        label = live?.label?.takeIf { it.isNotBlank() } ?: entry.displayName,
                        isEnabled = live?.isEnabled ?: true,
                        disabledMessage = live?.disabledMessage,
                    )
                )
            }
        }
        val rawFolderShortcuts = groupedFolderShortcuts[folder.id].orEmpty()
        for (fs in rawFolderShortcuts) {
            val resolved = resolvedShortcutsByKey[fs.shortcutKey] ?: continue
            if (!seenInFolder.add(fs.shortcutKey)) continue
            resolvedShortcuts.add(
                HomeEntry.ShortcutItem(
                    shortcut = resolved.shortcut,
                    app = resolved.app,
                    label = resolved.label,
                    isEnabled = resolved.isEnabled,
                    disabledMessage = resolved.disabledMessage,
                    systemLabel = resolved.systemLabel,
                )
            )
        }
        HomeEntry.Folder(
            id = folder.id,
            name = folder.name,
            position = folder.position,
            apps = resolvedInFolder,
            totalStoredCount = rawFolderApps.size + rawFolderShortcuts.size,
            customIcon = folder.customIcon,
            widget = folder.storedWidget,
            widgetHeight = folder.resolvedWidgetHeight,
            shortcutItems = resolvedShortcuts,
        )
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

    val seenShortcutKeys = HashSet<String>(shortcuts.size)
    val shortcutEntries = ArrayList<HomeEntry>(shortcuts.size)
    for (shortcut in shortcuts) {
        // The owning app must be installed and usable (not paused, not Private Space).
        val app = resolveAppForPersistedKey(
            packageName = shortcut.packageName,
            userHandleString = shortcut.userHandleString,
            appsByKey = appsByKey,
            personalByPackage = personalByPackage,
        ) ?: continue
        val key = shortcut.shortcutKey
        if (!seenShortcutKeys.add(key)) continue
        val live = if (liveShortcuts != null) liveShortcuts[key] ?: continue else null
        shortcutEntries.add(
            HomeEntry.Shortcut(
                position = shortcut.position,
                shortcut = shortcut,
                app = app,
                label = live?.label?.takeIf { it.isNotBlank() } ?: shortcut.label,
                isEnabled = live?.isEnabled ?: true,
                disabledMessage = live?.disabledMessage,
            )
        )
    }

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
