package io.openorcha.mobile.ui

import com.google.mlkit.genai.common.GenAiException
import io.openorcha.mobile.data.PhoneModel
import io.openorcha.mobile.data.PhoneModelException
import io.openorcha.mobile.data.PhoneModelException.Why
import io.openorcha.mobile.data.forTheApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakePhoneModel(
    var status: PhoneModel.Status = PhoneModel.Status.Available,
    var steps: Flow<PhoneModel.Download> = flowOf(PhoneModel.Download.Done),
    var reply: (String) -> String = { "HEADLINE: Ada works on the price list." },
) : PhoneModel {
    val prompts = mutableListOf<String>()
    var downloads = 0
    override suspend fun status() = status
    override fun download() = steps.also { downloads++ }
    override suspend fun answer(prompt: (budget: Int) -> String): String {
        prompts += prompt(6000)
        return reply(prompts.last())
    }
}

/** When the phone is asked, how often, and what happens after each error. */
class PhoneAssistTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val digest = "AGENT Ada (Dev) status=working"

    @Test fun eachStatusOfThePhone() = runBlocking {
        PhoneModel.Status.entries.forEach { s ->
            val model = FakePhoneModel(s)
            val assist = PhoneAssist(model, scope).also { it.refresh() }
            assertEquals(s, assist.status)
            assertEquals(s == PhoneModel.Status.Available, assist.ready)
            assertEquals(s == PhoneModel.Status.Available, assist.workspace("p", digest).isSuccess)
            assertEquals(if (assist.ready) 1 else 0, model.prompts.size, "$s asks the model only when it is there")
            assertEquals(0, model.downloads, "$s: nothing starts a download by itself")
        }
    }

    @Test fun aPhoneThatCannotSayItsStatusHasNoModel() = runBlocking {
        val broken = object : PhoneModel by FakePhoneModel() { override suspend fun status(): PhoneModel.Status = error("no AICore") }
        val assist = PhoneAssist(broken, scope).also { it.refresh() }
        assertFalse(assist.ready)
    }

    @Test fun theSameTextIsAskedOneTime() = runBlocking {
        val model = FakePhoneModel()
        val lines = mutableListOf<String>()
        val assist = PhoneAssist(model, scope, onHeadline = { id, h, _ -> lines += "$id $h" }).also { it.refresh() }
        repeat(3) { assertEquals("Ada works on the price list.", assist.workspace("p", digest).getOrThrow().headline) }
        assertEquals(1, model.prompts.size)
        assertEquals("p Ada works on the price list.", lines.first())
        assist.workspace("p", "$digest · current task: Prices")
        assertEquals(2, model.prompts.size)
    }

    /** The phone keeps the last 40 answers: the oldest one goes first. */
    @Test fun onlyTheLastAnswersAreKept() = runBlocking {
        val model = FakePhoneModel()
        val assist = PhoneAssist(model, scope).also { it.refresh() }
        repeat(41) { assertTrue(assist.workspace("p", "$digest $it").isSuccess) }
        assist.workspace("p", "$digest 1")
        assertEquals(41, model.prompts.size, "still kept")
        assist.workspace("p", "$digest 0")
        assertEquals(42, model.prompts.size, "gone, so it is asked again")
    }

    @Test fun anAnswerThatCannotBeReadHidesTheCard() = runBlocking {
        val lines = mutableListOf<String>()
        val assist = PhoneAssist(FakePhoneModel(reply = { "Sorry." }), scope, onHeadline = { _, h, _ -> lines += h }).also { it.refresh() }
        assertTrue(assist.workspace("p", digest).isFailure)
        assertEquals(emptyList(), lines)
    }

    @Test fun noQuestionsAfterTheQuotaUntilThePhoneAllowsThem() = runBlocking {
        var time = 0L
        val model = FakePhoneModel(reply = { throw PhoneModelException(Why.Quota, retryMs = 5_000) })
        val assist = PhoneAssist(model, scope, now = { time }).also { it.refresh() }
        assertTrue(assist.workspace("p", digest).isFailure)
        assertFalse(assist.ready)
        assist.run("a log")
        assertEquals(1, model.prompts.size, "a paused model is not asked")
        time = 5_000
        assertTrue(assist.ready)
        model.reply = { throw PhoneModelException(Why.Quota) }
        assist.run("a log")
        time += 59 * 60_000L
        assertFalse(assist.ready, "one hour when the phone names no time")
        time += 60_000L
        assertTrue(assist.ready)
    }

    @Test fun thePhoneGetsOneQuestionAtATime() = runBlocking {
        var open = 0
        var most = 0
        val model = object : PhoneModel by FakePhoneModel() {
            override suspend fun answer(prompt: (budget: Int) -> String): String {
                most = maxOf(most, ++open)
                delay(20)
                open--
                return "DID: painted the wall\nOUTCOME: The run finished."
            }
        }
        val assist = PhoneAssist(model, scope).also { it.refresh() }
        val answers = listOf("log 1", "log 2", "log 3").map { async { assist.run(it) } }.awaitAll()
        assertTrue(answers.all { it.isSuccess })
        assertEquals(1, most)
    }

    @Test fun aSecondTapDoesNotStartASecondDownload() = runBlocking {
        val end = CompletableDeferred<Unit>()
        val model = FakePhoneModel(PhoneModel.Status.Downloadable, steps = flow { end.await(); emit(PhoneModel.Download.Done) })
        val assist = PhoneAssist(model, scope).also { it.refresh() }
        assist.load()
        assist.load()
        assertEquals(1, model.downloads)
        end.complete(Unit)
        assertNull(assist.loading)
    }

    @Test fun zeroFromTheLibraryMeansNoTime() {
        val quota = GenAiException("quota", null, GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED).forTheApp()
        assertEquals(Why.Quota, quota.why)
        assertNull(quota.retryMs, "the pause is then one hour")
        assertEquals(Why.Busy, GenAiException("busy", null, GenAiException.ErrorCode.BUSY).forTheApp().why)
        assertEquals(Why.Background, GenAiException("back", null, GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED).forTheApp().why)
    }

    @Test fun aBusyPhoneOrAnAppInTheBackgroundPausesNothing() = runBlocking {
        listOf(Why.Busy, Why.Background, Why.Other).forEach { why ->
            val model = FakePhoneModel(reply = { throw PhoneModelException(why) })
            val assist = PhoneAssist(model, scope).also { it.refresh() }
            assertEquals(why, (assist.run("a log").exceptionOrNull() as PhoneModelException).why)
            assertEquals(1, model.prompts.size, "$why: no second try by itself")
            assertTrue(assist.ready)
        }
    }

    @Test fun theDownloadStartsWithTheTapOnly() = runBlocking {
        val seen = mutableListOf<PhoneAssist.Loading?>()
        lateinit var assist: PhoneAssist
        val model = FakePhoneModel(PhoneModel.Status.Downloadable)
        model.steps = flow {
            emit(PhoneModel.Download.Running(0, 200)); seen += assist.loading
            emit(PhoneModel.Download.Running(50, 200)); seen += assist.loading
            model.status = PhoneModel.Status.Available
            emit(PhoneModel.Download.Done)
        }
        var saved = 0
        assist = PhoneAssist(model, scope, saveOfferHidden = { saved++ }).also { it.refresh() }
        assist.workspace("p", digest)
        assertEquals(0, model.downloads)
        assist.load()
        assertEquals(1, model.downloads)
        assertEquals(listOf<PhoneAssist.Loading?>(PhoneAssist.Loading.Running(0f), PhoneAssist.Loading.Running(0.25f)), seen)
        assertNull(assist.loading)
        assertTrue(assist.ready)
        assertEquals(1, saved, "the notice was read before the tap")
    }

    @Test fun aDownloadThatFailsSaysWhyAndCanStartAgain() = runBlocking {
        val model = FakePhoneModel(PhoneModel.Status.Downloadable, steps = flowOf(PhoneModel.Download.Failed(noSpace = true)))
        val assist = PhoneAssist(model, scope).also { it.refresh() }
        assist.load()
        assertEquals(PhoneAssist.Loading.Failed(PhoneAssist.NO_SPACE), assist.loading)
        model.steps = flow { error("no net") }
        assist.load()
        assertEquals(PhoneAssist.Loading.Failed(PhoneAssist.FAILED), assist.loading)
        assertEquals(2, model.downloads)
        assertFalse(assist.offerHidden, "a failure keeps the button on Home")
    }

    @Test fun notNowIsSaved() {
        var saved = 0
        val assist = PhoneAssist(FakePhoneModel(), scope, saveOfferHidden = { saved++ })
        assertFalse(assist.offerHidden)
        assist.hideOffer()
        assertTrue(assist.offerHidden)
        assertEquals(1, saved)
    }
}
