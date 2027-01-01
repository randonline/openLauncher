package io.github.bonfiglioalessio.openlauncher.util

import android.net.Uri
import androidx.compose.runtime.Immutable
import io.github.bonfiglioalessio.openlauncher.data.model.AppInfo
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

enum class HorizontalSwipeDirection {
    LEFT,
    RIGHT,
}

@Immutable
sealed interface HomeSwipeAction {
    data object Default : HomeSwipeAction
    data object None : HomeSwipeAction
    data object AllApps : HomeSwipeAction
    data class LaunchApp(val appKey: String) : HomeSwipeAction

    fun toStorageValue(): String? = when (this) {
        Default -> null
        None -> NONE_ID
        AllApps -> ALL_APPS_ID
        is LaunchApp -> "$APP_PREFIX$appKey"
    }

    companion object {
        private const val NONE_ID = "none"
        private const val ALL_APPS_ID = "all_apps"
        private const val APP_PREFIX = "app:"

        fun fromStorageValue(raw: String?): HomeSwipeAction {
            val trimmed = raw?.trim().orEmpty()
            return when {
                trimmed.isEmpty() -> Default
                trimmed == NONE_ID -> None
                trimmed == ALL_APPS_ID -> AllApps
                trimmed.startsWith(APP_PREFIX) -> {
                    val key = trimmed.removePrefix(APP_PREFIX).trim()
                    if (key.isEmpty()) Default else LaunchApp(key)
                }
                else -> Default
            }
        }
    }
}

fun resolveHomeSwipeAction(
    direction: HorizontalSwipeDirection,
    configured: HomeSwipeAction,
    leftHandMode: Boolean,
): HomeSwipeAction {
    if (configured != HomeSwipeAction.Default) return configured
    val isDefaultAllAppsDirection =
        (leftHandMode && direction == HorizontalSwipeDirection.RIGHT) ||
            (!leftHandMode && direction == HorizontalSwipeDirection.LEFT)
    return if (isDefaultAllAppsDirection) HomeSwipeAction.AllApps else HomeSwipeAction.None
}

enum class BottomBarMode(val id: String) {
    NONE("none"),
    SEARCH("search"),
    GEMINI("gemini");

    companion object {
        fun fromId(id: String?): BottomBarMode =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}

const val WEB_SEARCH_QUERY_PLACEHOLDER = "%s"

enum class CustomWebSearchUrlError {
    BLANK,
    INVALID_SCHEME,
    MISSING_PLACEHOLDER,
    MULTIPLE_PLACEHOLDERS,
    MALFORMED,
}

/**
 * Validates a user-supplied search URL template. It must be an http(s) URL with exactly one
 * [WEB_SEARCH_QUERY_PLACEHOLDER] where the encoded query is inserted.
 */
fun validateCustomWebSearchUrl(raw: String?): CustomWebSearchUrlError? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return CustomWebSearchUrlError.BLANK
    if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return CustomWebSearchUrlError.MALFORMED
    val firstPlaceholder = trimmed.indexOf(WEB_SEARCH_QUERY_PLACEHOLDER)
    if (firstPlaceholder < 0) return CustomWebSearchUrlError.MISSING_PLACEHOLDER
    if (trimmed.indexOf(WEB_SEARCH_QUERY_PLACEHOLDER, firstPlaceholder + WEB_SEARCH_QUERY_PLACEHOLDER.length) >= 0) {
        return CustomWebSearchUrlError.MULTIPLE_PLACEHOLDERS
    }
    val sample = trimmed.replace(WEB_SEARCH_QUERY_PLACEHOLDER, "test")
    val uri = try {
        URI(sample)
    } catch (_: URISyntaxException) {
        return CustomWebSearchUrlError.MALFORMED
    }
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return CustomWebSearchUrlError.MALFORMED
    if (scheme != "http" && scheme != "https") return CustomWebSearchUrlError.INVALID_SCHEME
    if (uri.host.isNullOrBlank()) return CustomWebSearchUrlError.MALFORMED
    return null
}

/** Returns the trimmed template when valid, otherwise null. */
fun normalizeCustomWebSearchUrl(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    return trimmed.takeIf { validateCustomWebSearchUrl(it) == null }
}

private fun customSearchHomeUrl(template: String): String {
    val sample = template.replace(WEB_SEARCH_QUERY_PLACEHOLDER, "test")
    val uri = try {
        URI(sample)
    } catch (_: URISyntaxException) {
        return WebSearchEngine.DUCKDUCKGO.homeUrl
    }
    val scheme = uri.scheme ?: return WebSearchEngine.DUCKDUCKGO.homeUrl
    val authority = uri.rawAuthority ?: return WebSearchEngine.DUCKDUCKGO.homeUrl
    return "$scheme://$authority/"
}

enum class WebSearchEngine(
    val id: String,
    val label: String,
    val searchUrlTemplate: String,
    val homeUrl: String,
) {
    DUCKDUCKGO("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=%s", "https://duckduckgo.com/"),
    GOOGLE("google", "Google", "https://www.google.com/search?q=%s", "https://www.google.com/"),
    STARTPAGE("startpage", "Startpage", "https://www.startpage.com/sp/search?query=%s", "https://www.startpage.com/"),
    BRAVE("brave", "Brave Search", "https://search.brave.com/search?q=%s", "https://search.brave.com/"),
    KAGI("kagi", "Kagi", "https://kagi.com/search?q=%s", "https://kagi.com/"),
    CUSTOM("custom", "Custom", "", "");

    fun resolveSearchUrlTemplate(customTemplate: String? = null): String =
        if (this == CUSTOM) {
            normalizeCustomWebSearchUrl(customTemplate) ?: DUCKDUCKGO.searchUrlTemplate
        } else {
            searchUrlTemplate
        }

    fun buildSearchUrl(query: String, customTemplate: String? = null): String =
        resolveSearchUrlTemplate(customTemplate)
            .replace(WEB_SEARCH_QUERY_PLACEHOLDER, Uri.encode(query.trim()))

    fun buildHomeUrl(customTemplate: String? = null): String =
        if (this == CUSTOM) {
            normalizeCustomWebSearchUrl(customTemplate)?.let(::customSearchHomeUrl)
                ?: DUCKDUCKGO.homeUrl
        } else {
            homeUrl
        }

    companion object {
        fun fromId(id: String?): WebSearchEngine =
            entries.firstOrNull { it.id == id } ?: DUCKDUCKGO
    }
}

enum class AssistantSearchEngine(
    val id: String,
    val label: String,
    val searchUrlTemplate: String,
    val homeUrl: String,
    val sharePackage: String? = null,
    val appPackages: List<String> = emptyList(),
) {
    GEMINI(
        id = "gemini",
        label = "Gemini",
        searchUrlTemplate = "https://www.google.com/search?udm=50&q=%s",
        homeUrl = "https://gemini.google.com/",
        sharePackage = "com.google.android.apps.bard",
        appPackages = listOf("com.google.android.apps.bard"),
    ),
    CHATGPT(
        id = "chatgpt",
        label = "ChatGPT",
        searchUrlTemplate = "https://chatgpt.com/?q=%s",
        homeUrl = "https://chatgpt.com/",
        appPackages = listOf("com.openai.chatgpt"),
    ),
    PERPLEXITY(
        id = "perplexity",
        label = "Perplexity",
        searchUrlTemplate = "https://www.perplexity.ai/search?q=%s",
        homeUrl = "https://www.perplexity.ai/",
        appPackages = listOf("ai.perplexity.app.android"),
    ),
    CLAUDE(
        id = "claude",
        label = "Claude",
        searchUrlTemplate = "https://claude.ai/new?q=%s",
        homeUrl = "https://claude.ai/",
        appPackages = listOf("com.anthropic.claude"),
    ),
    DUCK_AI("duck_ai", "Duck.ai", "https://duckduckgo.com/?ia=chat&prompt=1&q=%s", "https://duck.ai/"),
    MISTRAL(
        id = "mistral",
        label = "Mistral",
        searchUrlTemplate = "https://chat.mistral.ai/chat?q=%s",
        homeUrl = "https://chat.mistral.ai/",
        appPackages = listOf("ai.mistral.chat"),
    );

    fun buildSearchUrl(query: String): String =
        searchUrlTemplate.format(Uri.encode(query.trim()))

    fun resolveInstalledApp(apps: List<AppInfo>): AppInfo? {
        if (appPackages.isEmpty()) return null
        val candidates = apps.filterNot { it.isPrivateSpace }
        return appPackages.firstNotNullOfOrNull { pkg ->
            candidates.firstOrNull { it.packageName == pkg && it.userSerialNumber == 0L }
                ?: candidates.firstOrNull { it.packageName == pkg }
        }
    }

    companion object {
        fun fromId(id: String?): AssistantSearchEngine =
            entries.firstOrNull { it.id == id } ?: GEMINI

        fun fromPackage(packageName: String): AssistantSearchEngine? =
            entries.firstOrNull { packageName in it.appPackages }
    }
}

/** Theme for launcher-drawn surfaces (Settings, sheets, dialogs); Home follows the wallpaper. */
enum class ThemeMode(val id: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromId(id: String?): ThemeMode = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/** How favorite items (apps, folders, shortcuts) are displayed on Home. */
/** Style of the built-in media player card on Home. */
enum class MediaWidgetStyle(val id: String) {
    DEFAULT("default"),
    EXPANDED("expanded");

    companion object {
        fun fromId(id: String?): MediaWidgetStyle =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

enum class FavoritesDisplayMode(val id: String) {
    DEFAULT("default"),
    ICONS_ONLY("icons_only"),
    NAMES_ONLY("names_only");

    val showIcon: Boolean get() = this != NAMES_ONLY
    val showLabel: Boolean get() = this != ICONS_ONLY

    companion object {
        fun fromId(id: String?): FavoritesDisplayMode =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** When the Home header moves on to the next saying. */
enum class HeaderSayingsCycle(val id: String) {
    /** Next saying each time Home comes back after the screen went off or another app was in front. */
    ON_UNLOCK("on_unlock"),
    HOURLY("hourly"),
    DAILY("daily"),

    /** Stays on the current saying until it is tapped. */
    MANUAL("manual");

    companion object {
        fun fromId(id: String?): HeaderSayingsCycle =
            entries.firstOrNull { it.id == id } ?: ON_UNLOCK
    }
}
