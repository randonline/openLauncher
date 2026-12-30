package io.github.bonfiglioalessio.openlauncher.data.repository

import androidx.room.withTransaction
import io.github.bonfiglioalessio.openlauncher.data.db.FavoriteDao
import io.github.bonfiglioalessio.openlauncher.data.db.FolderDao
import io.github.bonfiglioalessio.openlauncher.data.db.OpenLauncherDatabase
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.FavoriteApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.MAX_CUSTOM_APP_LABEL_LENGTH
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.FolderShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.HomeFolder
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.StoredHomeWidget
import io.github.bonfiglioalessio.openlauncher.data.model.WidgetCarouselHeight
import io.github.bonfiglioalessio.openlauncher.data.model.homeShortcutKey
import io.github.bonfiglioalessio.openlauncher.data.model.normalizeFolderName
import io.github.bonfiglioalessio.openlauncher.data.backup.RestoredFolder
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditDraft
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class FolderWidgetUpdateResult(
    val applied: Boolean,
    val previousWidgetId: Int?,
)

@Singleton
class HomeFolderRepository @Inject constructor(
    private val database: OpenLauncherDatabase,
    private val favoriteDao: FavoriteDao,
    private val folderDao: FolderDao,
) {
    private val shortcutDao get() = database.homeShortcutDao()

    fun observeHomeShortcuts(): Flow<List<HomeShortcut>> = shortcutDao.observeAll()

    /** Shortcut members stored inside folders, as [HomeShortcut] rows (for the pinned-set sync). */
    fun observeFolderShortcutMembers(): Flow<List<HomeShortcut>> = folderDao.observeAllFolderApps().map { rows ->
        rows.mapNotNull { row ->
            row.shortcutId.takeIf { it.isNotEmpty() }?.let { shortcutId ->
                HomeShortcut(
                    position = row.position,
                    packageName = row.packageName,
                    shortcutId = shortcutId,
                    label = row.displayName,
                    userHandleString = row.userHandleString,
                )
            }
        }
    }

    /** Shortcut members stored inside folders, as [FolderShortcut] rows (feature-branch API). */
    fun observeAllFolderShortcuts(): Flow<List<FolderShortcut>> = folderDao.observeAllFolderShortcuts()

    suspend fun setShortcutPlacement(
        shortcut: HomeShortcut,
        onHome: Boolean,
        inDrawer: Boolean,
    ) = database.withTransaction {
        val serial = shortcut.userSerial
        val existing = shortcutDao.getAllOnce().firstOrNull { it.shortcutKey == shortcut.shortcutKey }
            ?: return@withTransaction
        if (!onHome && !inDrawer) {
            val stillInFolder = folderDao.getAllFolderAppsOnce()
                .any { it.shortcutId.isNotEmpty() && it.memberKey == existing.shortcutKey }
            if (!stillInFolder) {
                shortcutDao.delete(existing.packageName, existing.shortcutId, serial)
                return@withTransaction
            }
        }
        val target = ShortcutPlacement.of(onHome = onHome, inDrawer = inDrawer)
        shortcutDao.updatePlacement(existing.packageName, existing.shortcutId, serial, target.id)
        if (!existing.isOnHome && onHome) {
            shortcutDao.updatePosition(existing.packageName, existing.shortcutId, serial, nextHomePosition())
        }
    }

    suspend fun deleteShortcutCompletely(shortcut: HomeShortcut) = database.withTransaction {
        val serial = shortcut.userSerial
        folderDao.deleteShortcutByPackageAndUser(shortcut.packageName, shortcut.shortcutId, serial)
        shortcutDao.delete(shortcut.packageName, shortcut.shortcutId, serial)
    }

    suspend fun renameShortcut(shortcut: HomeShortcut, newLabel: String) {
        val cleaned = newLabel.trim().take(MAX_CUSTOM_APP_LABEL_LENGTH).trim().ifEmpty { null }
        shortcutDao.updateCustomLabel(shortcut.packageName, shortcut.shortcutId, shortcut.userSerial, cleaned)
    }

    suspend fun setShortcutCustomIcon(shortcut: HomeShortcut, customIcon: String?) {
        shortcutDao.updateCustomIcon(shortcut.packageName, shortcut.shortcutId, shortcut.userSerial, customIcon)
    }

    suspend fun createFolderWithShortcut(
        name: String,
        shortcut: HomeShortcut,
        fallbackName: String,
        placement: FolderPlacement = FolderPlacement.HOME,
        customIcon: String? = null,
    ): Long = database.withTransaction {
        val nextPos = nextHomePosition()
        val folderId = folderDao.insertFolder(
            HomeFolder(
                name = normalizeFolderName(name, fallbackName),
                position = nextPos,
                placement = placement.id,
                customIcon = customIcon,
            )
        )
        folderDao.upsertFolderApps(
            listOf(
                FolderApp(
                    folderId = folderId,
                    position = 0,
                    packageName = shortcut.packageName,
                    activityClassName = null,
                    displayName = shortcut.label,
                    userHandleString = shortcut.userSerial,
                    shortcutId = shortcut.shortcutId,
                )
            )
        )
        if (placement.isOnHome && shortcut.isOnHome) {
            val nextPlacement = ShortcutPlacement.of(onHome = false, inDrawer = shortcut.isInDrawer)
            shortcutDao.updatePlacement(
                shortcut.packageName,
                shortcut.shortcutId,
                shortcut.userSerial,
                nextPlacement.id,
            )
        }
        folderId
    }

    suspend fun toggleShortcutInFolder(shortcut: HomeShortcut, folderId: Long): Boolean =
        database.withTransaction {
            val folder = folderDao.getFolderById(folderId) ?: return@withTransaction false
            val existing = folderDao.getAppsForFolder(folderId)
            val serial = shortcut.userSerial
            if (existing.any { it.isShortcut && it.memberKey == shortcut.shortcutKey }) {
                folderDao.deleteShortcutFromFolder(folderId, shortcut.packageName, shortcut.shortcutId, serial)
                compactFolderAppsInTx(folderId)
                pruneOrphanedFolderOnlyShortcutsInTx()
                false
            } else {
                val nextPos = (existing.maxOfOrNull { it.position } ?: -1) + 1
                folderDao.upsertFolderApps(
                    listOf(
                        FolderApp(
                            folderId = folderId,
                            position = nextPos,
                            packageName = shortcut.packageName,
                            activityClassName = null,
                            displayName = shortcut.label,
                            userHandleString = serial,
                            shortcutId = shortcut.shortcutId,
                        )
                    )
                )
                if (folder.isOnHome && shortcut.isOnHome) {
                    val nextPlacement = ShortcutPlacement.of(onHome = false, inDrawer = shortcut.isInDrawer)
                    shortcutDao.updatePlacement(
                        shortcut.packageName,
                        shortcut.shortcutId,
                        serial,
                        nextPlacement.id,
                    )
                }
                true
            }
        }

    suspend fun setFolderShortcuts(folderId: Long, shortcuts: List<FolderShortcut>) =
        database.withTransaction {
            val folder = folderDao.getFolderById(folderId) ?: return@withTransaction
            val storedByKey = shortcutDao.getAllOnce().associateBy { it.shortcutKey }
            val seen = HashSet<String>(shortcuts.size)
            val normalized = ArrayList<FolderApp>(shortcuts.size)
            for (item in shortcuts) {
                val stored = storedByKey[item.shortcutKey] ?: continue
                if (!seen.add(stored.shortcutKey)) continue
                normalized.add(
                    FolderApp(
                        folderId = folderId,
                        position = normalized.size,
                        packageName = stored.packageName,
                        activityClassName = null,
                        displayName = stored.label,
                        userHandleString = stored.userSerial,
                        shortcutId = stored.shortcutId,
                    )
                )
            }
            val retainedApps = folderDao.getAppsForFolder(folderId).filterNot { it.isShortcut }
            folderDao.deleteAllAppsInFolder(folderId)
            val allMembers = retainedApps + normalized
            if (allMembers.isNotEmpty()) {
                folderDao.upsertFolderApps(allMembers.mapIndexed { idx, it -> it.copy(position = idx) })
                if (folder.isOnHome) {
                    normalized.forEach { fs ->
                        val stored = storedByKey[fs.memberKey] ?: return@forEach
                        if (stored.isOnHome) {
                            val nextPlacement = ShortcutPlacement.of(onHome = false, inDrawer = stored.isInDrawer)
                            shortcutDao.updatePlacement(
                                stored.packageName,
                                stored.shortcutId,
                                stored.userSerial,
                                nextPlacement.id,
                            )
                        }
                    }
                }
            }
            pruneOrphanedFolderOnlyShortcutsInTx()
        }

    /** Next free Home position: favorites, folders and shortcuts share one ordering. */
    private suspend fun nextHomePosition(): Int = maxOf(
        favoriteDao.maxFavoritePosition() ?: -1,
        folderDao.maxFolderPosition() ?: -1,
        shortcutDao.maxPosition() ?: -1,
    ) + 1

    /** Appends [shortcut] to the end of Home; returns false when it is already there. */
    suspend fun addHomeShortcut(shortcut: HomeShortcut): Boolean =
        database.withTransaction {
            val key = shortcut.shortcutKey
            val inFolder = folderDao.getAllFolderAppsOnce().any { row ->
                row.shortcutId.takeIf { it.isNotEmpty() }?.let { shortcutId ->
                    homeShortcutKey(row.packageName, row.userHandleString, shortcutId) == key
                } == true
            }
            val existing = shortcutDao.getAllOnce().firstOrNull { it.shortcutKey == key }
            if (existing == null) {
                if (inFolder && shortcut.resolvedPlacement == ShortcutPlacement.FOLDER_ONLY) return@withTransaction false
                shortcutDao.upsert(
                    shortcut.copy(position = nextHomePosition(), userHandleString = shortcut.userSerial)
                )
                return@withTransaction true
            }
            val newOnHome = existing.isOnHome || shortcut.isOnHome
            val newInDrawer = existing.isInDrawer || shortcut.isInDrawer
            val mergedPlacement = ShortcutPlacement.of(onHome = newOnHome, inDrawer = newInDrawer)
            if (mergedPlacement == existing.resolvedPlacement) return@withTransaction false
            val serial = existing.userSerial
            shortcutDao.updatePlacement(existing.packageName, existing.shortcutId, serial, mergedPlacement.id)
            if (!existing.isOnHome && newOnHome) {
                shortcutDao.updatePosition(existing.packageName, existing.shortcutId, serial, nextHomePosition())
            }
            true
        }

    suspend fun removeHomeShortcut(packageName: String, shortcutId: String, userSerial: String) {
        val serial = userSerial.ifBlank { "0" }
        database.withTransaction {
            folderDao.deleteShortcutsByKey(packageName, shortcutId, serial)
            shortcutDao.delete(packageName, shortcutId, serial)
        }
    }

    suspend fun toggleTopLevelFavorite(app: AppInfo) {
        if (app.isPrivateSpace) return
        val userStr = app.userSerialNumber.toString()
        val targetKey = app.appKey
        database.withTransaction {
            val current = favoriteDao.getAllFavoritesOnce()
            val exists = current.any {
                "${it.packageName}|${it.userHandleString.ifBlank { "0" }}" == targetKey
            }
            if (exists) {
                favoriteDao.deleteByPackageAndUser(app.packageName, userStr)
            } else {
                val nextPos = nextHomePosition()
                favoriteDao.insertOrReplace(
                    FavoriteApp(
                        position = nextPos,
                        packageName = app.packageName,
                        activityClassName = app.activityClassName,
                        displayName = app.appLabel,
                        userHandleString = userStr,
                    )
                )
            }
        }
    }

    suspend fun createFolder(
        name: String,
        initialApps: List<AppInfo>,
        fallbackName: String,
        placement: FolderPlacement = FolderPlacement.HOME,
        customIcon: String? = null,
    ): Long {
        val validApps = initialApps
            .asSequence()
            .filterNot { it.isPrivateSpace }
            .distinctBy { it.appKey }
            .toList()
        return database.withTransaction {
            val nextPos = nextHomePosition()
            val folderId = folderDao.insertFolder(
                HomeFolder(
                    name = normalizeFolderName(name, fallbackName),
                    position = nextPos,
                    placement = placement.id,
                    customIcon = customIcon,
                )
            )
            if (validApps.isNotEmpty()) {
                val folderAppRows = validApps.mapIndexed { idx, app ->
                    FolderApp(
                        folderId = folderId,
                        position = idx,
                        packageName = app.packageName,
                        activityClassName = app.activityClassName,
                        displayName = app.appLabel,
                        userHandleString = app.userSerialNumber.toString(),
                    )
                }
                folderDao.upsertFolderApps(folderAppRows)
                if (placement.isOnHome) {
                    validApps.forEach { app ->
                        favoriteDao.deleteByPackageAndUser(app.packageName, app.userSerialNumber.toString())
                    }
                }
            }
            folderId
        }
    }

    suspend fun moveAppToFolder(app: AppInfo, folderId: Long) {
        if (app.isPrivateSpace) return
        val userStr = app.userSerialNumber.toString()
        database.withTransaction {
            val folder = folderDao.getFolderById(folderId) ?: return@withTransaction
            val existing = folderDao.getAppsForFolder(folderId)
            if (existing.none { it.appKey == app.appKey }) {
                val nextPos = (existing.maxOfOrNull { it.position } ?: -1) + 1
                folderDao.upsertFolderApps(
                    listOf(
                        FolderApp(
                            folderId = folderId,
                            position = nextPos,
                            packageName = app.packageName,
                            activityClassName = app.activityClassName,
                            displayName = app.appLabel,
                            userHandleString = userStr,
                        )
                    )
                )
            }
            if (folder.isOnHome) {
                favoriteDao.deleteByPackageAndUser(app.packageName, userStr)
            }
            // A plain app member owns that package; top-level shortcuts of it stay on Home.
        }
    }

    suspend fun toggleAppInFolder(app: AppInfo, folderId: Long): Boolean {
        if (app.isPrivateSpace) return false
        val userStr = app.userSerialNumber.toString()
        return database.withTransaction {
            val folder = folderDao.getFolderById(folderId) ?: return@withTransaction false
            val existing = folderDao.getAppsForFolder(folderId)
            if (existing.any { it.appKey == app.appKey }) {
                folderDao.deleteAppFromFolder(folderId, app.packageName, userStr)
                compactFolderAppsInTx(folderId)
                false
            } else {
                val nextPos = (existing.maxOfOrNull { it.position } ?: -1) + 1
                folderDao.upsertFolderApps(
                    listOf(
                        FolderApp(
                            folderId = folderId,
                            position = nextPos,
                            packageName = app.packageName,
                            activityClassName = app.activityClassName,
                            displayName = app.appLabel,
                            userHandleString = userStr,
                        )
                    )
                )
                if (folder.isOnHome) {
                    favoriteDao.deleteByPackageAndUser(app.packageName, userStr)
                }
                true
            }
        }
    }

    suspend fun removeAppFromFolder(folderId: Long, packageName: String, userSerialNumber: Long) {
        val userStr = userSerialNumber.toString()
        database.withTransaction {
            folderDao.deleteAppFromFolder(folderId, packageName, userStr)
            compactFolderAppsInTx(folderId)
        }
    }

    suspend fun updateFolder(
        folderId: Long,
        name: String,
        apps: List<FolderApp>,
        fallbackName: String,
        privateKeys: Set<String> = emptySet(),
        placement: FolderPlacement? = null,
        customIcon: String? = null,
    ) {
        database.withTransaction {
            val existing = folderDao.getFolderById(folderId) ?: return@withTransaction
            val effectivePlacement = placement ?: existing.resolvedPlacement
            folderDao.updateFolderName(folderId, normalizeFolderName(name, fallbackName))
            if (placement != null) folderDao.updateFolderPlacement(folderId, placement.id)
            folderDao.updateFolderCustomIcon(folderId, customIcon)

            val seenKeys = HashSet<String>(apps.size)
            val normalized = ArrayList<FolderApp>(apps.size)
            for (item in apps) {
                val userStr = item.userHandleString.ifBlank { "0" }
                val clean = item.copy(userHandleString = userStr)
                if (clean.appKey in privateKeys || !seenKeys.add(clean.memberKey)) continue
                normalized.add(
                    clean.copy(
                        folderId = folderId,
                        position = normalized.size,
                    )
                )
            }

            folderDao.deleteAllAppsInFolder(folderId)
            if (normalized.isNotEmpty()) {
                folderDao.upsertFolderApps(normalized)
                if (effectivePlacement.isOnHome) {
                    normalized.forEach { app ->
                        if (!app.isShortcut) {
                            favoriteDao.deleteByPackageAndUser(app.packageName, app.userHandleString)
                        } else {
                            // A shortcut moved into a Home folder is no longer a top-level shortcut.
                            shortcutDao.delete(app.packageName, app.shortcutId, app.userHandleString)
                        }
                    }
                }
            }
        }
    }

    suspend fun setFolderWidget(
        folderId: Long,
        widget: StoredHomeWidget,
    ): FolderWidgetUpdateResult = database.withTransaction {
        val folder = folderDao.getFolderById(folderId)
            ?: return@withTransaction FolderWidgetUpdateResult(applied = false, previousWidgetId = null)
        val previousId = folder.widgetId?.takeIf { it > 0 && it != widget.appWidgetId }
        val heightId = folder.resolvedWidgetHeight.id
        folderDao.updateFolderWidget(
            folderId = folderId,
            widgetId = widget.appWidgetId,
            packageName = widget.packageName,
            userSerial = widget.userSerialNumber,
            widgetHeight = heightId,
        )
        FolderWidgetUpdateResult(applied = true, previousWidgetId = previousId)
    }

    suspend fun clearFolderWidget(folderId: Long): Int? = database.withTransaction {
        val folder = folderDao.getFolderById(folderId) ?: return@withTransaction null
        val previousId = folder.widgetId?.takeIf { it > 0 }
        folderDao.updateFolderWidget(
            folderId = folderId,
            widgetId = null,
            packageName = null,
            userSerial = null,
            widgetHeight = null,
        )
        previousId
    }

    suspend fun setFolderWidgetHeight(folderId: Long, height: WidgetCarouselHeight) {
        folderDao.updateFolderWidgetHeight(folderId, height.id)
    }

    /**
     * A shortcut member leaving a folder goes back to top-level Home (at the end, unless it is
     * already pinned there). Used when ungrouping or explicitly detaching.
     */
    suspend fun detachShortcutFromFolder(shortcut: HomeShortcut) = database.withTransaction {
        val userStr = shortcut.userSerial
        folderDao.deleteShortcutByPackageAndUser(shortcut.packageName, shortcut.shortcutId, userStr)
        val alreadyTopLevel = shortcutDao.getAllOnce().any { it.shortcutKey == shortcut.shortcutKey }
        if (!alreadyTopLevel) {
            shortcutDao.upsert(shortcut.copy(position = nextHomePosition(), userHandleString = userStr))
        }
    }

    /** Removes [shortcut] as a folder member everywhere; a top-level Home pin is left untouched. */
    suspend fun removeShortcutFromFolders(shortcut: HomeShortcut) {
        folderDao.deleteShortcutByPackageAndUser(shortcut.packageName, shortcut.shortcutId, shortcut.userSerial)
    }

    suspend fun deleteFolder(folderId: Long): Int? = database.withTransaction {
        val removedWidgetId = folderDao.getFolderById(folderId)?.widgetId?.takeIf { it > 0 }
        folderDao.deleteAllAppsInFolder(folderId)
        folderDao.deleteFolder(folderId)
        pruneOrphanedFolderOnlyShortcutsInTx()
        removedWidgetId
    }

    suspend fun ungroupFolder(folderId: Long, privateKeys: Set<String> = emptySet()): Int? =
        database.withTransaction {
            val allFavs = favoriteDao.getAllFavoritesOnce()
            val allFolders = folderDao.getAllFoldersOnce()
            val target = allFolders.firstOrNull { it.id == folderId } ?: return@withTransaction null
            val removedWidgetId = target.widgetId?.takeIf { it > 0 }
            val contained = folderDao.getAppsForFolder(folderId)

            val remainingFolders = allFolders.filter { it.id != folderId }
            val existingFavKeys = allFavs.mapTo(HashSet()) {
                "${it.packageName}|${it.userHandleString.ifBlank { "0" }}"
            }
            val existingShortcutKeys = shortcutDao.getAllOnce().mapTo(HashSet()) { it.shortcutKey }

            val expandedFavs = ArrayList<FavoriteApp>(contained.size)
            val expandedShortcuts = ArrayList<HomeShortcut>(contained.size)
            for (item in contained) {
                val userStr = item.userHandleString.ifBlank { "0" }
                val shortcutId = item.shortcutId.takeIf { it.isNotEmpty() }
                if (shortcutId == null) {
                    val key = "${item.packageName}|$userStr"
                    if (key in privateKeys || !existingFavKeys.add(key)) continue
                    expandedFavs.add(
                        FavoriteApp(
                            position = 0,
                            packageName = item.packageName,
                            activityClassName = item.activityClassName,
                            displayName = item.displayName,
                            userHandleString = userStr,
                        )
                    )
                } else {
                    if ("${item.packageName}|$userStr" in privateKeys) continue
                    val shortcut = HomeShortcut(
                        position = 0,
                        packageName = item.packageName,
                        shortcutId = shortcutId,
                        label = item.displayName,
                        userHandleString = userStr,
                    )
                    if (!existingShortcutKeys.add(shortcut.shortcutKey)) continue
                    expandedShortcuts.add(shortcut)
                }
            }

            val containedShortcutKeys = contained
                .filter { it.shortcutId.isNotEmpty() }
                .mapTo(HashSet()) { it.memberKey }
            val allShortcuts = shortcutDao.getAllOnce().map { existing ->
                if (existing.shortcutKey in containedShortcutKeys &&
                    existing.resolvedPlacement == ShortcutPlacement.FOLDER_ONLY
                ) {
                    existing.copy(placement = ShortcutPlacement.HOME.id)
                } else {
                    existing
                }
            }
            val mixed = ArrayList<Pair<Int, Any>>(allFavs.size + allFolders.size + allShortcuts.size)
            allFavs.forEach { mixed.add(it.position to it) }
            remainingFolders.forEach { mixed.add(it.position to it) }
            allShortcuts.forEach { mixed.add(it.position to it) }
            mixed.add(target.position to expandedFavs)
            mixed.add(target.position to expandedShortcuts)
            mixed.sortBy { it.first }

            val finalFavs = ArrayList<FavoriteApp>(allFavs.size + expandedFavs.size)
            val finalFolders = ArrayList<Pair<Long, Int>>(remainingFolders.size)
            val finalShortcuts = ArrayList<HomeShortcut>(allShortcuts.size + expandedShortcuts.size)
            var nextPos = 0
            for ((_, item) in mixed) {
                when (item) {
                    is FavoriteApp -> {
                        finalFavs.add(item.copy(position = nextPos))
                        nextPos += 1
                    }
                    is HomeFolder -> {
                        finalFolders.add(item.id to nextPos)
                        nextPos += 1
                    }
                    is HomeShortcut -> {
                        finalShortcuts.add(item.copy(position = nextPos))
                        nextPos += 1
                    }
                    is List<*> -> {
                        item.forEach { entry ->
                            when (entry) {
                                is FavoriteApp -> {
                                    finalFavs.add(entry.copy(position = nextPos))
                                    nextPos += 1
                                }
                                is HomeShortcut -> {
                                    finalShortcuts.add(entry.copy(position = nextPos))
                                    nextPos += 1
                                }
                            }
                        }
                    }
                }
            }

            folderDao.deleteAllAppsInFolder(folderId)
            folderDao.deleteFolder(folderId)
            favoriteDao.deleteAll()
            if (finalFavs.isNotEmpty()) {
                favoriteDao.insertAll(finalFavs)
            }
            for ((id, pos) in finalFolders) {
                folderDao.updateFolderPosition(id, pos)
            }
            shortcutDao.deleteAll()
            if (finalShortcuts.isNotEmpty()) {
                shortcutDao.insertAll(finalShortcuts)
            }
            removedWidgetId
        }

    suspend fun saveHomeLayout(
        draft: HomeEditDraft,
        folderFallbackName: String,
        privateKeys: Set<String> = emptySet(),
    ): List<Int> = database.withTransaction {
        // Drawer-only folders never appear in the Home layout draft, so they must survive a save.
        val allExistingFolders = folderDao.getAllFoldersOnce()
        val existingHomeFolders = allExistingFolders.filter { it.isOnHome }
        val existingFolderIds = existingHomeFolders.mapTo(HashSet()) { it.id }
        val keptFolderIds = draft.entries
            .filterIsInstance<HomeEditEntry.Folder>()
            .mapNotNullTo(HashSet()) { if (it.id > 0L) it.id else null }

        val removedIds = existingFolderIds - keptFolderIds
        val removedWidgetIds = existingHomeFolders
            .filter { it.id in removedIds }
            .mapNotNull { it.widgetId?.takeIf { id -> id > 0 } }

        val existingShortcuts = shortcutDao.getAllOnce()
        for (removedId in removedIds) {
            folderDao.deleteAllAppsInFolder(removedId)
            folderDao.deleteFolder(removedId)
        }

            val newFavorites = ArrayList<FavoriteApp>(draft.entries.size)
            val seenFavKeys = HashSet<String>(draft.entries.size)
            val newShortcuts = ArrayList<HomeShortcut>()
            val seenShortcutKeys = HashSet<String>()
            val explicitFolderShortcutKeys = HashSet<String>()

            draft.entries.forEachIndexed { index, entry ->
                when (entry) {
                    is HomeEditEntry.App -> {
                        val userStr = entry.favorite.userHandleString.ifBlank { "0" }
                        val key = "${entry.favorite.packageName}|$userStr"
                        if (key !in privateKeys && seenFavKeys.add(key)) {
                            newFavorites.add(
                                entry.favorite.copy(
                                    position = index,
                                    userHandleString = userStr,
                                )
                            )
                        }
                    }
                    is HomeEditEntry.Folder -> {
                        val cleanName = normalizeFolderName(entry.name, folderFallbackName)
                        val placement = entry.resolvedPlacement
                        val persistedId = if (entry.id <= 0L) {
                            folderDao.insertFolder(
                                HomeFolder(
                                    name = cleanName,
                                    position = index,
                                    placement = placement.id,
                                    customIcon = entry.customIcon,
                                )
                            )
                        } else {
                            folderDao.updateFolderName(entry.id, cleanName)
                            folderDao.updateFolderPosition(entry.id, index)
                            folderDao.updateFolderPlacement(entry.id, placement.id)
                            folderDao.updateFolderCustomIcon(entry.id, entry.customIcon)
                            entry.id
                        }
                        val explicitFolderApps = draft.folderApps[entry.id]
                        val rawApps = explicitFolderApps ?: folderDao.getAppsForFolder(persistedId)
                            .filter { it.isShortcut }
                        if (explicitFolderApps != null) {
                            rawApps.filter { it.isShortcut }.forEach { explicitFolderShortcutKeys.add(it.memberKey) }
                        }
                        val seenInFolder = HashSet<String>(rawApps.size)
                        val normalizedApps = ArrayList<FolderApp>(rawApps.size)
                        for (appItem in rawApps) {
                            val userStr = appItem.userHandleString.ifBlank { "0" }
                            val normalized = appItem.copy(
                                folderId = persistedId,
                                position = normalizedApps.size,
                                userHandleString = userStr,
                            )
                            if (normalized.appKey in privateKeys || !seenInFolder.add(normalized.memberKey)) continue
                            normalizedApps.add(normalized)
                        }
                        folderDao.deleteAllAppsInFolder(persistedId)
                        if (normalizedApps.isNotEmpty()) {
                            folderDao.upsertFolderApps(normalizedApps)
                        }
                    }
                    is HomeEditEntry.Shortcut -> {
                        val shortcut = entry.shortcut
                        if (shortcut.appKey !in privateKeys && seenShortcutKeys.add(shortcut.shortcutKey)) {
                            newShortcuts.add(
                                shortcut.copy(position = index, userHandleString = shortcut.userSerial)
                            )
                        }
                    }
                }
            }

            val remainingFolderShortcutKeys = folderDao.getAllFolderAppsOnce()
                .filter { it.isShortcut }
                .mapTo(HashSet()) { it.memberKey }
            for (existing in existingShortcuts) {
                if (existing.appKey in privateKeys) continue
                if (existing.shortcutKey in seenShortcutKeys) continue
                if (existing.shortcutKey in explicitFolderShortcutKeys) continue
                val stillInFolder = existing.shortcutKey in remainingFolderShortcutKeys
                when {
                    existing.isInDrawer -> newShortcuts.add(
                        existing.copy(placement = ShortcutPlacement.DRAWER.id, userHandleString = existing.userSerial)
                    )
                    stillInFolder -> newShortcuts.add(
                        existing.copy(placement = ShortcutPlacement.FOLDER_ONLY.id, userHandleString = existing.userSerial)
                    )
                }
            }
            favoriteDao.deleteAll()
            if (newFavorites.isNotEmpty()) {
                favoriteDao.insertAll(newFavorites)
            }
            shortcutDao.deleteAll()
            if (newShortcuts.isNotEmpty()) {
                shortcutDao.insertAll(newShortcuts)
            }
            removedWidgetIds
        }

    /** Replaces the whole Home (favorites and folders) with a restored backup, in one transaction. */
    suspend fun replaceHomeLayout(
        favorites: List<FavoriteApp>,
        folders: List<RestoredFolder>,
    ): List<Int> = database.withTransaction {
        val removedWidgetIds = folderDao.getAllFoldersOnce()
            .mapNotNull { it.widgetId?.takeIf { id -> id > 0 } }
        folderDao.deleteAllFolderApps()
        folderDao.deleteAllFolders()
            favoriteDao.deleteAll()
            if (favorites.isNotEmpty()) favoriteDao.insertAll(favorites)
            for (folder in folders) {
                val folderId = folderDao.insertFolder(
                    HomeFolder(
                        name = folder.name,
                        position = folder.position,
                        placement = folder.placement,
                        customIcon = folder.customIcon,
                    )
                )
                if (folder.apps.isNotEmpty()) {
                    folderDao.upsertFolderApps(folder.apps.map { it.copy(folderId = folderId) })
                }
            }
            // Backups do not carry top-level shortcuts: keep the current ones, after the restored
            // items, except shortcuts that the restored folders now hold as members.
            val folderShortcutKeys = folders.flatMap { it.apps }
                .mapNotNull { row -> row.shortcutId.takeIf { it.isNotEmpty() }?.let { homeShortcutKey(row.packageName, row.userHandleString.ifBlank { "0" }, it) } }
                .toSet()
            val shortcuts = shortcutDao.getAllOnce().filterNot { it.shortcutKey in folderShortcutKeys }
            if (shortcuts.isNotEmpty()) {
                val firstFree = maxOf(
                    favorites.maxOfOrNull { it.position } ?: -1,
                    folders.maxOfOrNull { it.position } ?: -1,
                ) + 1
                shortcutDao.deleteAll()
                shortcutDao.insertAll(
                    shortcuts.mapIndexed { idx, shortcut ->
                        val promotedPlacement = if (shortcut.resolvedPlacement == ShortcutPlacement.FOLDER_ONLY) {
                            ShortcutPlacement.HOME.id
                        } else {
                            shortcut.placement
                        }
                        shortcut.copy(position = firstFree + idx, placement = promotedPlacement)
                    }
                )
            }
            removedWidgetIds
        }

    suspend fun pruneRemovedApp(
        packageName: String,
        userSerialNumber: Long,
        isProfilePaused: Boolean,
    ) {
        if (isProfilePaused) return
        val userStr = userSerialNumber.toString()
        database.withTransaction {
            folderDao.deleteAppsByPackageAndUser(packageName, userStr)
            favoriteDao.deleteByPackageAndUser(packageName, userStr)
            shortcutDao.deleteByPackageAndUser(packageName, userStr)
        }
    }

    /** Removes one shortcut from folders and top-level Home, e.g. when the app deleted it. */
    suspend fun pruneRemovedShortcut(packageName: String, shortcutId: String, userSerial: String) {
        val userStr = userSerial.ifBlank { "0" }
        database.withTransaction {
            folderDao.deleteShortcutByPackageAndUser(packageName, shortcutId, userStr)
            shortcutDao.delete(packageName, shortcutId, userStr)
        }
    }

    private suspend fun compactFolderAppsInTx(folderId: Long) {
        val remaining = folderDao.getAppsForFolder(folderId)
            .sortedBy { it.position }
            .mapIndexed { idx, app -> app.copy(position = idx) }
        folderDao.deleteAllAppsInFolder(folderId)
        if (remaining.isNotEmpty()) {
            folderDao.upsertFolderApps(remaining)
        }
    }

    private suspend fun pruneOrphanedFolderOnlyShortcutsInTx() {
        val referenced = folderDao.getAllFolderAppsOnce()
            .filter { it.isShortcut }
            .mapTo(HashSet()) { it.memberKey }
        for (shortcut in shortcutDao.getAllOnce()) {
            if (shortcut.resolvedPlacement == ShortcutPlacement.FOLDER_ONLY && shortcut.shortcutKey !in referenced) {
                shortcutDao.delete(shortcut.packageName, shortcut.shortcutId, shortcut.userSerial)
            }
        }
    }
}
