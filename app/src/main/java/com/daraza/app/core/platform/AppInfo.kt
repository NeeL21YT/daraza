package com.daraza.app.core.platform

import com.daraza.app.BuildConfig

/** Static facts about this installed build, shown in Settings → About. */
data class AppInfo(
    val versionName: String,
    val versionCode: Int,
    val buildType: String,
) {
    companion object {
        fun current() = AppInfo(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            buildType = BuildConfig.BUILD_TYPE,
        )
    }
}
