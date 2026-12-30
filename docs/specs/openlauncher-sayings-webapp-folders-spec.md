# OpenLauncher: header saying wrap + browser web apps in favorites folders

Requested by Andy, 2026-12-30 11:21 CET. Repo: randonline/openLauncher (fork). Base branch: `andy/personal` (91b4b4c, includes Header sayings). Work branch: `andy/sayings-wrap-webapp-folders`. PR target: `andy/personal` on randonline/openLauncher (NOT upstream bonfiglioalessio/openLauncher).

Out of scope: do NOT change spacing/layout of the chips row (Signal, WhatsApp, Hub, Timeline). Andy explicitly said no.

## Slice 1: long header saying goes on its own line

Where: `app/src/main/java/io/github/bonfiglioalessio/openlauncher/ui/components/ClockBatteryHeader.kt`, the date row (`Row(Modifier.padding(top = 8.dp))`, around lines 250-290). Today the saying is a second `Text` in that Row with `maxLines = 1`, `overflow = TextOverflow.Ellipsis`, `weight(1f, fill = false)`, prefixed by a dimmed `"  ·  "`. Screenshot: "Wed 30 dec · 68% · lack of persistence is s…".

Required behaviour:
- If the inline saying (separator + saying) fits in the remaining width of the date/battery line: render exactly as now (inline, same separator, same alphas).
- If it does not fit: the date · battery line stays as is, and the saying is shown on its own line directly under it, full text, wrapping to more lines if needed, never ellipsized. Same `dateLineStyle`, same colour/alpha as the inline saying (0.90f of overlay text), same alignment as the date line start, same tap behaviour (tap advances to the next saying). No leading "·" on the own-line variant.
- Decide fit by measuring, e.g. `rememberTextMeasurer()` with the resolved style and density/fontScale, comparing date width + separator+saying width against the row's max width (`BoxWithConstraints` or `SubcomposeLayout`). Avoid a visible one-frame flicker of the ellipsized form (measure before drawing, or use onTextLayout overflow only as fallback).
- Keep semantics/contentDescription sensible; no change when there are no sayings.
- Tests: extract the fit decision into a pure function (e.g. `headerSayingNeedsOwnLine(dateWidth, sayingWithSeparatorWidth, maxWidth): Boolean`) and unit-test fits / exactly fits / overflow / zero width. Existing HeaderSayingsTest must still pass.

## Slice 2: pinned browser web apps cannot be dropped into a favorites folder

Observed on the Pixel (dumpsys shortcut): "Grok" (id 3d254311-…) and "Octopus" (id c233490c-…) are **pinned shortcuts owned by `app.vanadium.browser`** (Chromium web-app shortcuts, ACTION_START_WEBAPP). They live on Home in `home_shortcuts` as `HomeShortcut`, not as `FavoriteApp`.

Root cause found in code (structural analysis, not yet reproduced on device):
- `ui/home/EditFavoritesSheet.kt` (~line 181): drop targets are folders; the dragged row may be a `HomeEditEntry.Shortcut` (shortcut rows have a drag handle, ~line 403), and `onDropOnTarget` calls `draft.mergeAppIntoFolder(from, target)`.
- `ui/home/HomeLayoutDraft.kt` `mergeAppIntoFolder`: `val appEntry = entries[fromIndex] as? HomeEditEntry.App ?: return this` — a shortcut is silently ignored, so the drop does nothing.
- `folder_apps` (`FolderApp`, DB version 11) stores only packageName/activityClassName/user; its primary key is (folderId, packageName, userHandleString). Grok and Octopus share package `app.vanadium.browser`, so the table cannot hold both, nor tell a shortcut from the browser app.
- `EditFolderSheet.kt` folder app picker lists `allApps` only, so shortcuts can't be added there either.
- Folder rendering/launch resolves members to installed apps; shortcut members must render their shortcut icon/label and launch via `LauncherApps.startShortcut` (see `HomeShortcutRepository` ~lines 193, 259).

Required:
1. Room migration 11 -> 12 (add `MIGRATION_11_12` in `di/AppModule.kt` and register it; the DB uses `fallbackToDestructiveMigration`, so a missing migration would WIPE Andy's layout — mandatory). Add nullable `shortcutId` to `folder_apps` (existing rows = apps, NULL). SQLite cannot alter a primary key, so recreate the table with PK (folderId, packageName, userHandleString, shortcutId) — note NULLs are distinct in SQLite unique keys, so enforce app-row uniqueness in code as today (sanitizeFolderApps) or use `shortcutId TEXT NOT NULL DEFAULT ''`. Copy all existing rows. Migration must preserve existing folders and members.
2. Draft model: allow a shortcut entry to be merged into a folder (drop on folder), removed from the folder again (back to Home top level or removed, consistent with how apps behave), reordered inside the folder, and ungrouped with the folder (shortcut returns to Home as a HomeShortcut). Keep positions consistent across favorite_apps, home_folders and home_shortcuts.
3. Persist on save (`saveHomeLayout`) and load: shortcut members survive restart.
4. Folder UI (home folder sheet/popup, folder preview icon): show shortcut members with their shortcut icon and label; tapping launches the pinned shortcut; if the shortcut is gone/disabled, hide or show the cached label consistently with how Home handles missing shortcuts, and prune on cleanup like `pruneRemovedApp`.
5. EditFolderSheet picker: also offer pinned Home shortcuts (Grok, Octopus) as selectable members. Optional but preferred.
6. Backup/restore: include shortcut members if feasible; at minimum old backups restore unchanged and shortcut members are not corrupted.
7. Unit tests: merge shortcut into folder in the draft; two Vanadium shortcuts (Grok, Octopus) in the same folder coexist; save/load round trip; remove/ungroup returns shortcut to Home; migration 11->12 keeps existing folder apps (Robolectric/MigrationTest if the project has one, otherwise DAO-level test).

## Build, signing, install (Home Ops does this, not dev-code)
- Build env on the box: repo /workspace/openlauncher-fix, JDK /workspace/android-toolchain/jdk-25.0.5.1+2, SDK /workspace/android-toolchain/sdk (local.properties sdk.dir).
- Release build: `./gradlew :app:testDebugUnitTest :app:assembleRelease -PdebugSignRelease=true`. The installed APK (lastUpdateTime 2026-12-28 15:08:42) is signed with the Android debug certificate SHA-256 4EA6FB47210647B94F663841F2EF8B7DA08EEA8FF3908BABEBE8C35F1A15E061 (= /home/box/.android/debug.keystore). Update must use the same key. Never uninstall or clear data.
- CI: pr-check.yml only runs for PRs targeting main, so a PR into andy/personal gets no CI; run tests locally.

## Process
- Commit and push WIP early to `andy/sayings-wrap-webapp-folders`; keep the draft PR updated. Do not merge; Home Ops reviews, merges and installs.
- Do not touch any phone.

## Lessons
(none yet)
