package io.openorcha.mobile.domain

/* Pure rules of the Quality section on the task page (unit-tested; board `task-qa`): what
   the section shows for each load state and the words of its rows. Same rules as iOS. */

import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.data.QaTaskDto

/** What the task page draws for Quality. */
sealed interface QaTaskSection {
    /** No section: a task without QA, an older Orcha without Quality, or an ended sign-in (the page says so). */
    data object Hidden : QaTaskSection

    /** The first load is out. */
    data object Skeleton : QaTaskSection

    /** "Couldn't load QA for this task." with Try again. */
    data object Failed : QaTaskSection

    /**
     * The rows: the latest QA request, else the latest run, and the drafts row when drafts
     * wait. [offline] = the laptop cannot be reached and these are the last loaded rows.
     */
    data class Rows(val request: QaRequestDto?, val run: QaSessionDto?, val draftCount: Int, val offline: Boolean) : QaTaskSection
}

object QaTaskRules {
    const val LOAD_ERROR = "Couldn't load QA for this task."

    fun section(res: QaResource<QaTaskDto>): QaTaskSection {
        // Only offline keeps the last loaded rows; any other failure wins over them.
        val shown = res.value.takeIf { res.error == null || res.isOffline }
        return when {
            shown != null -> if (!shown.hasQa) QaTaskSection.Hidden else rows(shown, res.isOffline)
            res.error == QaLoadError.NotFound || res.error == QaLoadError.SignIn -> QaTaskSection.Hidden
            res.error != null -> QaTaskSection.Failed
            else -> QaTaskSection.Skeleton
        }
    }

    private fun rows(qa: QaTaskDto, offline: Boolean): QaTaskSection {
        val request = latestRequest(qa.requests)
        val run = if (request == null) qa.sessions.maxByOrNull { it.startedAt ?: "" } else null
        val drafts = qa.scenarios.count { it.status == "draft" }
        // Findings or approved scenarios alone give no row: then there is no section.
        return if (request == null && run == null && drafts == 0) QaTaskSection.Hidden else QaTaskSection.Rows(request, run, drafts, offline)
    }

    /** The newest request of the task. */
    fun latestRequest(requests: List<QaRequestDto>): QaRequestDto? = requests.maxByOrNull { it.createdAt ?: "" }

    /** "Check scenarios · iOS · Round 1 of 2". */
    fun requestLine(r: QaRequestDto): String =
        listOfNotNull(QaStatus.requestKind(r.kind), QaStatus.platform(r.platform), QaStatus.round(r.round, r.maxRounds)).joinToString(" · ")

    /** "3 findings · 11 pass · 3 fail" from the request's result lines and the task's findings; empty when there is nothing. */
    fun resultLine(r: QaRequestDto, qa: QaTaskDto?): String {
        val findings = r.resultFindingCount ?: qa?.findings?.count { it.status != "dismissed" } ?: 0
        return listOfNotNull(
            findings.takeIf { it > 0 }?.let { QaStatus.count(it, "finding", "findings") },
            r.resultLineCount.takeIf { it > 0 }?.let { "${r.resultLinePassCount} pass" },
            r.resultLineFailCount.takeIf { it > 0 }?.let { "$it fail" },
        ).joinToString(" · ")
    }

    /** "1 drafted scenario" / "3 drafted scenarios". */
    fun draftsTitle(count: Int): String = QaStatus.count(count, "drafted scenario", "drafted scenarios")
}
