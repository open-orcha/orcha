package io.openorcha.mobile.data

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import io.openorcha.mobile.domain.PhoneBrief
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Why the model gave no answer. [retryMs]: when the phone lets this app ask again, null when it names no time. */
class PhoneModelException(val why: Why, val retryMs: Long? = null, cause: Throwable? = null) : Exception(why.name, cause) {
    enum class Why { Busy, Quota, Background, Other }
}

/** The language model on this phone. A text for it never leaves the phone. */
interface PhoneModel {
    enum class Status { Unavailable, Downloadable, Downloading, Available }

    sealed interface Download {
        /** [total] is null until the phone names the size. */
        data class Running(val done: Long, val total: Long?) : Download
        data object Done : Download
        data class Failed(val noSpace: Boolean) : Download
    }

    suspend fun status(): Status

    /** Loads the model onto the phone. Only a tap of the person starts it. */
    fun download(): Flow<Download>

    /** [prompt] makes the prompt for at most this many characters of text. Throws [PhoneModelException] when the model gives no answer. */
    suspend fun answer(prompt: (budget: Int) -> String): String
}

internal fun GenAiException.forTheApp(): PhoneModelException {
    val why = when (errorCode) {
        GenAiException.ErrorCode.BUSY -> PhoneModelException.Why.Busy
        GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> PhoneModelException.Why.Quota
        GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> PhoneModelException.Why.Background
        else -> PhoneModelException.Why.Other
    }
    // The library sends zero, not null, when the phone names no time.
    return PhoneModelException(why, retryDelay?.toMillis()?.takeIf { it > 0 }, this)
}

/** Gemini Nano through Google's ML Kit Prompt API. */
class GeminiNano : PhoneModel {
    private val model: GenerativeModel by lazy { Generation.getClient() }

    override suspend fun status(): PhoneModel.Status = when (model.checkStatus()) {
        FeatureStatus.AVAILABLE -> PhoneModel.Status.Available
        FeatureStatus.DOWNLOADABLE -> PhoneModel.Status.Downloadable
        FeatureStatus.DOWNLOADING -> PhoneModel.Status.Downloading
        else -> PhoneModel.Status.Unavailable
    }

    override fun download(): Flow<PhoneModel.Download> {
        var total: Long? = null
        return model.download().map { s ->
            when (s) {
                is DownloadStatus.DownloadStarted -> PhoneModel.Download.Running(0, s.bytesToDownload.takeIf { it > 0 }.also { total = it })
                is DownloadStatus.DownloadProgress -> PhoneModel.Download.Running(s.totalBytesDownloaded, total)
                is DownloadStatus.DownloadFailed -> PhoneModel.Download.Failed(s.e.errorCode == GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE)
                else -> PhoneModel.Download.Done
            }
        }
    }

    override suspend fun answer(prompt: (budget: Int) -> String): String = try {
        read(prompt)
    } catch (e: GenAiException) {
        throw e.forTheApp()
    }

    private suspend fun read(prompt: (budget: Int) -> String): String {
        val best = model.generateContent(fitting(prompt)).candidates.firstOrNull() ?: return ""
        // Cut at the output limit: the last line is not whole.
        return if (best.finishReason == Candidate.FinishReason.MAX_TOKENS) best.text.substringBeforeLast('\n', "") else best.text
    }

    private suspend fun fitting(prompt: (budget: Int) -> String): GenerateContentRequest {
        val room = model.getTokenLimit() - MAX_OUTPUT
        var budget = PhoneBrief.BUDGET
        while (true) {
            val r = request(prompt(budget))
            val used = model.countTokens(r).totalTokens
            if (used <= room || budget < 500) return r
            budget = minOf(budget * 3 / 4, (budget.toLong() * room / used).toInt())
        }
    }

    private fun request(text: String) = generateContentRequest(TextPart(text)) {
        temperature = 0.2f
        topK = 10
        candidateCount = 1
        maxOutputTokens = MAX_OUTPUT
    }

    private companion object { const val MAX_OUTPUT = 512 }
}
