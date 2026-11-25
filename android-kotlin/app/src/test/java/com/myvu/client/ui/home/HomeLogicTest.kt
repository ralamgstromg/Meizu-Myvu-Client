package com.myvu.client.ui.home

import com.myvu.client.routines.RoutineFormat
import com.myvu.client.routines.RoutineStore
import com.myvu.client.routines.ScheduledRoutine
import com.myvu.client.search.SearchIndex.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeLogicTest {

    @Test fun greetingFollowsTheHour() {
        assertEquals("Buenos días", HomeRules.greeting(7))
        assertEquals("Buenas tardes", HomeRules.greeting(15))
        assertEquals("Buenas noches", HomeRules.greeting(2))
    }

    @Test fun deviceSummaryCoversConnectedAndEmptyStates() {
        assertEquals("🔗 MYVU · 80 % · Gafas listas", HomeRules.deviceSummary("MYVU", 80, true))
        assertEquals("🔗 Sony", HomeRules.deviceSummary("Sony", 900, false))
        assertEquals("🔗 Gafas conectadas", HomeRules.deviceSummary(null, null, true))
        assertTrue(HomeRules.deviceSummary(null, null, false).startsWith("Sin dispositivos"))
    }

    @Test fun libraryFiltersStartWithAllAndExcludeChatFromDefault() {
        val filters = HomeRules.libraryFilters()
        assertEquals("Todo", filters.first().first)
        assertFalse(Kind.CHAT in filters.first().second)
        assertEquals(Kind.values().size + 1, filters.size)
    }

    @Test fun unknownTabNameFallsBackToToday() {
        assertEquals(HomeTab.TODAY, HomeTab.fromName("???"))
        assertEquals(HomeTab.AGENT, HomeTab.fromName("AGENT"))
    }

    @Test fun scheduleDescriptionIsReadable() {
        assertEquals("7:00 a. m. · lunes a viernes", RoutineFormat.describeSchedule(ScheduledRoutine.templates().first()))
    }

    @Test fun routineWithoutDaysOrActionsIsInvalid() {
        val ok = ScheduledRoutine.templates().first()
        assertNull(RoutineFormat.validate(ok))
        assertNotNull(RoutineFormat.validate(ok.copy(days = emptySet())))
        assertNotNull(RoutineFormat.validate(ok.copy(actions = emptySet())))
    }

    @Test fun agentListsSavedRoutinesSortedByTime() {
        val app = RuntimeEnvironment.getApplication()
        val template = ScheduledRoutine.templates().first()
        RoutineStore.save(app, template.copy(id = "late", name = "Tarde", hour = 18))
        RoutineStore.save(app, template.copy(id = "early", name = "Mañana", hour = 6))
        val vm = AgentViewModel(app)
        assertEquals(listOf("Mañana", "Tarde"), vm.state.value.routines.map { it.name })
        vm.delete(vm.state.value.routines.first())
        assertEquals(listOf("Tarde"), vm.state.value.routines.map { it.name })
    }
}
