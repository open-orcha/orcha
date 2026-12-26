package io.openorcha.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import io.openorcha.mobile.data.PhoneModel
import io.openorcha.mobile.data.PhoneModelException
import io.openorcha.mobile.domain.PhoneBrief
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The summaries that the phone makes. Null = this app has none, and no card shows. */
val LocalPhoneAssist = staticCompositionLocalOf<PhoneAssist?> { null }

/**
 * One place asks the model on the phone, one question at a time. An answer stays for as long as the app
 * runs, so the same sheet does not ask two times. After an error nothing asks again by itself.
 */
class PhoneAssist(
    private val model: PhoneModel,
    private val scope: CoroutineScope,
    /** The headline of a project and the digest it was made from, for the Home Screen widget. */
    private val onHeadline: (projectId: String, headline: String, digest: String) -> Unit = { _, _, _ -> },
    offerHidden: Boolean = false,
    private val saveOfferHidden: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    sealed interface Loading {
        /** [part] is 0 to 1, or null while the size is not known. */
        data class Running(val part: Float?) : Loading
        data class Failed(val text: String) : Loading
    }

    var status by mutableStateOf(PhoneModel.Status.Unavailable)
        private set
    var loading by mutableStateOf<Loading?>(null)
        private set
    /** The person saw the notice on Home: "OK", "Not now", or the model was loaded from it. Settings still has it. */
    var offerHidden by mutableStateOf(offerHidden)
        private set
    private var pausedUntil by mutableStateOf(0L)

    private val turn = Mutex()
    private val answers = LinkedHashMap<String, Any>()
    private var download: Job? = null

    /** The model is on the phone and may answer now. */
    val ready: Boolean get() = status == PhoneModel.Status.Available && now() >= pausedUntil

    /** Asked each time the app comes to the front: a phone can get the model at any time. */
    suspend fun refresh() {
        status = guarded { model.status() } ?: PhoneModel.Status.Unavailable
    }

    fun hideOffer() {
        offerHidden = true
        if (loading is Loading.Failed) loading = null
        saveOfferHidden()
    }

    /** Only a tap of the person calls this: the model is a large download. */
    fun load() {
        if (download?.isActive == true) return
        loading = Loading.Running(null)
        download = scope.launch {
            var failed: Loading.Failed? = null
            var done = false
            model.download().catch { failed = Loading.Failed(FAILED) }.collect { d ->
                when (d) {
                    is PhoneModel.Download.Running ->
                        loading = Loading.Running(d.total?.let { (d.done.toFloat() / it).coerceIn(0f, 1f) })
                    is PhoneModel.Download.Failed -> failed = Loading.Failed(if (d.noSpace) NO_SPACE else FAILED)
                    PhoneModel.Download.Done -> done = true
                }
            }
            loading = failed ?: if (done) null else Loading.Failed(FAILED)
            if (loading == null) hideOffer()
            if (failed == null) refresh()
        }
    }

    suspend fun plan(text: String): Result<PhoneBrief.Plan> =
        ask({ PhoneBrief.planPrompt(text, it) }) { PhoneBrief.plan(it, text) }

    suspend fun workspace(projectId: String, digest: String): Result<PhoneBrief.Workspace> =
        ask({ PhoneBrief.workspacePrompt(digest, it) }) { PhoneBrief.workspace(it, digest) }
            .onSuccess { onHeadline(projectId, it.headline, digest) }

    suspend fun catchUp(before: String, after: String, gap: String): Result<PhoneBrief.CatchUp> =
        ask({ PhoneBrief.catchUpPrompt(before, after, gap, it).orEmpty() }) { PhoneBrief.catchUp(it) }

    suspend fun run(log: String): Result<PhoneBrief.Run> =
        ask({ PhoneBrief.runPrompt(log, it) }) { PhoneBrief.run(it) }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> ask(prompt: (Int) -> String, read: (String) -> T?): Result<T> {
        val key = prompt(Int.MAX_VALUE)
        if (key.isEmpty()) return Result.failure(PhoneModelException(PhoneModelException.Why.Other))
        return turn.withLock {
            answers[key]?.let { return Result.success(it as T) }
            if (!ready) return Result.failure(PhoneModelException(PhoneModelException.Why.Quota))
            try {
                val answer = read(model.answer(prompt)) ?: return Result.failure(PhoneModelException(PhoneModelException.Why.Other))
                if (answers.size >= KEPT) answers.remove(answers.keys.first())
                answers[key] = answer
                Result.success(answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val known = e as? PhoneModelException ?: PhoneModelException(PhoneModelException.Why.Other, cause = e)
                if (known.why == PhoneModelException.Why.Quota) pausedUntil = now() + (known.retryMs ?: HOUR_MS)
                Result.failure(known)
            }
        }
    }

    private inline fun <T> guarded(ask: () -> T): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        const val FAILED = "The download did not finish. Check Wi-Fi, then try again."
        const val NO_SPACE = "Not enough free space for the model. Free some space, then try again."
        private const val HOUR_MS = 60 * 60_000L
        private const val KEPT = 40
    }
}
