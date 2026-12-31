package io.github.bonfiglioalessio.openlauncher.ui.home

import androidx.compose.runtime.Immutable
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.FavoriteApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.FolderShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.HomeFolder
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.homeFolderShortcutKeys
import io.github.bonfiglioalessio.openlauncher.data.model.homeShortcutKey
import io.github.bonfiglioalessio.openlauncher.data.model.normalizeFolderName
import java.text.Collator

@Immutable
sealed interface HomeEditEntry {
    val stableKey: String

    @Immutable
    data class App(val favorite: FavoriteApp) : HomeEditEntry {
        override val stableKey: String
            get() = "app:${favorite.packageName}|${favorite.userHandleString.ifBlank { "0" }}"
    }

    @Immutable
    data class Folder(
        val id: Long,
        val name: String,
        val placement: String = FolderPlacement.HOME.id,
        val customIcon: String? = null,
    ) : HomeEditEntry {
        override val stableKey: String get() = "folder:$id"

        val resolvedPlacement: FolderPlacement get() = FolderPlacement.fromId(placement)
    }

    @Immutable
    data class Shortcut(val shortcut: HomeShortcut) : HomeEditEntry {
        override val stableKey: String get() = "shortcut:${shortcut.shortcutKey}"
    }
}

/** Tie-break for entries stored at the same position: apps, then shortcuts, then folders. */
internal fun HomeEditEntry.typeOrder(): Int = when (this) {
    is HomeEditEntry.App -> 0
    is HomeEditEntry.Shortcut -> 1
    is HomeEditEntry.Folder -> 2
}

@Immutable
data class HomeEditDraft(
    val entries: List<HomeEditEntry>,
    val folderApps: Map<Long, List<FolderApp>>,
    val nextTempFolderId: Long = -1L,
    val ungroupedFolderIds: Set<Long> = emptySet(),
    /**
     * Folder shortcut memberships from storage, keyed by original folder id. A null map means the
     * caller did not load memberships (legacy drafts), so saving must leave existing memberships
     * untouched; a non-null map is authoritative for the folder ids it contains. Negative temp
     * folder ids carry memberships added while editing a new folder.
     */
    val folderShortcuts: Map<Long, List<FolderShortcut>>? = null,
    /** All stored shortcut rows known to the editor (top-level and folder members), for metadata. */
    val shortcutRows: List<HomeShortcut> = emptyList(),
) {
    fun shortcutsForFolder(folderId: Long): List<FolderShortcut> =
        folderShortcuts?.get(folderId).orEmpty().sortedBy { it.position }

    fun storedShortcut(shortcutKey: String): HomeShortcut? =
        shortcutRows.firstOrNull { it.shortcutKey == shortcutKey }

    /**
     * Saves one folder edit atomically from the editor's current draft: the name, placement, icon,
     * plain app members and selected folder shortcuts are applied in one draft update so a second
     * callback can never overwrite the shortcut selection.
     */
    fun applyFolderEdit(
        folderId: Long,
        name: String,
        apps: List<FolderApp>,
        fallbackName: String,
        privateKeys: Set<String> = emptySet(),
        placement: FolderPlacement? = null,
        customIcon: String? = null,
        shortcuts: List<FolderShortcut>? = null,
    ): HomeEditDraft = updateDraftFolder(
        folderId = folderId,
        name = name,
        apps = apps,
        fallbackName = fallbackName,
        privateKeys = privateKeys,
        placement = placement,
        customIcon = customIcon,
        shortcuts = shortcuts ?: shortcutsForFolder(folderId),
    )

    /** Applies a folder's selected shortcut memberships inside the outer layout draft. */
    fun setFolderShortcutMembers(
        folderId: Long,
        shortcuts: List<FolderShortcut>,
    ): HomeEditDraft {
        val folder = entries
            .filterIsInstance<HomeEditEntry.Folder>()
            .firstOrNull { it.id == folderId } ?: return this
        return applyFolderEdit(
            folderId = folderId,
            name = folder.name,
            apps = folderApps[folderId].orEmpty(),
            fallbackName = folder.name,
            placement = folder.resolvedPlacement,
            customIcon = folder.customIcon,
            shortcuts = shortcuts,
        )
    }

    private fun withKnownShortcut(shortcut: HomeShortcut): List<HomeShortcut> =
        if (shortcutRows.any { it.shortcutKey == shortcut.shortcutKey }) shortcutRows
        else shortcutRows + shortcut

    fun moveEntry(from: Int, to: Int): HomeEditDraft {
        if (from !in entries.indices || to !in entries.indices || from == to) return this
        val mutable = entries.toMutableList()
        mutable.add(to, mutable.removeAt(from))
        return copy(entries = mutable)
    }

    fun sortedAlphabetically(
        labelFor: (HomeEditEntry) -> String,
        collator: Collator = Collator.getInstance().apply { strength = Collator.PRIMARY },
    ): HomeEditDraft {
        if (entries.size <= 1) return this
        val sorted = entries.sortedWith { a, b ->
            val cmp = collator.compare(labelFor(a).trim(), labelFor(b).trim())
            if (cmp != 0) cmp else a.stableKey.compareTo(b.stableKey)
        }
        return if (sorted == entries) this else copy(entries = sorted)
    }

    fun removeEntry(index: Int): HomeEditDraft {
        if (index !in entries.indices) return this
        val mutableEntries = entries.toMutableList()
        val removed = mutableEntries.removeAt(index)
        val updatedFolderApps = if (removed is HomeEditEntry.Folder) {
            folderApps - removed.id
        } else {
            folderApps
        }
        val updatedFolderShortcuts = if (removed is HomeEditEntry.Folder && folderShortcuts != null) {
            folderShortcuts - removed.id
        } else {
            folderShortcuts
        }
        return copy(
            entries = mutableEntries,
            folderApps = updatedFolderApps,
            folderShortcuts = updatedFolderShortcuts,
        )
    }

    fun mergeAppIntoFolder(fromIndex: Int, targetFolderIndex: Int): HomeEditDraft {
        if (fromIndex !in entries.indices || targetFolderIndex !in entries.indices || fromIndex == targetFolderIndex) {
            return this
        }
        val dropped = entries[fromIndex]
        val targetFolder = entries[targetFolderIndex] as? HomeEditEntry.Folder ?: return this
        return when (dropped) {
            is HomeEditEntry.App -> {
                val existingApps = folderApps[targetFolder.id].orEmpty()
                val fav = dropped.favorite
                val favKey = "${fav.packageName}|${fav.userHandleString.ifBlank { "0" }}"
                val updatedList = if (existingApps.any { it.appKey == favKey }) {
                    existingApps
                } else {
                    existingApps + FolderApp(
                        folderId = targetFolder.id,
                        position = folderMixedNextPosition(
                            existingApps,
                            folderShortcuts?.get(targetFolder.id).orEmpty(),
                        ),
                        packageName = fav.packageName,
                        activityClassName = fav.activityClassName,
                        displayName = fav.displayName,
                        userHandleString = fav.userHandleString.ifBlank { "0" },
                    )
                }
                val mutableEntries = entries.toMutableList()
                mutableEntries.removeAt(fromIndex)
                copy(
                    entries = mutableEntries,
                    folderApps = folderApps + (targetFolder.id to updatedList),
                )
            }
            is HomeEditEntry.Shortcut -> {
                val shortcut = dropped.shortcut
                val existing = folderShortcuts?.get(targetFolder.id).orEmpty().sortedBy { it.position }
                val updatedList = if (existing.any { it.shortcutKey == shortcut.shortcutKey }) {
                    existing
                } else {
                    val targetApps = folderApps[targetFolder.id].orEmpty()
                    existing + FolderShortcut(
                        folderId = targetFolder.id,
                        position = folderMixedNextPosition(targetApps, existing),
                        packageName = shortcut.packageName,
                        shortcutId = shortcut.shortcutId,
                        userHandleString = shortcut.userSerial,
                    )
                }
                val mutableEntries = entries.toMutableList()
                mutableEntries.removeAt(fromIndex)
                copy(
                    entries = mutableEntries,
                    folderShortcuts = folderShortcuts.orEmpty() + (targetFolder.id to updatedList),
                    shortcutRows = withKnownShortcut(shortcut),
                )
            }
            is HomeEditEntry.Folder -> this
        }
    }

    fun createDraftFolder(
        name: String,
        apps: List<FolderApp>,
        fallbackName: String,
        privateKeys: Set<String> = emptySet(),
        placement: FolderPlacement = FolderPlacement.HOME,
        customIcon: String? = null,
        shortcuts: List<FolderShortcut> = emptyList(),
    ): HomeEditDraft {
        val tempId = nextTempFolderId
        val normalizedName = normalizeFolderName(name, fallbackName)
        val cleanApps = sanitizeFolderApps(tempId, apps, privateKeys)
        val cleanShortcuts = sanitizeFolderShortcuts(tempId, shortcuts, shortcutRows, privateKeys)
        val addedAppKeys = cleanApps.mapTo(HashSet()) { it.appKey }
        val addedShortcutKeys = cleanShortcuts.mapTo(HashSet()) { it.shortcutKey }
        val filteredEntries = entries.filterNot { entry ->
            when (entry) {
                is HomeEditEntry.App -> entry.topLevelAppKey in addedAppKeys
                is HomeEditEntry.Shortcut ->
                    placement.isOnHome && entry.shortcut.shortcutKey in addedShortcutKeys
                is HomeEditEntry.Folder -> false
            }
        }
        val newFolderShortcuts = folderShortcuts.orEmpty() + (tempId to cleanShortcuts)
        return copy(
            entries = filteredEntries + HomeEditEntry.Folder(
                id = tempId,
                name = normalizedName,
                placement = placement.id,
                customIcon = customIcon,
            ),
            folderApps = folderApps + (tempId to cleanApps),
            nextTempFolderId = tempId - 1L,
            folderShortcuts = newFolderShortcuts,
        )
    }

    fun updateDraftFolder(
        folderId: Long,
        name: String,
        apps: List<FolderApp>,
        fallbackName: String,
        privateKeys: Set<String> = emptySet(),
        placement: FolderPlacement? = null,
        customIcon: String? = null,
        shortcuts: List<FolderShortcut>? = null,
    ): HomeEditDraft {
        val existingFolder = entries
            .filterIsInstance<HomeEditEntry.Folder>()
            .firstOrNull { it.id == folderId } ?: return this
        val normalizedName = normalizeFolderName(name, fallbackName)
        val cleanApps = sanitizeFolderApps(folderId, apps, privateKeys)
        val effectivePlacement = placement ?: existingFolder.resolvedPlacement
        val hasFolderShortcuts = shortcuts != null || (folderShortcuts?.containsKey(folderId) == true)
        val cleanShortcuts = when {
            shortcuts != null -> sanitizeFolderShortcuts(folderId, shortcuts, shortcutRows, privateKeys)
            hasFolderShortcuts -> folderShortcuts?.get(folderId).orEmpty()
                .sortedBy { it.position }
                .mapIndexed { idx, item -> item.copy(folderId = folderId, position = idx) }
            else -> null
        }
        val oldApps = folderApps[folderId].orEmpty()
        val oldShortcuts = shortcutsForFolder(folderId)
        val alignedApps = alignAppPositions(cleanApps, oldApps, oldShortcuts, cleanShortcuts.orEmpty())
        val alignedShortcuts = alignShortcutPositions(cleanShortcuts.orEmpty(), oldShortcuts, oldApps, cleanApps, alignedApps)
        val addedAppKeys = alignedApps.mapTo(HashSet()) { it.appKey }
        val addedShortcutKeys = if (effectivePlacement.isOnHome) {
            alignedShortcuts.mapTo(HashSet()) { it.shortcutKey }
        } else {
            emptySet()
        }
        val updatedEntries = entries.mapNotNull { entry ->
            when (entry) {
                is HomeEditEntry.Folder -> if (entry.id == folderId) {
                    entry.copy(
                        name = normalizedName,
                        placement = effectivePlacement.id,
                        customIcon = customIcon,
                    )
                } else {
                    entry
                }
                is HomeEditEntry.App -> if (entry.topLevelAppKey in addedAppKeys) null else entry
                is HomeEditEntry.Shortcut -> when {
                    entry.shortcut.shortcutKey !in addedShortcutKeys -> entry
                    effectivePlacement.isOnHome -> null
                    // A folder saved as Drawer-only does not consume a top-level Home shortcut;
                    // restore its pre-folder placement instead of hiding it.
                    else -> entry
                }
            }
        }
        val updatedFolderShortcuts = if (cleanShortcuts != null) {
            folderShortcuts.orEmpty() + (folderId to alignedShortcuts)
        } else {
            folderShortcuts
        }
        val candidate = copy(
            entries = updatedEntries,
            folderApps = folderApps + (folderId to alignedApps),
            folderShortcuts = updatedFolderShortcuts,
        )
        // Removing a shortcut from a Home folder (or moving the folder off Home) restores the
        // placement it had before entering the folder; a Drawer-only shortcut stays off Home.
        val returnedKeys = homeFolderShortcutKeys() - candidate.homeFolderShortcutKeys()
        if (returnedKeys.isEmpty()) return candidate
        val existingTopKeys = updatedEntries.mapNotNullTo(HashSet()) { entry ->
            (entry as? HomeEditEntry.Shortcut)?.shortcut?.shortcutKey
        }
        val oldMemberships = folderShortcuts?.values.orEmpty().flatten()
        val restoredEntries = ArrayList<HomeEditEntry.Shortcut>(returnedKeys.size)
        var rows = shortcutRows
        for (key in returnedKeys) {
            val membership = oldMemberships.firstOrNull { it.shortcutKey == key }
            val stored = shortcutRows.firstOrNull { it.shortcutKey == key } ?: membership?.let {
                HomeShortcut(
                    position = it.position,
                    packageName = it.packageName,
                    shortcutId = it.shortcutId,
                    label = "",
                    userHandleString = it.userSerial,
                    placement = ShortcutPlacement.FOLDER_ONLY.id,
                )
            } ?: continue
            val row = stored.copy(userHandleString = stored.userSerial)
            if (!existingTopKeys.add(key)) continue
            val restoredPlacement = if (stored.resolvedPlacement == ShortcutPlacement.FOLDER_ONLY) {
                ShortcutPlacement.HOME
            } else {
                stored.resolvedPlacement
            }
            if (restoredPlacement.isOnHome) {
                restoredEntries.add(HomeEditEntry.Shortcut(
                    row.copy(placement = restoredPlacement.id),
                ))
            }
            if (rows.none { it.shortcutKey == key }) rows = rows + row
        }
        if (restoredEntries.isEmpty()) return candidate
        return candidate.copy(
            entries = updatedEntries + restoredEntries,
            shortcutRows = rows,
        )
    }

    private fun HomeEditDraft.homeFolderShortcutKeys(): Set<String> {
        val memberships = folderShortcuts ?: return emptySet()
        val homeFolderIds = entries
            .filterIsInstance<HomeEditEntry.Folder>()
            .filter { it.resolvedPlacement.isOnHome }
            .mapTo(HashSet()) { it.id }
        if (homeFolderIds.isEmpty()) return emptySet()
        return memberships.asSequence()
            .filter { (folderId, _) -> folderId in homeFolderIds }
            .flatMap { it.value }
            .mapTo(HashSet()) { it.shortcutKey }
    }

    fun ungroupDraftFolder(folderId: Long): HomeEditDraft {
        val folderIndex = entries.indexOfFirst { it is HomeEditEntry.Folder && it.id == folderId }
        if (folderIndex < 0) return this
        val contained = folderApps[folderId].orEmpty().sortedBy { it.position }
        val containedShortcuts = shortcutsForFolder(folderId)
        val existingTopKeys = entries.mapNotNullTo(HashSet()) { entry ->
            when (entry) {
                is HomeEditEntry.App -> entry.topLevelAppKey
                is HomeEditEntry.Shortcut -> entry.shortcut.shortcutKey
                is HomeEditEntry.Folder -> null
            }
        }

        val expandedEntries = ArrayList<HomeEditEntry>(contained.size + containedShortcuts.size)
        for (item in contained) {
            val key = item.appKey
            if (!existingTopKeys.add(key)) continue
            expandedEntries.add(
                HomeEditEntry.App(
                    FavoriteApp(
                        position = 0,
                        packageName = item.packageName,
                        activityClassName = item.activityClassName,
                        displayName = item.displayName,
                        userHandleString = item.userHandleString.ifBlank { "0" },
                    )
                )
            )
        }
        for (membership in containedShortcuts) {
            val stored = storedShortcut(membership.shortcutKey) ?: HomeShortcut(
                position = 0,
                packageName = membership.packageName,
                shortcutId = membership.shortcutId,
                label = "",
                userHandleString = membership.userSerial,
                placement = ShortcutPlacement.FOLDER_ONLY.id,
            )
            if (!existingTopKeys.add(stored.shortcutKey)) continue
            expandedEntries.add(HomeEditEntry.Shortcut(stored))
        }

        val mutableEntries = ArrayList<HomeEditEntry>(entries.size - 1 + expandedEntries.size)
        entries.forEachIndexed { idx, entry ->
            if (idx == folderIndex) {
                mutableEntries.addAll(expandedEntries)
            } else {
                mutableEntries.add(entry)
            }
        }
        return copy(
            entries = mutableEntries,
            folderApps = folderApps - folderId,
            folderShortcuts = folderShortcuts?.minus(folderId),
            ungroupedFolderIds = if (folderId > 0L) ungroupedFolderIds + folderId else ungroupedFolderIds,
        )
    }

    fun applySelectedApps(
        selectedApps: List<AppInfo>,
        privateKeys: Set<String> = emptySet(),
    ): HomeEditDraft {
        val cleanApps = selectedApps.filterNot { app ->
            app.isPrivateSpace || app.appKey in privateKeys
        }
        val selectedKeys = cleanApps.mapTo(HashSet()) { it.appKey }
        val kept = entries.filter { entry ->
            when (entry) {
                is HomeEditEntry.App -> entry.topLevelAppKey in selectedKeys
                is HomeEditEntry.Folder,
                is HomeEditEntry.Shortcut,
                -> true
            }
        }
        val existingTopKeys = kept.mapNotNullTo(HashSet()) { entry ->
            (entry as? HomeEditEntry.App)?.topLevelAppKey
        }
        val added = cleanApps.mapNotNull { app ->
            if (!existingTopKeys.add(app.appKey)) return@mapNotNull null
            HomeEditEntry.App(
                FavoriteApp(
                    position = 0,
                    packageName = app.packageName,
                    activityClassName = app.activityClassName,
                    displayName = app.appLabel,
                    userHandleString = app.userSerialNumber.toString(),
                ),
            )
        }
        return if (added.isEmpty() && kept == entries) this else copy(entries = kept + added)
    }

    companion object {
        fun fromStored(
            favorites: List<FavoriteApp>,
            folders: List<HomeFolder>,
            folderAppsByFolderId: Map<Long, List<FolderApp>>,
            shortcuts: List<HomeShortcut> = emptyList(),
            folderShortcutsByFolderId: Map<Long, List<FolderShortcut>>? = null,
        ): HomeEditDraft {
            val uniqueShortcuts = shortcuts.distinctBy { it.shortcutKey }
            val normalizedFolderShortcuts = folderShortcutsByFolderId?.let { grouped ->
                val folderIds = folders.mapTo(HashSet()) { it.id }
                val result = LinkedHashMap<Long, List<FolderShortcut>>()
                for (folderId in folderIds) {
                    result[folderId] = grouped[folderId].orEmpty()
                        .sortedBy { it.position }
                        .distinctBy { it.shortcutKey }
                        .map { item ->
                            // Keep the stored position: it shares one ordering space with folder apps.
                            item.copy(folderId = folderId, userHandleString = item.userSerial)
                        }
                }
                result
            }
            val hiddenShortcutKeys = if (normalizedFolderShortcuts != null) {
                homeFolderShortcutKeys(folders, normalizedFolderShortcuts.values.flatten())
            } else {
                emptySet()
            }
            val indexed = ArrayList<Pair<Int, HomeEditEntry>>(favorites.size + folders.size + uniqueShortcuts.size)
            favorites.forEach { fav ->
                indexed.add(fav.position to HomeEditEntry.App(fav))
            }
            folders.forEach { folder ->
                indexed.add(
                    folder.position to HomeEditEntry.Folder(
                        id = folder.id,
                        name = folder.name,
                        placement = folder.resolvedPlacement.id,
                        customIcon = folder.customIcon,
                    )
                )
            }
            uniqueShortcuts.forEach { shortcut ->
                if (!shortcut.isOnHome || shortcut.shortcutKey in hiddenShortcutKeys) return@forEach
                indexed.add(shortcut.position to HomeEditEntry.Shortcut(shortcut))
            }
            indexed.sortWith(
                compareBy<Pair<Int, HomeEditEntry>> { it.first }
                    .thenBy { it.second.typeOrder() }
                    .thenBy { it.second.stableKey }
            )
            return HomeEditDraft(
                entries = indexed.map { it.second },
                folderApps = folderAppsByFolderId,
                folderShortcuts = normalizedFolderShortcuts,
                shortcutRows = uniqueShortcuts,
            )
        }

        fun fromStored(
            favorites: List<FavoriteApp>,
            folders: List<HomeFolder>,
            folderApps: List<FolderApp>,
            shortcuts: List<HomeShortcut> = emptyList(),
            folderShortcutsByFolderId: Map<Long, List<FolderShortcut>>? = null,
        ): HomeEditDraft = fromStored(
            favorites = favorites,
            folders = folders,
            folderAppsByFolderId = folderApps
                .sortedBy { it.position }
                .groupBy { it.folderId },
            shortcuts = shortcuts,
            folderShortcutsByFolderId = folderShortcutsByFolderId,
        )
    }
}


/** Replaces the order of the entries identified by [orderedKeys] in-place, leaving all other entries in their slots. */
internal fun HomeEditDraft.reorderedByHomeKeys(orderedKeys: List<String>): HomeEditDraft {
    if (orderedKeys.isEmpty()) return this
    val byKey = entries.associateBy { it.stableKey }
    val ordered = orderedKeys.mapNotNull { byKey[it] }
    if (ordered.isEmpty()) return this
    val orderedSet = ordered.mapTo(HashSet()) { it.stableKey }
    val result = ArrayList<HomeEditEntry>(entries.size)
    var next = 0
    for (entry in entries) {
        if (entry.stableKey in orderedSet) {
            if (next < ordered.size) result.add(ordered[next++])
        } else {
            result.add(entry)
        }
    }
    while (next < ordered.size) result.add(ordered[next++])
    return if (result == entries) this else copy(entries = result)
}

private val HomeEditEntry.App.topLevelAppKey: String
    get() = "${favorite.packageName}|${favorite.userHandleString.ifBlank { "0" }}"

private fun sanitizeFolderApps(
    folderId: Long,
    apps: List<FolderApp>,
    privateKeys: Set<String>,
): List<FolderApp> {
    val seen = HashSet<String>(apps.size)
    val result = ArrayList<FolderApp>(apps.size)
    for (item in apps) {
        val normalizedUser = item.userHandleString.ifBlank { "0" }
        val key = "${item.packageName}|$normalizedUser"
        if (key in privateKeys || !seen.add(key)) continue
        result.add(
            item.copy(
                folderId = folderId,
                position = result.size,
                userHandleString = normalizedUser,
            )
        )
    }
    return result
}

private fun sanitizeFolderShortcuts(
    folderId: Long,
    shortcuts: List<FolderShortcut>,
    storedRows: List<HomeShortcut>,
    privateKeys: Set<String>,
): List<FolderShortcut> {
    val byKey = storedRows.associateBy { it.shortcutKey }
    val seen = HashSet<String>(shortcuts.size)
    val result = ArrayList<FolderShortcut>(shortcuts.size)
    for (item in shortcuts) {
        val stored = byKey[item.shortcutKey]
        val packageName = stored?.packageName ?: item.packageName
        val shortcutId = stored?.shortcutId ?: item.shortcutId
        val serial = stored?.userSerial ?: item.userSerial
        if (shortcutId.isBlank()) continue
        val key = homeShortcutKey(packageName, serial, shortcutId)
        if (key in seen) continue
        if ("$packageName|$serial" in privateKeys) continue
        seen.add(key)
        result.add(
            FolderShortcut(
                folderId = folderId,
                position = result.size,
                packageName = packageName,
                shortcutId = shortcutId,
                userHandleString = serial,
            )
        )
    }
    return result
}

/**
 * Keeps existing mixed positions for items that stay in the folder, and appends newly added
 * rows after the current maximum position of either type.
 */
internal fun folderMixedNextPosition(
    apps: List<FolderApp>,
    shortcuts: List<FolderShortcut>,
): Int = maxOf(
    apps.maxOfOrNull { it.position } ?: -1,
    shortcuts.maxOfOrNull { it.position } ?: -1,
) + 1

internal fun alignAppPositions(
    apps: List<FolderApp>,
    oldApps: List<FolderApp>,
    oldShortcuts: List<FolderShortcut>,
    shortcuts: List<FolderShortcut>,
): List<FolderApp> {
    val oldPositions = oldApps.associate { it.appKey to it.position }
    val nextStart = maxOf(
        oldApps.maxOfOrNull { it.position } ?: -1,
        oldShortcuts.maxOfOrNull { it.position } ?: -1,
        shortcuts.maxOfOrNull { it.position } ?: -1,
        apps.maxOfOrNull { it.position } ?: -1,
    ) + 1
    var next = nextStart
    return apps.map { app ->
        val pos = oldPositions[app.appKey] ?: next++
        app.copy(position = pos)
    }
}

internal fun alignShortcutPositions(
    shortcuts: List<FolderShortcut>,
    oldShortcuts: List<FolderShortcut>,
    oldApps: List<FolderApp>,
    apps: List<FolderApp>,
    alignedApps: List<FolderApp>,
): List<FolderShortcut> {
    val oldPositions = oldShortcuts.associate { it.shortcutKey to it.position }
    val nextStart = maxOf(
        oldApps.maxOfOrNull { it.position } ?: -1,
        oldShortcuts.maxOfOrNull { it.position } ?: -1,
        alignedApps.maxOfOrNull { it.position } ?: -1,
        shortcuts.maxOfOrNull { it.position } ?: -1,
        apps.maxOfOrNull { it.position } ?: -1,
    ) + 1
    var next = nextStart
    return shortcuts.map { shortcut ->
        val pos = oldPositions[shortcut.shortcutKey] ?: next++
        shortcut.copy(position = pos)
    }
}
