package com.example.sharetomemos.data

import android.content.Context

enum class MemosApiProfile(val label: String, val path: String) {
    AUTO("自动探测 (0.15 ~ 26.x)", ""),
    V26_PLUS("Memos 26.10+ (/api/memos)", "/api/memos"),
    V022_TO_031("Memos 0.22 ~ 0.31 (/api/v1/memos)", "/api/v1/memos"),
    V015_TO_021("Memos 0.15 ~ 0.21 (/api/v1/memo)", "/api/v1/memo")
}

class MemosPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("memos_share_prefs", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply()

    var accessToken: String
        get() = prefs.getString(KEY_ACCESS_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ACCESS_TOKEN, value.trim()).apply()

    var defaultVisibility: String
        get() = prefs.getString(KEY_VISIBILITY, "PRIVATE") ?: "PRIVATE"
        set(value) = prefs.edit().putString(KEY_VISIBILITY, value).apply()

    var defaultTags: String
        get() = prefs.getString(KEY_TAGS, "#X") ?: "#X"
        set(value) = prefs.edit().putString(KEY_TAGS, value.trim()).apply()

    var autoExpandXPost: Boolean
        get() = prefs.getBoolean(KEY_AUTO_EXPAND_X, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_EXPAND_X, value).apply()

    var autoUnrollXThread: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UNROLL_THREAD, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UNROLL_THREAD, value).apply()

    var autoTranslateXPost: Boolean
        get() = prefs.getBoolean(KEY_AUTO_TRANSLATE_X, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_TRANSLATE_X, value).apply()

    var autoAttachXImages: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ATTACH_IMAGES, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_ATTACH_IMAGES, value).apply()

    var inlineImagesInBody: Boolean
        get() = prefs.getBoolean(KEY_INLINE_IMAGES, true)
        set(value) = prefs.edit().putBoolean(KEY_INLINE_IMAGES, value).apply()

    var maxAttachImages: Int
        get() = prefs.getInt(KEY_MAX_ATTACH_IMAGES, 4).coerceIn(1, 30)
        set(value) = prefs.edit().putInt(KEY_MAX_ATTACH_IMAGES, value.coerceIn(1, 30)).apply()

    var cachedEndpoint: String
        get() = prefs.getString(KEY_CACHED_ENDPOINT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CACHED_ENDPOINT, value).apply()

    var apiProfile: MemosApiProfile
        get() {
            val name = prefs.getString(KEY_API_PROFILE, MemosApiProfile.AUTO.name)
            return MemosApiProfile.entries.firstOrNull { it.name == name } ?: MemosApiProfile.AUTO
        }
        set(value) {
            prefs.edit().putString(KEY_API_PROFILE, value.name).apply()
            if (value != MemosApiProfile.AUTO) {
                cachedEndpoint = value.path
            }
        }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_VISIBILITY = "visibility"
        private const val KEY_TAGS = "default_tags"
        private const val KEY_CACHED_ENDPOINT = "cached_endpoint"
        private const val KEY_API_PROFILE = "api_profile"
        private const val KEY_AUTO_EXPAND_X = "auto_expand_x_post"
        private const val KEY_AUTO_UNROLL_THREAD = "auto_unroll_x_thread"
        private const val KEY_AUTO_TRANSLATE_X = "auto_translate_x_post"
        private const val KEY_AUTO_ATTACH_IMAGES = "auto_attach_x_images"
        private const val KEY_INLINE_IMAGES = "inline_images_in_body"
        private const val KEY_MAX_ATTACH_IMAGES = "max_attach_images"
    }
}
