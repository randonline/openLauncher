package io.github.bonfiglioalessio.openlauncher.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity

/** Where a pinned shortcut is shown. Folder membership is stored in `folder_shortcuts`. */
enum class ShortcutPlacement(val id: String) {
    HOME("home"),
    DRAWER("drawer"),
    BOTH("both"),
    FOLDER_ONLY("folder_only");

    val isOnHome: Boolean get() = this == HOME || this == BOTH
    val isInDrawer: Boolean get() = this == DRAWER || this == BOTH

    companion object {
        fun fromId(id: String?): ShortcutPlacement =
            entries.firstOrNull { it.id == id?.trim() } ?: HOME

        fun of(onHome: Boolean, inDrawer: Boolean): ShortcutPlacement = when {
            onHome && inDrawer -> BOTH
            onHome -> HOME
            inDrawer -> DRAWER
            else -> FOLDER_ONLY
        }
    }
}

/**
 * An app shortcut (`ShortcutInfo`) kept pinned by OpenLauncher.
 *
 * Positions share one space with `favorite_apps` and `home_folders` when shown on Home. Rows are
 * keyed by `(packageName, shortcutId, userHandleString)` so the same shortcut id of two profiles
 * never collides. Private Space shortcuts are never stored.
 */
@Immutable
@Entity(
    tableName = "home_shortcuts",
    primaryKeys = ["packageName", "shortcutId", "userHandleString"],
)
data class HomeShortcut(
    val position: Int,
    val packageName: String,
    val shortcutId: String,
    /** Last label seen, shown while the live one cannot be read (e.g. not the default launcher). */
    val label: String,
    val userHandleString: String = "0",
    val placement: String = ShortcutPlacement.HOME.id,
    val customLabel: String? = null,
    /** Optional [AppIconOverride] id replacing the shortcut icon; null shows the shortcut icon. */
    val customIcon: String? = null,
) {
    val userSerial: String get() = userHandleString.ifBlank { "0" }

    /** Stored placement as a normal [ShortcutPlacement]; folder-restore markers report Folder-only. */
    val resolvedPlacement: ShortcutPlacement
        get() = if (parseFolderRestorePlacement(placement) != null) {
            ShortcutPlacement.FOLDER_ONLY
        } else {
            ShortcutPlacement.fromId(placement)
        }

    /** True for a real top-level Home placement, not a shortcut stored inside a Home folder. */
    val isOnHome: Boolean get() = resolvedPlacement.isOnHome

    /** Drawer visibility, including the pre-folder placement remembered while in a Home folder. */
    val isInDrawer: Boolean
        get() = (parseFolderRestorePlacement(placement)?.isInDrawer == true) || resolvedPlacement.isInDrawer

    /** Key of the app that owns the shortcut (`package|userSerial`), like [AppInfo.appKey]. */
    val appKey: String get() = "$packageName|$userSerial"

    val shortcutKey: String get() = homeShortcutKey(packageName, userSerial, shortcutId)

    fun effectiveLabel(liveLabel: String?): String =
        customLabel?.trim()?.takeIf { it.isNotEmpty() }
            ?: liveLabel?.trim()?.takeIf { it.isNotEmpty() }
            ?: label
}

fun homeShortcutKey(packageName: String, userSerial: String, shortcutId: String): String =
    "$packageName|${userSerial.ifBlank { "0" }}|$shortcutId"

/** Prefix of a stored folder-restore marker that encodes a shortcut's pre-folder placement. */
private const val FOLDER_RESTORE_PREFIX = "restore:"

/**
 * Stored value remembering the placement a shortcut had before joining a Home folder while the
 * shortcut itself is stored as folder-only. Not a user-facing placement.
 */
fun folderRestorePlacementFor(preFolderPlacement: ShortcutPlacement): String =
    "$FOLDER_RESTORE_PREFIX${preFolderPlacement.id}"

/** Parses a stored folder-restore marker, or null when [placement] is a normal placement. */
fun parseFolderRestorePlacement(placement: String?): ShortcutPlacement? {
    val raw = placement?.trim() ?: return null
    if (!raw.startsWith(FOLDER_RESTORE_PREFIX)) return null
    val id = raw.removePrefix(FOLDER_RESTORE_PREFIX)
    return ShortcutPlacement.entries.firstOrNull { it.id == id }
}

/** The visible placement: the remembered pre-folder placement when present, otherwise [placement]. */
fun folderRestoreBasePlacement(placement: String?): String =
    parseFolderRestorePlacement(placement)?.id ?: placement.orEmpty()

/** What the system currently reports for a stored shortcut. */
@Immutable
data class LiveShortcut(
    val label: String,
    val isEnabled: Boolean = true,
    val disabledMessage: String? = null,
)
