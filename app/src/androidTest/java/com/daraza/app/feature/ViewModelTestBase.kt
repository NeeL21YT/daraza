package com.daraza.app.feature

import com.daraza.app.data.LendingTestBase
import com.daraza.app.data.repository.RoomPortfolioRepository
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before

/** Runs ViewModels against real Room repositories. viewModelScope uses an unconfined test Main dispatcher. */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ViewModelTestBase : LendingTestBase() {
    protected val portfolio get() = RoomPortfolioRepository(db)
    protected val todayFlow get() = flowOf(today)

    @Before override fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        super.setUp()
    }

    private val created = mutableListOf<ViewModel>()

    /**
     * Production screens collect `uiState` (that is what starts a WhileSubscribed flow). Tests do the same: the first time a state
     * flow is awaited, a collector is attached and stays attached until tearDown.
     */
    private val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val collecting = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())

    /** Registers a ViewModel so its coroutines are cancelled BEFORE the database closes (a live Room collector on a closed DB crashes the process). */
    protected fun <T : ViewModel> track(viewModel: T): T = viewModel.also { created += it }

    @After override fun tearDown() {
        runBlocking {
            collectorScope.coroutineContext[Job]?.cancelAndJoin()
            created.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        }
        created.clear()
        super.tearDown()
        Dispatchers.resetMain()
    }

    /** Waits (up to 5 s) for the ViewModel state to satisfy [condition], then returns it. */
    protected fun <T> StateFlow<T>.awaitState(condition: (T) -> Boolean): T = runBlocking {
        val flow = this@awaitState
        if (collecting.add(flow)) collectorScope.launch { flow.collect { } }
        withTimeout(5_000) { while (!condition(value)) delay(10) }
        value
    }
}
