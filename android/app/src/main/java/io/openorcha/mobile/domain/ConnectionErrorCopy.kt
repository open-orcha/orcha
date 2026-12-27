package io.openorcha.mobile.domain

/**
 * Pure error-classification/copy-selection for a failed connect/action, split out of
 * `OrchaViewModelSupport.kt` so it's directly unit-testable. iOS parity:
 * `AppModel.friendly(_:)`.
 *
 * Address-neutral by design: the app supports a local self-host address and a
 * deployed cloud/remote portal address equally, so the fallback copy names
 * neither Wi-Fi nor a laptop specifically.
 */
object ConnectionErrorCopy {

    /**
     * The reason of a failed connect, when the app knows it: a code or address it can't use, or a
     * reply it can't read. Null for every other failure: then Embodent didn't answer at the address,
     * and the connect screen shows its checklist.
     */
    fun knownReason(err: Throwable?): String? {
        // A data-shape mismatch (the phone reached Orcha but couldn't read part of the
        // reply) must NOT be dressed up as a "reach" failure — that sends the user
        // chasing their network (or, for a cloud address, nothing at all) for an
        // app-side problem.
        if (isDataShapeError(err)) {
            return "This app version couldn't read part of Embodent's reply. Your Embodent and network are fine — update the app to the latest version."
        }
        return (err as? IllegalArgumentException)?.message?.takeIf { it.isNotBlank() }
    }

    fun friendly(err: Throwable?): String {
        knownReason(err)?.let { return it }
        val message = err?.message.orEmpty()
        return when {
            message.contains("not_for_phones") -> "This is only possible on the computer."
            message.contains("other_person") -> "This phone acts only for the person it is paired with."
            message.contains("other_project") -> "This phone is paired with a different project."
            message.contains("403") -> "This action is not allowed for the paired human."
            message.contains("409") -> "Embodent rejected this action because the item changed. Refresh and try again."
            message.contains("422") -> "Embodent needs more information for this action."
            message.isNotBlank() && message.length < 140 -> message
            // Address-neutral, iOS `AppModel.friendly(_:)` parity: this fires for both a
            // local self-host address and a cloud/remote one, so it names neither Wi-Fi
            // nor a laptop specifically.
            else -> "Could not reach Embodent at this address. Check the address and that your Embodent is up."
        }
    }

    /**
     * True when the failure is a JSON deserialization / content-negotiation error — i.e.
     * the phone talked to Orcha but the reply didn't match the app's models. Walk the
     * cause chain because Ktor wraps the underlying kotlinx serialization error in a
     * convert exception.
     */
    private fun isDataShapeError(err: Throwable?): Boolean {
        var cause: Throwable? = err
        while (cause != null) {
            val name = cause::class.qualifiedName ?: cause::class.java.name
            if (name.contains("Serialization") || name.contains("JsonConvert") ||
                name.contains("JsonDecoding") || name.contains("ContentConvert")
            ) {
                return true
            }
            cause = cause.cause
        }
        return false
    }
}
