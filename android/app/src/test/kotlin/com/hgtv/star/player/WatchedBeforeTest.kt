// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.player

import org.junit.Assert.assertEquals
import org.junit.Test

class WatchedBeforeTest {
    private val episodes = listOf("a", "b", "c", "d")

    @Test fun episodesBeforeTheResumePointAreWatched() = assertEquals(2, watchedBefore(episodes, "c", completed = false, seriesWatched = false))
    @Test fun aCompletedResumeEpisodeCountsAsWatched() = assertEquals(3, watchedBefore(episodes, "c", completed = true, seriesWatched = false))
    @Test fun aFinishedSeriesMarksEverything() = assertEquals(4, watchedBefore(episodes, null, completed = false, seriesWatched = true))
    @Test fun noProgressOrUnknownEpisodeMarksNothing() {
        assertEquals(0, watchedBefore(episodes, null, completed = false, seriesWatched = false))
        assertEquals(0, watchedBefore(episodes, "zz", completed = true, seriesWatched = false))
    }
}
