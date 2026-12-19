package com.daraza.app.core

import com.daraza.app.core.navigation.DarazaDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DarazaDestinationTest {

    @Test fun routesAreDefinedAsExpected() {
        assertEquals("home", DarazaDestination.Home.route)
        assertEquals("ledger", DarazaDestination.Ledger.route)
        assertEquals("assistant", DarazaDestination.Assistant.route)
        assertEquals("settings", DarazaDestination.Settings.route)
    }

    @Test fun bottomBarHasFiveDestinationsInOrder() {
        assertEquals(
            listOf(
                DarazaDestination.Home,
                DarazaDestination.Analytics,
                DarazaDestination.Ledger,
                DarazaDestination.Assistant,
                DarazaDestination.Settings,
            ),
            DarazaDestination.topLevel,
        )
    }

    @Test fun routesAreUniqueAndNonBlank() {
        val routes = DarazaDestination.topLevel.map { it.route }
        assertEquals(routes.size, routes.toSet().size)
        assert(routes.all { it.isNotBlank() })
    }

    @Test fun startDestinationIsHome() = assertSame(DarazaDestination.Home, DarazaDestination.start)

    @Test fun routeLookupResolvesEveryDestination() {
        DarazaDestination.topLevel.forEach { destination ->
            assertSame(destination, DarazaDestination.fromRoute(destination.route))
        }
    }

    @Test fun unknownRoutesResolveToNull() {
        assertNull(DarazaDestination.fromRoute(null))
        assertNull(DarazaDestination.fromRoute("loans/42"))
    }
}
