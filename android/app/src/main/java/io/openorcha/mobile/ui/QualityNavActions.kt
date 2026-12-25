package io.openorcha.mobile.ui

import io.openorcha.mobile.domain.QaNav
import io.openorcha.mobile.domain.QaScreen
import io.openorcha.mobile.domain.QaShown
import kotlinx.coroutines.flow.update

/** The route that draws [screen]; no screen means Home (the workspace). */
internal fun qaRoute(screen: QaScreen?): AppRoute = when (screen) {
    null -> AppRoute.Workspace
    QaScreen.Quality -> AppRoute.Quality
    is QaScreen.Run -> AppRoute.QaRun
    is QaScreen.Finding -> AppRoute.QaFinding
    is QaScreen.Draft -> AppRoute.QaDraft
    is QaScreen.Request -> AppRoute.QaRequest
    QaScreen.Unavailable -> AppRoute.QaUnavailable
}

/**
 * Quality navigation on [OrchaViewModel]: the stack of Quality screens above Home
 * (`OrchaUiState.qaStack`, rules in `QaNav`). The route always follows the top of the
 * stack, so system Back pops Finding, Run, Quality, Home. No data loads here: each
 * Quality screen loads its own data while it is on screen.
 */
internal interface QualityNavActions : OrchaViewModelAccess {
    /**
     * Shows [stack] (oldest first). An empty stack shows the task page the Quality screens
     * were opened from ([returnTaskId]), else Home.
     */
    fun qaShow(stack: List<QaScreen>, returnTaskId: String? = null) {
        val tasks = _uiState.value.snapshot?.tasks.orEmpty()
        when (val shown = QaNav.shown(stack, returnTaskId) { id -> tasks.any { it.id == id } }) {
            is QaShown.Screen ->
                _uiState.update { it.copy(qaStack = stack, qaReturnTaskId = returnTaskId, route = qaRoute(shown.screen), error = null) }
            is QaShown.Task -> {
                _uiState.update { it.copy(qaStack = emptyList(), qaReturnTaskId = null) }
                openTask(shown.taskId)
            }
            QaShown.Home -> {
                _uiState.update { it.copy(qaStack = emptyList(), qaReturnTaskId = null) }
                showWorkspace()
            }
        }
    }

    /** Opens [screen] on top of the Quality screens that show now. */
    fun qaOpen(screen: QaScreen) = qaShow(QaNav.open(_uiState.value.qaStack, screen), _uiState.value.qaReturnTaskId)

    /** System Back or the Back arrow: one Quality screen less; from the last one, the task page it came from, else Home. */
    fun qaBack() = qaShow(QaNav.back(_uiState.value.qaStack), _uiState.value.qaReturnTaskId)

    /**
     * Back from a task or an Orcha request that a Quality screen opened ("Came from", "Open the
     * request"): the Quality screen shows again. With no Quality screen under it, Home.
     */
    fun backFromDetail() {
        val s = _uiState.value
        val github = s.taskReturnRoute?.takeIf { s.route == AppRoute.TaskDetail }
        if (github != null) {
            cancelRunStream()
            _uiState.update {
                it.copy(route = github, taskReturnRoute = null, selectedTask = null, taskMessages = emptyList(), taskRuns = emptyList())
            }
            return
        }
        if (s.qaStack.isEmpty()) {
            showWorkspace()
            return
        }
        cancelRunStream()
        _uiState.update { it.copy(selectedTask = null, selectedRequest = null, taskMessages = emptyList(), taskRuns = emptyList()) }
        qaShow(s.qaStack, s.qaReturnTaskId)
    }
}
