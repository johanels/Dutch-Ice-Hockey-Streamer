package com.example.dutch_ice_hockey_streamer.hockey

import org.junit.Assert.assertEquals
import org.junit.Test

class HockeyPreferenceTest {
    @Test fun registryRoundTripsThreeDivisions() {
        val preferences = (1..MAX_REGISTERED_HOCKEY_DIVISIONS).map(::preference)
        assertEquals(preferences, hockeyPreferencesFromJson(preferences.toRegistryJson()))
    }

    @Test fun legacySinglePreferenceMigratesInMemory() {
        val preference = preference(1)
        assertEquals(listOf(preference), hockeyPreferencesFromJson(preference.toJson()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMoreThanThreeDivisions() {
        (1..MAX_REGISTERED_HOCKEY_DIVISIONS + 1).map(::preference).toRegistryJson()
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicateDivisionCodes() {
        listOf(preference(1), preference(2).copy(division = preference(1).division))
            .toRegistryJson()
    }

    private fun preference(index: Int) = HockeyPreference(
        HockeyChoice("league-$index", "League $index"),
        HockeyChoice("season-$index", "Season $index"),
        HockeyChoice("division-$index", "Division $index")
    )
}
