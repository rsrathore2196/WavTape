package com.example

import com.example.ui.screens.upcomingHomeArtworkIndex
import com.example.ui.viewmodel.HomePageDemand
import com.example.ui.viewmodel.HomePageDemand.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomePageDemandTest {
    @Test fun nearTailStartsOnePageAndVisibleTailPromotesItOnlyOnce() {
        val demand = HomePageDemand()
        assertNull(demand.update(true, 9, 3, 100))
        assertEquals(Priority.PREFETCH, demand.update(true, 9, 2, 150)?.priority)
        assertNull(demand.update(true, 9, 1, 200))
        assertEquals(Priority.VISIBLE, demand.update(true, 9, 0, 240)?.priority)
        assertNull(demand.update(true, 9, 0, 240))
    }

    @Test fun appendedRowsRequireScrollProgressBeforeStartingAnotherRequest() {
        val demand = HomePageDemand()
        assertEquals(Priority.VISIBLE, demand.update(true, 3, 0, 100)?.priority)
        assertNull(demand.update(true, 4, 0, 100))
        assertEquals(HomePageDemand.Request(Priority.PREFETCH, afterAppend = true), demand.update(true, 4, 1, 120))
        assertEquals(Priority.VISIBLE, demand.update(true, 4, 0, 180)?.priority)
        assertNull(demand.update(false, 4, 0, 180))
        assertEquals(Priority.VISIBLE, demand.update(true, 4, 0, 180)?.priority)
    }

    @Test fun prefetchStaysInBoundsInEitherDirection() {
        assertEquals(5, upcomingHomeArtworkIndex(2, 4, backward = false, itemCount = 8))
        assertEquals(1, upcomingHomeArtworkIndex(2, 4, backward = true, itemCount = 8))
        assertNull(upcomingHomeArtworkIndex(0, 2, backward = true, itemCount = 8))
        assertNull(upcomingHomeArtworkIndex(3, 7, backward = false, itemCount = 8))
    }
}
