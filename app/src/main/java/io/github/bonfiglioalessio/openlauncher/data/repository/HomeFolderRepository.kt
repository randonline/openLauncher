package io.github.bonfiglioalessio.openlauncher.data.repository

import androidx.room.withTransaction
import io.github.bonfiglioalessio.openlauncher.data.db.FavoriteDao
import io.github.bonfiglioalessio.openlauncher.data.db.FolderDao
import io.github.bonfiglioalessio.openlauncher.data.db.OpenLauncherDatabase
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import io.github.bonfiglioalessio.openlauncher.data.model.FavoriteApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderApp
import io.github.bonfiglioalessio.openlauncher.data.model.FolderPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.FolderShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.HomeFolder
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import io.github.bonfiglioalessio.openlauncher.data.model.MAX_CUSTOM_APP_LABEL_LENGTH
import io.github.bonfiglioalessio.openlauncher.data.model.ShortcutPlacement
import io.github.bonfiglioalessio.openlauncher.data.model.StoredHomeWidget
import io.github.bonfiglioalessio.openlauncher.data.model.WidgetCarouselHeight
import io.github.bonfiglioalessio.openlauncher.data.model.folderRestoreBasePlacement
import io.github.bonfiglioalessio.openlauncher.data.model.folderRestorePlacementFor
import io.github.bonfiglioalessio.openlauncher.data.model.homeShortcutKey
import io.github.bonfiglioalessio.openlauncher.data.model.parseFolderRestorePlacement
import io.github.bonfiglioalessio.openlauncher.data.model.normalizeFolderName
import io.github.bonfiglioalessio.openlauncher.data.backup.RestoredFolder
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditDraft
import io.github.bonfiglioalessio.openlauncher.ui.home.HomeEditEntry
import kotlinx.coroutines.flow.Flow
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

    /**
     * Every stored shortcut row: top-level [HomeShortcut]s and shortcut members inside folders.
     * Read in one Room query so a move into a folder cannot be observed halfway through.
     */
    fun observeAllShortcutRows(): Flow<List<HomeShortcut>> = shortcutDao.observeAllWithFolderMembers()

    fun observeAllFolderShortcuts(): Flow<List<FolderShortcut>> = folderDao.observeAllFolderShortcuts()

    /** Next free Home position: favorites, folders and shortcuts share one ordering. */
    private suspend fun nextHomePosition(): Int = maxOf(
        favoriteDao.maxFavoritePosition() ?: -1,
        folderDao.maxFolderPosition() ?: -1,
        shortcutDao.maxPosition() ?: -1,
    ) + 1

    /**
     * Stores [shortcut] or widens its placement (e.g. Home + Drawer = Both).
     * Returns false when it is already stored with at least the requested placement.
     * A shortcut that already belongs to a Home folder stays folder-only (it is already on Home)
     * so adding/discovering it again never creates a duplicate top-level entry.
     */
    suspend fun addHomeShortcut(shortcut: HomeShortcut): Boolean =
        database.withTransaction {
            val key = shortcut.shortcutKey
            val matches = shortcutDao.getAllOnce().filter { it.shortcutKey == key }
            val inHomeFolder = shortcutIsInHomeFolderInTx(key)
            if (matches.isEmpty()) {
                val placement = if (inHomeFolder) {
                    if (parseFolderRestorePlacement(shortcut.placement) != null) {
                        shortcut.placement
                    } else {
                        folderRestorePlacementFor(shortcut.resolvedPlacement)
                    }
                } else {
                    shortcut.resolvedPlacement.id
                }
                shortcutDao.upsert(
                    shortcut.copy(
                        position = nextHomePosition(),
                        userHandleString = shortcut.userSerial,
                        placement = placement,
                    )
                )
                return@withTransaction true
            }
            val existing = matches.firstOrNull { it.isOnHome } ?: matches.first()
            if (matches.size > 1 || existing.userHandleString.isBlank()) {
                // Collapse legacy duplicate rows (blank serial vs "0") into one canonical row.
                shortcutDao.delete(existing.packageName, existing.shortcutId, existing.userSerial)
            }
            val existingOnHome = existing.isOnHome
            val newOnHome = existingOnHome || (shortcut.isOnHome && !inHomeFolder)
            val newInDrawer = existing.isInDrawer || shortcut.isInDrawer
            val storedPlacement = if (inHomeFolder) {
                mergeFolderRestoreMarker(existing.placement, shortcut.placement)
            } else {
                ShortcutPlacement.of(onHome = newOnHome, inDrawer = newInDrawer).id
            }
            val mergedPlacement = ShortcutPlacement.fromId(folderRestoreBasePlacement(storedPlacement))
            val canonical = existing.copy(
                position = if (!existingOnHome && newOnHome) nextHomePosition() else existing.position,
                userHandleString = existing.userSerial,
                placement = storedPlacement,
            )
            shortcutDao.upsert(canonical)
            mergedPlacement != existing.resolvedPlacement ||
                existing.userHandleString != canonical.userHandleString
        }

    private suspend fun shortcutKeysInHomeFoldersInTx(): Set<String> {
        val homeFolderIds = folderDao.getAllFoldersOnce()
            .filter { it.isOnHome }
            .mapTo(HashSet()) { it.id }
        if (homeFolderIds.isEmpty()) return emptySet()
        return folderDao.getAllFolderShortcutsOnce()
            .asSequence()
            .filter { it.folderId in homeFolderIds }
            .mapTo(HashSet()) { it.shortcutKey }
    }

    private suspend fun shortcutIsInHomeFolderInTx(shortcutKey: String): Boolean =
        shortcutKey in shortcutKeysInHomeFoldersInTx()

    /** Merges a stored folder-restore marker with a newly requested placement while in a folder. */
    private fun mergeFolderRestoreMarker(existing: String, requested: String): String {
        val baseExisting = ShortcutPlacement.fromId(folderRestoreBasePlacement(existing))
        val baseRequested = ShortcutPlacement.fromId(folderRestoreBasePlacement(requested))
        val merged = ShortcutPlacement.of(
            onHome = baseExisting.isOnHome || baseRequested.isOnHome,
            inDrawer = baseExisting.isInDrawer || baseRequested.isInDrawer,
        )
        return folderRestorePlacementFor(merged)
    }

    /**
     * Loads every stored [HomeShortcut] and collapses legacy duplicate rows (canonical identity is
     * [HomeShortcut.shortcutKey], i.e. package + shortcutId + normalized user serial) to one
     * canonical row each. The preferred row is the one already on Home, then the one with the
     * canonical serial (`"0"`), then the first stored row. Stale duplicate rows are deleted from
     * `home_shortcuts`,
     * and any matching `folder_shortcuts` membership is normalized to the canonical serial so the
     * atomic observation query cannot surface the duplicate again. Must be called inside a
     * transaction.
     */
    private suspend fun canonicalizeShortcutRowsInTx(): Map<String, HomeShortcut> {
        val grouped = LinkedHashMap<String, MutableList<HomeShortcut>>()
        for (row in shortcutDao.getAllOnce()) {
            grouped.getOrPut(row.shortcutKey) { ArrayList() }.add(row)
        }
        val foldedKeys = HashSet<String>()
        val result = LinkedHashMap<String, HomeShortcut>(grouped.size)
        for ((key, matches) in grouped) {
            val canonical = matches.firstOrNull { it.isOnHome }
                ?: matches.firstOrNull { parseFolderRestorePlacement(it.placement) != null }
                ?: matches.firstOrNull { it.userHandleString == "0" }
                ?: matches.first()
            val canonicalRow = canonical.copy(userHandleString = canonical.userSerial)
            if (matches.size > 1 || canonicalRow.userHandleString != canonical.userHandleString) {
                foldedKeys += key
                shortcutDao.delete(canonicalRow.packageName, canonicalRow.shortcutId, canonicalRow.userSerial)
                shortcutDao.upsert(canonicalRow)
            }
            result[key] = canonicalRow
        }
        if (foldedKeys.isNotEmpty()) {
            for (folderId in folderDao.getAllFoldersOnce().map { it.id }) {
                val stored = folderDao.getShortcutsForFolder(folderId)
                val affected = stored.filter { it.shortcutKey in foldedKeys }
                if (affected.isEmpty()) continue
                val normalized = ArrayList<FolderShortcut>(stored.size)
                val seen = HashSet<String>()
                val usedPositions = HashSet<Int>()
                var nextPosition = (stored.maxOfOrNull { it.position } ?: -1) + 1
                for (item in stored.sortedBy { it.position }) {
                    if (!seen.add(item.shortcutKey)) continue
                    val position = if (usedPositions.add(item.position)) item.position else nextPosition++
                    if (item.shortcutKey !in foldedKeys) {
                        normalized.add(item.copy(position = position))
                        continue
                    }
                    val canonical = result[item.shortcutKey]
                    normalized.add(
                        FolderShortcut(
                            folderId = folderId,
                            position = position,
                            packageName = canonical?.packageName ?: item.packageName,
                            shortcutId = canonical?.shortcutId ?: item.shortcutId,
                            userHandleString = canonical?.userSerial ?: item.userSerial,
                        )
                    )
                }
                folderDao.deleteAllShortcutsInFolder(folderId)
                if (normalized.isNotEmpty()) folderDao.upsertFolderShortcuts(normalized)
            }
        }
        return result
    }

    /**
     * Keeps stored shortcut placement consistent with Home-folder membership. While a shortcut
     * is inside a Home folder it is stored folder-only (no duplicate top-level row) and a marker
     * remembers its pre-folder placement. Leaving the last Home folder restores that placement:
     * Drawer-only shortcuts return to Drawer-only, Home shortcuts return to Home. Drawer-only
     * folder membership never changes Home placement.
     */
    private suspend fun reconcileHomeFolderShortcutPlacementsInTx(
        storedByKey: Map<String, HomeShortcut>,
        affectedKeys: Set<String>,
        beforeHomeFolderKeys: Set<String>,
        afterHomeFolderKeys: Set<String>,
    ) {
        for (key in affectedKeys) {
            val stored = storedByKey[key] ?: continue
            val currentPlacement = stored.placement
            val wasInHomeFolder = key in beforeHomeFolderKeys
            val inHomeFolder = key in afterHomeFolderKeys
            val target = when {
                inHomeFolder -> {
                    val preFolder = ShortcutPlacement.fromId(folderRestoreBasePlacement(currentPlacement))
                    folderRestorePlacementFor(preFolder)
                }
                wasInHomeFolder -> {
                    parseFolderRestorePlacement(currentPlacement)?.id
                        ?: ShortcutPlacement.HOME.id
                }
                else -> currentPlacement
            }
            if (target == currentPlacement) continue
            val currentVisible = ShortcutPlacement.fromId(folderRestoreBasePlacement(currentPlacement))
            val targetVisible = ShortcutPlacement.fromId(folderRestoreBasePlacement(target))
            if (!currentVisible.isOnHome && targetVisible.isOnHome) {
                shortcutDao.updatePosition(
                    stored.packageName,
                    stored.shortcutId,
                    stored.userSerial,
                    nextHomePosition(),
                )
            }
            shortcutDao.updatePlacement(stored.packageName, stored.shortcutId, stored.userSerial, target)
        }
    }

    private suspend fun replaceFolderShortcutsInTx(
        folderId: Long,
        shortcuts: List<FolderShortcut>,
        storedByKey: Map<String, HomeShortcut>,
        privateKeys: Set<String> = emptySet(),
    ): Set<String> {
        val seen = HashSet<String>(shortcuts.size)
        val normalized = ArrayList<FolderShortcut>(shortcuts.size)
        val initialPositions = shortcuts.associate { it.shortcutKey to it.position }
        val ordered = shortcuts
            .distinctBy { it.shortcutKey }
            .sortedBy { it.position }
        for (item in ordered) {
            val stored = storedByKey[item.shortcutKey]
            val packageName = stored?.packageName ?: item.packageName
            val shortcutId = stored?.shortcutId ?: item.shortcutId
            val serial = stored?.userSerial ?: item.userSerial
            if (shortcutId.isBlank()) continue
            if ("$packageName|$serial" in privateKeys) continue
            val key = homeShortcutKey(packageName, serial, shortcutId)
            if (!seen.add(key)) continue
            normalized.add(
                FolderShortcut(
                    folderId = folderId,
                    position = initialPositions[item.shortcutKey] ?: item.position,
                    packageName = packageName,
                    shortcutId = shortcutId,
                    userHandleString = serial,
                )
            )
        }
        folderDao.deleteAllShortcutsInFolder(folderId)
        if (normalized.isNotEmpty()) {
            folderDao.upsertFolderShortcuts(normalized)
        }
        return seen
    }

    suspend fun removeHomeShortcut(packageName: String, shortcutId: String, userSerial: String) {
        val serial = userSerial.ifBlank { "0" }
        database.withTransaction {
            folderDao.deleteShortcutsByKey(packageName, shortcutId, serial)
            shortcutDao.delete(packageName, shortcutId, serial)
        }
    }

    suspend fun setShortcutPlacement(
        shortcut: HomeShortcut,
        onHome: Boolean,
        inDrawer: Boolean,
    ) {
        val serial = shortcut.userSerial
        database.withTransaction {
            val existing = shortcutDao.getAllOnce().firstOrNull { it.shortcutKey == shortcut.shortcutKey }
                ?: return@withTransaction
            val stillInFolder = folderDao.getAllFolderShortcutsOnce()
                .any { it.shortcutKey == existing.shortcutKey }
            if (!onHome && !inDrawer && !stillInFolder) {
                shortcutDao.delete(existing.packageName, existing.shortcutId, serial)
                return@withTransaction
            }
            val inHomeFolder = shortcutIsInHomeFolderInTx(existing.shortcutKey)
            val target = if (inHomeFolder) {
                folderRestorePlacementFor(
                    ShortcutPlacement.of(onHome = onHome, inDrawer = inDrawer),
                )
            } else {
                ShortcutPlacement.of(onHome = onHome, inDrawer = inDrawer).id
            }
            shortcutDao.updatePlacement(existing.packageName, existing.shortcutId, serial, target)
            if (!existing.isOnHome && onHome && !inHomeFolder) {
                shortcutDao.updatePosition(existing.packageName, existing.shortcutId, serial, nextHomePosition())
            }
        }
    }

    suspend fun deleteShortcutCompletely(shortcut: HomeShortcut) {
        val serial = shortcut.userSerial
        database.withTransaction {
            folderDao.deleteShortcutsByKey(shortcut.packageName, shortcut.shortcutId, serial)
            shortcutDao.delete(shortcut.packageName, shortcut.shortcutId, serial)
        }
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
        val key = shortcut.shortcutKey
        val beforeHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
        val storedByKey = canonicalizeShortcutRowsInTx()
        val nextPos = nextHomePosition()
        val folderId = folderDao.insertFolder(
            HomeFolder(
                name = normalizeFolderName(name, fallbackName),
                position = nextPos,
                placement = placement.id,
                customIcon = customIcon,
            )
        )
        folderDao.upsertFolderShortcuts(
            listOf(
                FolderShortcut(
                    folderId = folderId,
                    position = 0,
                    packageName = shortcut.packageName,
                    shortcutId = shortcut.shortcutId,
                    userHandleString = shortcut.userSerial,
                )
            )
        )
        val afterHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
        reconcileHomeFolderShortcutPlacementsInTx(
            storedByKey = storedByKey,
            affectedKeys = setOf(key),
            beforeHomeFolderKeys = beforeHomeFolderKeys,
            afterHomeFolderKeys = afterHomeFolderKeys,
        )
        folderId
    }

    suspend fun toggleShortcutInFolder(shortcut: HomeShortcut, folderId: Long): Boolean =
        database.withTransaction {
            val folder = folderDao.getFolderById(folderId) ?: return@withTransaction false
            val existing = folderDao.getShortcutsForFolder(folderId)
            val serial = shortcut.userSerial
            val key = shortcut.shortcutKey
            val storedByKey = canonicalizeShortcutRowsInTx()
            val beforeHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
            val folderApps = folderDao.getAppsForFolder(folderId)
            val added = if (existing.any { it.shortcutKey == key }) {
                folderDao.deleteShortcutFromFolder(folderId, shortcut.packageName, shortcut.shortcutId, serial)
                compactFolderShortcutsInTx(folderId)
                false
            } else {
                val nextPos = maxOf(
                    existing.maxOfOrNull { it.position } ?: -1,
                    folderApps.maxOfOrNull { it.position } ?: -1,
                ) + 1
                val target = storedByKey[key] ?: shortcut
                folderDao.upsertFolderShortcuts(
                    listOf(
                        FolderShortcut(
                            folderId = folderId,
                            position = nextPos,
                            packageName = target.packageName,
                            shortcutId = target.shortcutId,
                            userHandleString = target.userSerial,
                        )
                    )
                )
                true
            }
            val afterHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
            reconcileHomeFolderShortcutPlacementsInTx(
                storedByKey = storedByKey,
                affectedKeys = setOf(key),
                beforeHomeFolderKeys = beforeHomeFolderKeys,
                afterHomeFolderKeys = afterHomeFolderKeys,
            )
            pruneOrphanedFolderOnlyShortcutsInTx()
            added
        }

    /**
     * Replaces one folder's shortcut memberships in a transaction. This is the single-folder
     * counterpart to the draft save; removing a member from a Home folder returns the shortcut to
     * top-level Home (see [reconcileHomeFolderShortcutPlacementsInTx]).
     */
    suspend fun setFolderShortcuts(folderId: Long, shortcuts: List<FolderShortcut>) =
        database.withTransaction {
            folderDao.getFolderById(folderId) ?: return@withTransaction
            val storedByKey = canonicalizeShortcutRowsInTx()
            val previousKeys = folderDao.getShortcutsForFolder(folderId)
                .mapTo(HashSet()) { it.shortcutKey }
            val beforeHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
            val newKeys = replaceFolderShortcutsInTx(
                folderId = folderId,
                shortcuts = shortcuts,
                storedByKey = storedByKey,
            )
            val afterHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
            reconcileHomeFolderShortcutPlacementsInTx(
                storedByKey = storedByKey,
                affectedKeys = previousKeys + newKeys,
                beforeHomeFolderKeys = beforeHomeFolderKeys,
                afterHomeFolderKeys = afterHomeFolderKeys,
            )
            pruneOrphanedFolderOnlyShortcutsInTx()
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
                val existingShortcuts = folderDao.getShortcutsForFolder(folderId)
                val nextPos = maxOf(
                    existing.maxOfOrNull { it.position } ?: -1,
                    existingShortcuts.maxOfOrNull { it.position } ?: -1,
                ) + 1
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
        }
    }

    suspend fun toggleAppInFolder(app: AppInfo, folderId: Long): Boolean {
        if (app.isPrivateSpace) return false
        val userStr = app.userSerialNumber.toString()
        return database.withTransaction {
            val folder = folderDao.getFolderById(folderId) ?: return@withTransaction false
            val existing = folderDao.getAppsForFolder(folderId)
            val existingShortcuts = folderDao.getShortcutsForFolder(folderId)
            if (existing.any { it.appKey == app.appKey }) {
                folderDao.deleteAppFromFolder(folderId, app.packageName, userStr)
                compactFolderAppsInTx(folderId)
                false
            } else {
                val nextPos = maxOf(
                    existing.maxOfOrNull { it.position } ?: -1,
                    existingShortcuts.maxOfOrNull { it.position } ?: -1,
                ) + 1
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

    /**
     * Saves one folder edit (name, apps, placement, icon and optional shortcut memberships) in a
     * single transaction. Pass [shortcuts] as null to leave existing memberships untouched; a list
     * is authoritative for the folder and is reconciled with placement changes atomically.
     */
    suspend fun updateFolder(
        folderId: Long,
        name: String,
        apps: List<FolderApp>,
        fallbackName: String,
        privateKeys: Set<String> = emptySet(),
        placement: FolderPlacement? = null,
        customIcon: String? = null,
        shortcuts: List<FolderShortcut>? = null,
    ) {
        database.withTransaction {
            val existing = folderDao.getFolderById(folderId) ?: return@withTransaction
            val effectivePlacement = placement ?: existing.resolvedPlacement
            val storedByKey = canonicalizeShortcutRowsInTx()
            val previousShortcutKeys = folderDao.getShortcutsForFolder(folderId)
                .mapTo(HashSet()) { it.shortcutKey }
            val beforeHomeFolderKeys = shortcutKeysInHomeFoldersInTx()

            folderDao.updateFolderName(folderId, normalizeFolderName(name, fallbackName))
            if (placement != null) folderDao.updateFolderPlacement(folderId, placement.id)
            folderDao.updateFolderCustomIcon(folderId, customIcon)

            val normalized = sanitizeFolderApps(
                folderId = folderId,
                apps = apps,
                privateKeys = privateKeys,
            )

            folderDao.deleteAllAppsInFolder(folderId)
            if (normalized.isNotEmpty()) {
                folderDao.upsertFolderApps(normalized)
                if (effectivePlacement.isOnHome) {
                    normalized.forEach { app ->
                        favoriteDao.deleteByPackageAndUser(app.packageName, app.userHandleString)
                    }
                }
            }

            val newShortcutKeys = if (shortcuts != null) {
                replaceFolderShortcutsInTx(
                    folderId = folderId,
                    shortcuts = shortcuts,
                    storedByKey = storedByKey,
                    privateKeys = privateKeys,
                )
            } else {
                // Keep existing memberships untouched but preserve their mixed positions.
                val existingShortcuts = folderDao.getShortcutsForFolder(folderId)
                val normalizedShortcuts = sanitizeExistingFolderShortcuts(
                    folderId = folderId,
                    shortcuts = existingShortcuts,
                    privateKeys = privateKeys,
                )
                if (normalizedShortcuts != existingShortcuts) {
                    folderDao.deleteAllShortcutsInFolder(folderId)
                    if (normalizedShortcuts.isNotEmpty()) {
                        folderDao.upsertFolderShortcuts(normalizedShortcuts)
                    }
                }
                existingShortcuts.mapTo(HashSet()) { it.shortcutKey }
            }
            val afterHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
            reconcileHomeFolderShortcutPlacementsInTx(
                storedByKey = storedByKey,
                affectedKeys = previousShortcutKeys + newShortcutKeys,
                beforeHomeFolderKeys = beforeHomeFolderKeys,
                afterHomeFolderKeys = afterHomeFolderKeys,
            )
            pruneOrphanedFolderOnlyShortcutsInTx()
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

    suspend fun deleteFolder(folderId: Long): Int? = database.withTransaction {
        val folder = folderDao.getFolderById(folderId)
        val removedWidgetId = folder?.widgetId?.takeIf { it > 0 }
        val removedShortcutKeys = folderDao.getShortcutsForFolder(folderId).map { it.shortcutKey }
        folderDao.deleteAllAppsInFolder(folderId)
        folderDao.deleteAllShortcutsInFolder(folderId)
        folderDao.deleteFolder(folderId)
        if (folder?.isOnHome == true) {
            val storedByKey = shortcutDao.getAllOnce().associateBy { it.shortcutKey }
            for (key in removedShortcutKeys) {
                val stored = storedByKey[key] ?: continue
                if (shortcutIsInHomeFolderInTx(key)) continue
                val marker = parseFolderRestorePlacement(stored.placement)
                if (marker != null) {
                    val restored = if (marker == ShortcutPlacement.HOME || marker == ShortcutPlacement.BOTH) {
                        ShortcutPlacement.HOME.id
                    } else {
                        ShortcutPlacement.FOLDER_ONLY.id
                    }
                    shortcutDao.updatePlacement(
                        stored.packageName,
                        stored.shortcutId,
                        stored.userSerial,
                        restored,
                    )
                }
            }
        }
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
            val containedShortcuts = folderDao.getShortcutsForFolder(folderId)
            val containedShortcutKeys = containedShortcuts.mapTo(HashSet()) { it.shortcutKey }

            val remainingFolders = allFolders.filter { it.id != folderId }
            val existingTopKeys = allFavs.mapTo(HashSet()) {
                "${it.packageName}|${it.userHandleString.ifBlank { "0" }}"
            }

            val expandedFavs = ArrayList<FavoriteApp>(contained.size)
            for (item in contained) {
                val userStr = item.userHandleString.ifBlank { "0" }
                val key = "${item.packageName}|$userStr"
                if (key in privateKeys || !existingTopKeys.add(key)) continue
                expandedFavs.add(
                    FavoriteApp(
                        position = 0,
                        packageName = item.packageName,
                        activityClassName = item.activityClassName,
                        displayName = item.displayName,
                        userHandleString = userStr,
                    )
                )
            }

            val allShortcuts = shortcutDao.getAllOnce()
            val promotedOrder = containedShortcuts
                .sortedBy { it.position }
                .mapNotNull { fs ->
                    allShortcuts.firstOrNull { it.shortcutKey == fs.shortcutKey && it.appKey !in privateKeys }
                }
                .map { existing ->
                    existing.copy(
                        placement = ShortcutPlacement.of(onHome = true, inDrawer = existing.isInDrawer).id,
                    )
                }
            val topShortcuts = allShortcuts.filter { it.isOnHome && it.shortcutKey !in containedShortcutKeys }
            val nonHomeShortcuts = allShortcuts.filter { !it.isOnHome && it.shortcutKey !in containedShortcutKeys }

            val mixed = ArrayList<Pair<Int, Any>>(allFavs.size + allFolders.size + topShortcuts.size + 1)
            allFavs.forEach { mixed.add(it.position to it) }
            remainingFolders.forEach { mixed.add(it.position to it) }
            topShortcuts.forEach { mixed.add(it.position to it) }
            mixed.add(target.position to (expandedFavs + promotedOrder))
            mixed.sortBy { it.first }

            val finalFavs = ArrayList<FavoriteApp>(allFavs.size + expandedFavs.size)
            val finalFolders = ArrayList<Pair<Long, Int>>(remainingFolders.size)
            val finalShortcuts = ArrayList<HomeShortcut>(allShortcuts.size)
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
                        item.forEach { expanded ->
                            when (expanded) {
                                is FavoriteApp -> {
                                    finalFavs.add(expanded.copy(position = nextPos))
                                    nextPos += 1
                                }
                                is HomeShortcut -> {
                                    finalShortcuts.add(expanded.copy(position = nextPos))
                                    nextPos += 1
                                }
                            }
                        }
                    }
                }
            }
            finalShortcuts.addAll(nonHomeShortcuts)

            folderDao.deleteAllAppsInFolder(folderId)
            folderDao.deleteAllShortcutsInFolder(folderId)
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

        // Collapse any legacy duplicate rows (blank serial vs "0") by the canonical shortcut key.
        val existingByKey = LinkedHashMap<String, HomeShortcut>()
        for (row in shortcutDao.getAllOnce()) {
            val key = row.shortcutKey
            val current = existingByKey[key]
            if (
                current == null ||
                (row.isOnHome && !current.isOnHome) ||
                (row.customLabel != null && current.customLabel == null)
            ) {
                existingByKey[key] = row
            }
        }
        val existingShortcuts = existingByKey.values.toList()
        val beforeHomeFolderKeys = shortcutKeysInHomeFoldersInTx()
        val removedHomeFolderShortcutKeys = HashSet<String>()
        for (removedId in removedIds) {
            folderDao.getShortcutsForFolder(removedId)
                .mapTo(removedHomeFolderShortcutKeys) { it.shortcutKey }
            folderDao.deleteAllAppsInFolder(removedId)
            folderDao.deleteAllShortcutsInFolder(removedId)
            folderDao.deleteFolder(removedId)
        }

            val newFavorites = ArrayList<FavoriteApp>(draft.entries.size)
            val seenFavKeys = HashSet<String>(draft.entries.size)
            val topLevelShortcuts = ArrayList<HomeShortcut>()
            val seenShortcutKeys = HashSet<String>()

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
                        val rawApps = draft.folderApps[entry.id].orEmpty()
                        val rawFolderShortcuts = draft.folderShortcuts?.get(entry.id)
                        // Apps and shortcuts share one positional order; sanitize both streams
                        // while preserving their stored cross-type positions.
                        val normalizedApps = sanitizeFolderApps(
                            folderId = persistedId,
                            apps = rawApps,
                            privateKeys = privateKeys,
                        )
                        folderDao.deleteAllAppsInFolder(persistedId)
                        if (normalizedApps.isNotEmpty()) {
                            folderDao.upsertFolderApps(normalizedApps)
                        }
                        if (rawFolderShortcuts != null) {
                            val normalizedShortcuts = sanitizeFolderShortcuts(
                                folderId = persistedId,
                                shortcuts = rawFolderShortcuts,
                                existingByKey = existingByKey,
                                draft = draft,
                                privateKeys = privateKeys,
                            )
                            folderDao.deleteAllShortcutsInFolder(persistedId)
                            if (normalizedShortcuts.isNotEmpty()) {
                                folderDao.upsertFolderShortcuts(normalizedShortcuts)
                            }
                        }
                    }
                    is HomeEditEntry.Shortcut -> {
                        val shortcut = entry.shortcut
                        if (shortcut.appKey !in privateKeys && seenShortcutKeys.add(shortcut.shortcutKey)) {
                            val base = existingByKey[shortcut.shortcutKey] ?: shortcut
                            val inDrawer = base.isInDrawer || shortcut.isInDrawer
                            topLevelShortcuts.add(
                                base.copy(
                                    position = index,
                                    userHandleString = base.userSerial,
                                    placement = ShortcutPlacement.of(
                                        onHome = true,
                                        inDrawer = inDrawer,
                                    ).id,
                                )
                            )
                        }
                    }
                }
            }

            val allFoldersAfterSave = folderDao.getAllFoldersOnce()
            val homeFolderIdsAfterSave = allFoldersAfterSave
                .filter { it.isOnHome }
                .mapTo(HashSet()) { it.id }
            val allFolderShortcutsAfterSave = folderDao.getAllFolderShortcutsOnce()
            val allFolderShortcutKeys = allFolderShortcutsAfterSave
                .mapTo(HashSet()) { it.shortcutKey }
            val homeFolderShortcutKeys = allFolderShortcutsAfterSave
                .asSequence()
                .filter { it.folderId in homeFolderIdsAfterSave }
                .mapTo(HashSet()) { it.shortcutKey }

            val finalShortcutsByKey = LinkedHashMap<String, HomeShortcut>()
            // Draft entries stay top-level unless they also sit in a Home folder (then the folder
            // row is their single Home entry) or unless the caller only moved them into a folder.
            for (shortcut in topLevelShortcuts) {
                val key = shortcut.shortcutKey
                val placed = if (key in homeFolderShortcutKeys) {
                    val preFolder = ShortcutPlacement.fromId(folderRestoreBasePlacement(shortcut.placement))
                    shortcut.copy(placement = folderRestorePlacementFor(preFolder))
                } else {
                    shortcut
                }
                finalShortcutsByKey[key] = placed
            }
            // Shortcuts that left a Home folder because the folder moved to the drawer (or lost
            // only their Home-folder membership) return to top-level Home; drawer-only folder
            // membership never changes Home placement. A deleted folder keeps its old destructive
            // cleanup semantics.
            val returnedKeys = beforeHomeFolderKeys - homeFolderShortcutKeys - removedHomeFolderShortcutKeys
            var nextReturnedPosition = draft.entries.size
            // Keep rows removed from the top-level draft when they still belong to the drawer or
            // to a folder, or restore the placement they had before entering a Home folder.
            for (existing in existingShortcuts) {
                val key = existing.shortcutKey
                if (key in seenShortcutKeys) continue
                if (existing.appKey in privateKeys) continue
                val placement = when {
                    key in homeFolderShortcutKeys -> {
                        val preFolder = ShortcutPlacement.fromId(folderRestoreBasePlacement(existing.placement))
                        folderRestorePlacementFor(preFolder)
                    }
                    key in returnedKeys -> {
                        parseFolderRestorePlacement(existing.placement)?.id ?: ShortcutPlacement.HOME.id
                    }
                    existing.isInDrawer -> ShortcutPlacement.DRAWER.id
                    key in allFolderShortcutKeys -> ShortcutPlacement.FOLDER_ONLY.id
                    else -> null
                } ?: continue
                val restoredOnHome = key in returnedKeys &&
                    parseFolderRestorePlacement(existing.placement)?.isOnHome == true
                val position = if (restoredOnHome && !existing.isOnHome) {
                    nextReturnedPosition++
                } else {
                    existing.position
                }
                finalShortcutsByKey.putIfAbsent(
                    key,
                    existing.copy(
                        position = position,
                        placement = placement,
                        userHandleString = existing.userSerial,
                    )
                )
            }
            val newShortcuts = finalShortcutsByKey.values.toList()

            favoriteDao.deleteAll()
            if (newFavorites.isNotEmpty()) {
                favoriteDao.insertAll(newFavorites)
            }
            shortcutDao.deleteAll()
            if (newShortcuts.isNotEmpty()) {
                shortcutDao.insertAll(newShortcuts)
            }
            pruneOrphanedFolderOnlyShortcutsInTx()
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
        folderDao.deleteAllFolderShortcuts()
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
            // Backups do not carry shortcuts: keep the current ones, after the restored items.
            // Promote folder-only shortcuts to Home so none are orphaned by replaced folders.
            val shortcuts = shortcutDao.getAllOnce()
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
                            parseFolderRestorePlacement(shortcut.placement)?.id ?: shortcut.placement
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
            folderDao.deleteShortcutsByPackageAndUser(packageName, userStr)
            favoriteDao.deleteByPackageAndUser(packageName, userStr)
            shortcutDao.deleteByPackageAndUser(packageName, userStr)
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

    private suspend fun compactFolderShortcutsInTx(folderId: Long) {
        val remaining = folderDao.getShortcutsForFolder(folderId)
            .sortedBy { it.position }
            .mapIndexed { idx, shortcut -> shortcut.copy(position = idx) }
        folderDao.deleteAllShortcutsInFolder(folderId)
        if (remaining.isNotEmpty()) {
            folderDao.upsertFolderShortcuts(remaining)
        }
    }

    private suspend fun pruneOrphanedFolderOnlyShortcutsInTx() {
        val referenced = folderDao.getAllFolderShortcutsOnce()
            .mapTo(HashSet()) { it.shortcutKey }
        for (shortcut in shortcutDao.getAllOnce()) {
            val storedPlacement = ShortcutPlacement.fromId(folderRestoreBasePlacement(shortcut.placement))
            if (storedPlacement == ShortcutPlacement.FOLDER_ONLY && shortcut.shortcutKey !in referenced) {
                shortcutDao.delete(shortcut.packageName, shortcut.shortcutId, shortcut.userSerial)
            }
        }
    }
}

private fun sanitizeFolderApps(
    folderId: Long,
    apps: List<FolderApp>,
    privateKeys: Set<String>,
): List<FolderApp> {
    val seen = HashSet<String>(apps.size)
    val normalized = ArrayList<FolderApp>(apps.size)
    for (item in apps.sortedBy { it.position }) {
        val userStr = item.userHandleString.ifBlank { "0" }
        val key = "${item.packageName}|$userStr"
        if (key in privateKeys || !seen.add(key)) continue
        normalized.add(
            item.copy(
                folderId = folderId,
                position = item.position,
                userHandleString = userStr,
            )
        )
    }
    return normalized
}

private fun sanitizeFolderShortcuts(
    folderId: Long,
    shortcuts: List<FolderShortcut>,
    existingByKey: Map<String, HomeShortcut>,
    draft: HomeEditDraft,
    privateKeys: Set<String>,
): List<FolderShortcut> {
    val seen = HashSet<String>(shortcuts.size)
    val normalized = ArrayList<FolderShortcut>(shortcuts.size)
    for (item in shortcuts.sortedBy { it.position }) {
        val stored = existingByKey[item.shortcutKey] ?: draft.storedShortcut(item.shortcutKey)
        val packageName = stored?.packageName ?: item.packageName
        val shortcutId = stored?.shortcutId ?: item.shortcutId
        val serial = stored?.userSerial ?: item.userSerial
        if (shortcutId.isBlank()) continue
        if ("$packageName|$serial" in privateKeys) continue
        val key = homeShortcutKey(packageName, serial, shortcutId)
        if (!seen.add(key)) continue
        normalized.add(
            FolderShortcut(
                folderId = folderId,
                position = item.position,
                packageName = packageName,
                shortcutId = shortcutId,
                userHandleString = serial,
            )
        )
    }
    return normalized
}

private fun sanitizeExistingFolderShortcuts(
    folderId: Long,
    shortcuts: List<FolderShortcut>,
    privateKeys: Set<String>,
): List<FolderShortcut> {
    val seen = HashSet<String>(shortcuts.size)
    val normalized = ArrayList<FolderShortcut>(shortcuts.size)
    val initialPositions = shortcuts.associate { it.shortcutKey to it.position }
    var nextPosition = (shortcuts.maxOfOrNull { it.position } ?: -1) + 1
    for (item in shortcuts.sortedWith(compareBy<FolderShortcut> { it.position }.thenBy { it.shortcutKey })) {
        if (item.shortcutId.isBlank() || item.appKey in privateKeys) continue
        if (!seen.add(item.shortcutKey)) continue
        val position = initialPositions[item.shortcutKey] ?: nextPosition++
        normalized.add(item.copy(folderId = folderId, position = position, userHandleString = item.userSerial))
    }
    return normalized
}
