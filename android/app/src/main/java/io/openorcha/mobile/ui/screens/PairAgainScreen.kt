package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.PairProblem
import io.openorcha.mobile.ui.components.KeepInList
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.StateLayout
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

/** What happened, in the person's words. */
internal fun pairAgainReason(problem: PairProblem, project: String): String = when (problem) {
    PairProblem.NotAccepted -> "The computer does not accept this phone for $project any more. Somebody may have removed the phone there."
    PairProblem.OtherCertificate -> "A different computer answered for $project, or the computer has a new certificate. The app sent it nothing."
    PairProblem.NoKey -> "This phone has no key for $project any more. The app sent nothing."
}

/**
 * In place of a project that the app may not call now. The ways out are a new pairing, one more try
 * with the same known computer, or the other projects. There is no way to accept a different computer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PairAgainScreen(
    problem: PairProblem,
    projectName: String,
    onBack: () -> Unit,
    onScan: () -> Unit,
    onEnterCode: () -> Unit,
    onTryAgain: () -> Unit,
) {
    val p = Orcha.palette
    Scaffold(
        containerColor = p.bg,
        topBar = {
            Column {
                CenterAlignedTopAppBar(
                    title = { Text(projectName, style = ltype(LType.Headline), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = p.bg),
                    navigationIcon = { IconButton(onClick = onBack) { Icon(OrchaIcons.ArrowBack, "All projects", tint = p.text2) } },
                )
                LDivider()
            }
        },
    ) { padding ->
        StateLayout(
            title = "Pair this phone again",
            sub = pairAgainReason(problem, projectName),
            modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()),
            danger = true,
            glyph = { Icon(OrchaIcons.QrCodeScanner, null, tint = p.danger, modifier = Modifier.size(28.dp)) },
        ) {
            LCard {
                Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                    NumberedLine(1, "On the computer, open Settings → Devices and pairing → Pair phone.")
                    NumberedLine(2, "Scan the code that it shows, or enter it.")
                }
            }
            LButton("Scan the code", onScan, Modifier.fillMaxWidth(), icon = OrchaIcons.QrCodeScanner, kind = LButtonKind.Primary)
            LButton("Enter the code", onEnterCode, Modifier.fillMaxWidth(), kind = LButtonKind.Secondary)
            // Without a key there is nothing to try.
            if (problem != PairProblem.NoKey) LButton("Try again", onTryAgain, Modifier.fillMaxWidth(), icon = OrchaIcons.Refresh, kind = LButtonKind.Ghost)
        }
    }
}

/** The computer proved that it knows the code, but the project was paired with a different one before. */
@Composable
internal fun ComputerChangeDialog(projectName: String, onAnswer: (Boolean) -> Unit) {
    val p = Orcha.palette
    KeepInList()
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text("This replaces the computer for $projectName", style = ltype(LType.Headline)) },
        text = {
            Text(
                "This phone knows $projectName from a different computer, or the computer has a new certificate. Replace it only if you started this pairing on your own computer.",
                style = ltype(LType.Body),
            )
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) { Text("Replace", color = p.danger, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text("Cancel", color = p.text2) } },
        containerColor = p.raised,
    )
}
