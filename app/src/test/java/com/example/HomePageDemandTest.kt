package com.example

import com.example.ui.screens.upcomingHomeIndex
import com.example.ui.viewmodel.HomePageDemand
import com.example.ui.viewmodel.HomePageDemand.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomePageDemandTest {
    @Test fun nearTailStartsOnePageAndVisibleTailPromotesItOnlyOnce() {
        val demand = HomePageDemand()
        assertNull(demand.update(true, 9, 3))
        assertEquals(Priority.PREFETCH, demand.update(true, 9, 2))
        assertNull(demand.update(true, 9, 1))
        assertEquals(Priority.VISIBLE, demand.update(true, 9, 0))
        assertNull(demand.update(true, 9, 0))
    }

    @Test fun newPagesAndLayoutChangesDoNotStartAnotherLoadInTheSameGesture() {
        val demand = HomePageDemand()
        assertNull(demand.update(false, 3, 0))
        assertEquals(Priority.VISIBLE, demand.update(true, 3, 0))
        assertNull(demand.update(true, 4, 0))
        assertNull(demand.update(false, 4, 0))
        assertEquals(Priority.VISIBLE, demand.update(true, 4, 0))
    }

    @Test fun artworkPrefetchOnlyAdmitsTheImmediateNeighborInTheScrollDirection() {
        assertEquals(5, upcomingHomeIndex(2, 4, backward = false))
        assertEquals(1, upcomingHomeIndex(2, 4, backward = true))
        assertEquals(-1, upcomingHomeIndex(0, 2, backward = true))
    }
}
