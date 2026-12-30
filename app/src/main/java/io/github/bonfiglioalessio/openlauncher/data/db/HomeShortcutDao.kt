package io.github.bonfiglioalessio.openlauncher.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.github.bonfiglioalessio.openlauncher.data.model.HomeShortcut
import kotlinx.coroutines.flow.Flow

@Dao
interface HomeShortcutDao {
    @Query("SELECT * FROM home_shortcuts ORDER BY position ASC")
    fun observeAll(): Flow<List<HomeShortcut>>

    /**
     * Top-level shortcut rows plus any folder-only shortcut members, in one query so both
     * tables are observed and emitted atomically. Combining separate per-table flows can expose
     * a half-applied move (top-level row gone before the folder row appears), and the pinned-set
     * sync would then unpin the shortcut that was just moved into a folder.
     *
     * In the Room v13 schema a folder member normally has both a `home_shortcuts` row and a
     * `folder_shortcuts` membership row; the membership row is therefore only added here when no
     * matching `home_shortcuts` row exists (e.g. legacy data), keeping one result per shortcut key.
     */
    @Query(
        "SELECT position, packageName, shortcutId, label, userHandleString, placement, customLabel, customIcon " +
            "FROM home_shortcuts " +
            "UNION ALL " +
            "SELECT fs.position, fs.packageName, fs.shortcutId, COALESCE(hs.label, '') AS label, " +
            "fs.userHandleString, COALESCE(hs.placement, 'folder_only') AS placement, " +
            "hs.customLabel, hs.customIcon " +
            "FROM folder_shortcuts fs " +
            "LEFT JOIN home_shortcuts hs ON hs.packageName = fs.packageName " +
            "AND hs.shortcutId = fs.shortcutId " +
            "AND (hs.userHandleString = fs.userHandleString " +
            "OR (hs.userHandleString = '0' AND fs.userHandleString = '') " +
            "OR (hs.userHandleString = '' AND fs.userHandleString = '0')) " +
            "WHERE hs.packageName IS NULL " +
            "ORDER BY position ASC"
    )
    fun observeAllWithFolderMembers(): Flow<List<HomeShortcut>>

    @Query("SELECT * FROM home_shortcuts ORDER BY position ASC")
    suspend fun getAllOnce(): List<HomeShortcut>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(shortcut: HomeShortcut)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(shortcuts: List<HomeShortcut>)

    @Query(
        "DELETE FROM home_shortcuts WHERE packageName = :packageName AND shortcutId = :shortcutId " +
            "AND (userHandleString = :userHandleString OR (:userHandleString = '0' AND userHandleString = ''))"
    )
    suspend fun delete(packageName: String, shortcutId: String, userHandleString: String)

    @Query(
        "DELETE FROM home_shortcuts WHERE packageName = :packageName " +
            "AND (userHandleString = :userHandleString OR (:userHandleString = '0' AND userHandleString = ''))"
    )
    suspend fun deleteByPackageAndUser(packageName: String, userHandleString: String)

    @Query("DELETE FROM home_shortcuts")
    suspend fun deleteAll()

    @Query(
        "UPDATE home_shortcuts SET placement = :placement " +
            "WHERE packageName = :packageName AND shortcutId = :shortcutId " +
            "AND (userHandleString = :userHandleString OR (:userHandleString = '0' AND userHandleString = ''))"
    )
    suspend fun updatePlacement(packageName: String, shortcutId: String, userHandleString: String, placement: String)

    @Query(
        "UPDATE home_shortcuts SET customLabel = :customLabel " +
            "WHERE packageName = :packageName AND shortcutId = :shortcutId " +
            "AND (userHandleString = :userHandleString OR (:userHandleString = '0' AND userHandleString = ''))"
    )
    suspend fun updateCustomLabel(packageName: String, shortcutId: String, userHandleString: String, customLabel: String?)

    @Query(
        "UPDATE home_shortcuts SET customIcon = :customIcon " +
            "WHERE packageName = :packageName AND shortcutId = :shortcutId " +
            "AND (userHandleString = :userHandleString OR (:userHandleString = '0' AND userHandleString = ''))"
    )
    suspend fun updateCustomIcon(packageName: String, shortcutId: String, userHandleString: String, customIcon: String?)

    @Query(
        "UPDATE home_shortcuts SET position = :position " +
            "WHERE packageName = :packageName AND shortcutId = :shortcutId " +
            "AND (userHandleString = :userHandleString OR (:userHandleString = '0' AND userHandleString = ''))"
    )
    suspend fun updatePosition(packageName: String, shortcutId: String, userHandleString: String, position: Int)

    @Query("SELECT MAX(position) FROM home_shortcuts")
    suspend fun maxPosition(): Int?
}
