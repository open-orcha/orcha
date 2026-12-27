package io.openorcha.mobile.ui.screens

/* Owns manual connection entry and connection-help presentation. */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.PairingOffer
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.OrchaField
import io.openorcha.mobile.ui.components.StateLayout
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/* =============================================================================
   Flow 03 — manual entry + the unreachable checklist state. Linear onboarding
   like iOS `ManualConnectSheet`: Embodent hero, Address · Sign in · Connected
   tracker, numbered steps, Linear fields and ONE primary Connect. Address-neutral
   wording: both a local self-host address and a cloud portal domain work.
   ============================================================================= */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualConnectScreen(
    state: OrchaUiState,
    onBack: () -> Unit,
    onScan: () -> Unit,
    onConnect: (String) -> Unit,
    // Device-token auth (cloud unification):
    onSignIn: () -> Unit = {},
    onConnectWithToken: (String, String) -> Unit = { _, _ -> },
    // The address and the one-time code that the computer shows:
    onPair: (String, String) -> Unit = { _, _ -> },
    // The can't-reach checklist:
    onRetry: () -> Unit = {},
    onDismissFailure: () -> Unit = {},
) {
    val p = Orcha.palette
    val given = remember { ConnectFields.of(state.connectDraft) }
    var address by remember { mutableStateOf(given.address) }
    var token by remember { mutableStateOf("") }
    var code by remember { mutableStateOf(given.code) } // never saved: it is for this screen only
    val keyboard = LocalSoftwareKeyboardController.current
    val codeField = remember { FocusRequester() }
    // The computer is known and only its new code is missing.
    val askForCode = remember {
        given.address.isNotBlank() && given.code.isEmpty() && state.connectError == null && state.connectFailure == null && !state.connectNeedsToken
    }

    fun connect() {
        if (state.connecting || address.isBlank()) return
        // The message comes under the button: the keyboard would cover it. The focus stays: without it the
        // Enter key of a hardware keyboard, when it comes up, presses the Back button.
        keyboard?.hide()
        // A scan that the person did not change stays a scan: it also holds the certificate of its computer.
        val what = given.scan?.takeIf { address == given.address && code == given.code }
        when {
            what != null && (code.isNotBlank() || token.isBlank()) -> onConnect(what)
            code.isNotBlank() -> onPair(address, code)
            token.isBlank() -> onConnect(address)
            else -> onConnectWithToken(what ?: address, token)
        }
    }

    Scaffold(
        containerColor = p.bg,
        topBar = {
            Column {
                CenterAlignedTopAppBar(
                    title = { Text("Add a server", style = ltype(LType.Headline), color = p.text) },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = p.bg),
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(OrchaIcons.ArrowBack, "Back", tint = p.text2) }
                    },
                    actions = {
                        IconButton(onClick = onScan) { Icon(OrchaIcons.QrCodeScanner, "Scan the pairing QR", tint = p.text2) }
                    },
                )
                LDivider()
            }
        },
    ) { padding ->
        if (state.connectNeedsToken) {
            // The perimeter bounced this address — GitHub sign-in is the primary way
            // through, pasting a token the collapsed fallback.
            DeviceSignInPanel(
                state = state,
                modifier = Modifier.padding(padding),
                onSignIn = onSignIn,
                onConnectWithToken = { pastedToken ->
                    val draft = state.connectDraft ?: address
                    onConnectWithToken(draft, pastedToken)
                },
            )
            return@Scaffold
        }
        state.connectFailure?.let { failure ->
            StateLayout(
                title = "Can't reach this Embodent",
                sub = "${failure.what ?: "${failure.address} didn't answer."} Your work is safe — the phone just can't see it right now.",
                // Large text makes this taller than the screen.
                modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()),
                danger = true,
                glyph = { Icon(OrchaIcons.WifiOff, null, tint = p.danger, modifier = Modifier.size(28.dp)) },
            ) {
                LCard {
                    failure.steps.forEachIndexed { at, step -> NumberedLine(at + 1, step) }
                    if (failure.steps.isEmpty()) {
                        NumberedLine(1, "Is the address right? A cloud portal needs no port. Does the computer show a code? Then enter the code too.")
                        NumberedLine(2, "Is the deployment up — or, self-hosting, is the computer awake with Embodent running and phone access on?")
                        NumberedLine(3, "On a local address: same Wi-Fi, and no firewall or VPN in the way?")
                    }
                }
                LButton(
                    if (state.connecting) "Connecting…" else "Try again",
                    onRetry,
                    modifier = Modifier.fillMaxWidth(),
                    icon = OrchaIcons.Refresh,
                    kind = LButtonKind.Primary,
                    enabled = !state.connecting,
                )
                LButton("Back", onDismissFailure, icon = OrchaIcons.ArrowBack, kind = LButtonKind.Ghost)
            }
            return@Scaffold
        }
        if (askForCode) LaunchedEffect(Unit) { codeField.requestFocus() }
        Column(
            // issue 2 regression guard: with adjustResize the window no longer pans, so
            // the address form must give way to the keyboard
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(LSpace.l),
            verticalArrangement = Arrangement.spacedBy(LSpace.l),
        ) {
            PairingHero()
            PairingStepper(PairingStep.Address)
            LCard(padding = LSpace.l) {
                Column(verticalArrangement = Arrangement.spacedBy(LSpace.l)) {
                    PairingStepCard(1, "Scan the QR", "On the computer, open Settings → Devices and pairing → Pair a phone. Scanning fills this in for you.")
                    PairingStepCard(2, "Or enter the address and the code", "Your computer shows both, like 192.168.1.20:9004 and ABCD-2345. For a cloud deployment enter only the portal domain, like embodent.yourteam.com.")
                    OrchaField(
                        address, { address = it },
                        label = "Address or QR payload",
                        placeholder = "embodent.yourteam.com",
                        minLines = 1, maxLines = 5,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { codeField.requestFocus() }),
                    )
                    OrchaField(
                        code, { code = it },
                        modifier = Modifier.focusRequester(codeField),
                        label = "Pairing code",
                        placeholder = "ABCD-2345",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { connect() }),
                    )
                    // A pairing with a code uses no token.
                    if (code.isBlank()) OrchaField(
                        token, { token = it },
                        label = "Access token (if required)",
                        masked = true,
                    )
                    Text(
                        "Cloud deployments sit behind a sign-in — connect and you'll get a Sign in with GitHub option, or paste the team access token your admin shared. Your own computer shows a pairing code instead.",
                        style = ltype(LType.Micro),
                        color = p.faint,
                    )
                    LButton(
                        if (state.connecting) "Connecting…" else "Connect",
                        { connect() },
                        modifier = Modifier.fillMaxWidth(),
                        icon = OrchaIcons.ArrowForward,
                        kind = LButtonKind.Primary,
                        enabled = !state.connecting && address.isNotBlank(),
                    )
                }
            }
            state.connectError?.let { ConnectError(it, state.connectAttempt) }
            SelfHostHelpCard()
        }
    }
}

/** Under the button, where it can be out of sight: the form scrolls to it, for each new try again. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConnectError(text: String, attempt: Int) {
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(text, attempt) { view.bringIntoView() }
    Banner(BannerKind.Danger, text, Modifier.bringIntoViewRequester(view).semantics { liveRegion = LiveRegionMode.Polite })
}

/** What the form shows of a typed address or of a scanned code: each part in its own field. */
internal class ConnectFields(val address: String, val code: String, /** The scanned text itself. */ val scan: String?) {
    companion object {
        fun of(draft: String?): ConnectFields {
            val text = draft.orEmpty().trim()
            if (!text.startsWith("{")) return ConnectFields(text, "", null)
            val offer = runCatching { PairingOffer.read(text, null) }.getOrNull()
            if (offer != null) return ConnectFields(offer.address.removePrefix("https://"), offer.code.chunked(4).joinToString("-"), text)
            val address = runCatching { Json.parseToJsonElement(text).jsonObject["baseUrl"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            return ConnectFields(address.orEmpty(), "", text)
        }
    }
}
