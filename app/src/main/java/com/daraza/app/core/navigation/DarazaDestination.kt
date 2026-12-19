package com.daraza.app.core.navigation

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.daraza.app.R

/** The four top-level destinations shown in the bottom navigation bar. */
sealed class DarazaDestination(
    val route: String,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
) {
    data object Home : DarazaDestination("home", R.string.nav_home, R.drawable.ic_nav_home)
    data object Analytics : DarazaDestination("analytics", R.string.nav_analytics, R.drawable.ic_nav_analytics)
    data object Ledger : DarazaDestination("ledger", R.string.nav_ledger, R.drawable.ic_nav_ledger)
    data object Assistant : DarazaDestination("assistant", R.string.nav_assistant, R.drawable.ic_nav_assistant)
    data object Settings : DarazaDestination("settings", R.string.nav_settings, R.drawable.ic_nav_settings)

    companion object {
        /** Display order of the bottom bar. */
        val topLevel: List<DarazaDestination> = listOf(Home, Analytics, Ledger, Assistant, Settings)

        val start: DarazaDestination = Home

        fun fromRoute(route: String?): DarazaDestination? = topLevel.firstOrNull { it.route == route }
    }
}
