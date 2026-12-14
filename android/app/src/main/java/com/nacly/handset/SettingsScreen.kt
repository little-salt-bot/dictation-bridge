package com.nacly.handset

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SECTION_LABEL = Color(0xFF70A0AF)

/**
 * Settings screen. Sections and ordering follow the desktop dialog so the two
 * apps are recognisably the same program: Model, Output, Input, Replacements.
 */
@Composable
fun SettingsScreen(
    settings: Settings,
    onChange: (Settings) -> Unit,
    onClose: () -> Unit,
) {
    // This screen is Compose state, not a navigation destination, so a system back press
    // used to leave the app instead of closing the screen. Send it to onClose instead.
    BackHandler { onClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101418))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Outside the scrolling body: the only way back must not scroll out of reach.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp),
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = SECTION_LABEL)
            }
            Text("Settings", style = MaterialTheme.typography.headlineSmall, color = SECTION_LABEL)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {

            // ---- Model ----
            Section("Model") {
                PickerRow(
                    label = "Language",
                    hint = "Shapes the decoder prompt. Auto-detect is desktop-only.",
                    options = LANGUAGES.map { it.key to it.value },
                    selected = settings.language,
                    onSelect = { onChange(settings.copy(language = it)) },
                )
                PickerRow(
                    label = "Transcript style",
                    hint = "Clean drops fillers like \"uh\". Verbatim keeps them.",
                    options = listOf(
                        TRANSCRIPT_CLEAN to "Clean",
                        TRANSCRIPT_VERBATIM to "Verbatim",
                    ),
                    selected = settings.transcriptMode,
                    onSelect = { onChange(settings.copy(transcriptMode = it)) },
                )
                StepperRow(
                    label = "Inference threads",
                    hint = "Stand-in for the desktop device choice. Applies next engine load.",
                    value = settings.threads,
                    range = 1..8,
                    onChange = { onChange(settings.copy(threads = it)) },
                )
            }

            // ---- Output ----
            Section("Output") {
                PickerRow(
                    label = "Send transcript to",
                    hint = "Stand-in for the desktop injection method.",
                    options = listOf(
                        SEND_PAD to "Bluetooth pad",
                        SEND_CLIPBOARD to "Clipboard",
                        SEND_SHARE to "Share sheet",
                    ),
                    selected = settings.sendTarget,
                    onSelect = { onChange(settings.copy(sendTarget = it)) },
                )
                SwitchRow(
                    label = "Append trailing space",
                    hint = "Adds one space after the text so the next word does not run on.",
                    checked = settings.appendTrailingSpace,
                    onChange = { onChange(settings.copy(appendTrailingSpace = it)) },
                )
                SwitchRow(
                    label = "Press Enter after sending",
                    hint = "Types Enter after the text. Off: the text waits in the field " +
                        "until Enter is pressed on the computer.",
                    checked = settings.enterAfter,
                    onChange = { onChange(settings.copy(enterAfter = it)) },
                )
                SwitchRow(
                    label = "Send automatically after each dictation",
                    hint = "Off: the transcript waits, and a Send button appears under it.",
                    checked = settings.autoSend,
                    onChange = { onChange(settings.copy(autoSend = it)) },
                )
            }

            // ---- Input ----
            Section("Input") {
                PickerRow(
                    label = "Dictation button",
                    hint = "Hold ignores stray taps. Tap suits hands that cannot hold.",
                    options = listOf(
                        PTT_HOLD to "Hold to talk, release to send",
                        PTT_TOGGLE to "Tap to start, tap again to send",
                    ),
                    selected = settings.pttMode,
                    onSelect = { onChange(settings.copy(pttMode = it)) },
                )
            }

            // ---- Replacements ----
            Section("Replacements") {
                Text(
                    "Applied to the transcript before it is sent. \\n makes a new line. " +
                        "Regex rows match as patterns instead of literal text.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9AA5AD),
                )
                ReplacementsTable(
                    rules = settings.replacements,
                    onRuleChange = { index, updated ->
                        val list = settings.replacements.toMutableList()
                        list[index] = updated
                        onChange(settings.copy(replacements = list))
                    },
                    onDelete = { index ->
                        val list = settings.replacements.toMutableList()
                        list.removeAt(index)
                        onChange(settings.copy(replacements = list))
                    },
                )
                OutlinedButton(
                    onClick = {
                        onChange(
                            settings.copy(
                                replacements = settings.replacements + ReplacementRule(source = "", replacement = "")
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add rule")
                }
                TextButton(onClick = {
                    onChange(settings.copy(replacements = defaultReplacementRules()))
                }) { Text("Restore the three starter rules") }
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2A3238)))
            Text(
                "Not on the phone: model choice, CUDA/MPS device, global hotkeys, overlay " +
                    "opacity, microphone name, IPC port, and the chat-model cleanup pass.",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFA9B4BC),
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = SECTION_LABEL)
        content()
    }
}

@Composable
private fun PickerRow(
    label: String,
    hint: String? = null,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == selected }?.second ?: selected
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161C21)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { open = true },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                        Text(current, style = MaterialTheme.typography.bodySmall, color = SECTION_LABEL)
                    }
                    Text("change", style = MaterialTheme.typography.labelSmall, color = SECTION_LABEL)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    options.forEach { (value, text) ->
                        DropdownMenuItem(
                            text = { Text(text) },
                            onClick = {
                                onSelect(value)
                                open = false
                            },
                        )
                    }
                }
            }
            hint?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = Color(0xFFA9B4BC))
            }
        }
    }
}

@Composable
private fun SwitchRow(
    label: String,
    hint: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            hint?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = Color(0xFFA9B4BC))
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun StepperRow(
    label: String,
    hint: String? = null,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                hint ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFA9B4BC),
            )
        }
        OutlinedButton(onClick = { onChange((value - 1).coerceIn(range)) }) { Text("-") }
        Text("$value", fontFamily = FontFamily.Monospace)
        OutlinedButton(onClick = { onChange((value + 1).coerceIn(range)) }) { Text("+") }
    }
}

/** Width of every icon column; the two text columns share what is left. */
private val ICON_CELL = 36.dp

/**
 * Replacements as a table, matching the desktop dialog's columns.
 *
 * The desktop shows six columns because it has a mouse and a wide window. A phone has
 * neither, so the three flags (Case, Whole Word, Regex) sit behind one menu in their own
 * cell instead of taking three columns. Same fields, same order, same defaults.
 */
@Composable
private fun ReplacementsTable(
    rules: List<ReplacementRule>,
    onRuleChange: (Int, ReplacementRule) -> Unit,
    onDelete: (Int) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161C21)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF1D2429))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderCell("On", Modifier.width(ICON_CELL))
            HeaderCell("Spoken", Modifier.weight(1f))
            HeaderCell("Replace With", Modifier.weight(1f))
            HeaderCell("Flags", Modifier.width(ICON_CELL))
            Spacer(Modifier.width(ICON_CELL))
        }
        if (rules.isEmpty()) {
            Text(
                "No rules. Every transcript passes through unchanged.",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFAEB9C1),
                modifier = Modifier.padding(12.dp),
            )
        }
        rules.forEachIndexed { index, rule ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF232B31)))
            RuleRow(
                rule = rule,
                shaded = index % 2 == 1,
                onChange = { onRuleChange(index, it) },
                onDelete = { onDelete(index) },
            )
        }
    }
}

@Composable
private fun RuleRow(
    rule: ReplacementRule,
    shaded: Boolean,
    onChange: (ReplacementRule) -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (shaded) Color(0xFF1A2127) else Color.Transparent)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(ICON_CELL), contentAlignment = Alignment.Center) {
            TinyCheck(rule.enabled) { onChange(rule.copy(enabled = it)) }
        }
        TableCell(
            value = rule.source,
            placeholder = "spoken text",
            modifier = Modifier.weight(1f),
            onValueChange = { onChange(rule.copy(source = it)) },
        )
        Spacer(Modifier.width(4.dp))
        TableCell(
            value = rule.replacement,
            placeholder = "empty",
            modifier = Modifier.weight(1f),
            onValueChange = { onChange(rule.copy(replacement = it)) },
        )
        Box(Modifier.width(ICON_CELL), contentAlignment = Alignment.Center) {
            FlagsMenu(rule, onChange)
        }
        Box(Modifier.width(ICON_CELL), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Close,
                    "Delete rule",
                    tint = Color(0xFFAEB9C1),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun HeaderCell(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        color = Color(0xFF8C979F),
        maxLines = 1,
    )
}

/**
 * One editable cell.
 *
 * A plain BasicTextField with an underline, not an OutlinedTextField: the header row
 * already names the column, so a floating label would repeat it on every row and add
 * 56dp of height per cell.
 *
 * Newlines are shown as the two characters the hint tells people to type. The starter
 * rules store a real newline, and a real newline in a single-line cell draws as nothing,
 * so the cell would look empty. Only the display is escaped: typing is stored verbatim,
 * and the engine turns "\n" into a newline when the rule runs.
 */
@Composable
private fun TableCell(
    value: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    val style = TextStyle(color = Color(0xFFE6EDF3), fontSize = 12.sp)
    val shown = value.replace("\n", "\\n").replace("\t", "\\t")
    BasicTextField(
        value = shown,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(SECTION_LABEL),
        modifier = modifier.padding(vertical = 9.dp),
        decorationBox = { field ->
            Column {
                Box {
                    if (shown.isEmpty()) {
                        Text(placeholder, style = style, color = Color(0xFF4E5860), maxLines = 1)
                    }
                    field()
                }
                Spacer(Modifier.height(3.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2A3238)))
            }
        },
    )
}

@Composable
private fun TinyCheck(checked: Boolean, onChange: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .background(
                    if (checked) SECTION_LABEL.copy(alpha = 0.18f) else Color.Transparent,
                    RoundedCornerShape(4.dp),
                )
                .border(
                    1.dp,
                    if (checked) SECTION_LABEL else Color(0xFF49535B),
                    RoundedCornerShape(4.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(Icons.Filled.Check, null, tint = SECTION_LABEL, modifier = Modifier.size(13.dp))
        }
    }
}

/** The three rule flags. The icon brightens when a rule uses a non-default flag. */
@Composable
private fun FlagsMenu(rule: ReplacementRule, onChange: (ReplacementRule) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val nonDefault = rule.caseSensitive || rule.isRegex || !rule.wholeWord
    Box {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.MoreVert,
                "Match options",
                tint = if (nonDefault) SECTION_LABEL else Color(0xFF59636B),
                modifier = Modifier.size(17.dp),
            )
        }
        // Stays open so several flags can be set in one visit; tap outside to dismiss.
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            FlagItem("Match case", rule.caseSensitive) { onChange(rule.copy(caseSensitive = it)) }
            FlagItem("Whole word", rule.wholeWord) { onChange(rule.copy(wholeWord = it)) }
            FlagItem("Regex", rule.isRegex) { onChange(rule.copy(isRegex = it)) }
        }
    }
}

@Composable
private fun FlagItem(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodySmall) },
        onClick = { onChange(!checked) },
        leadingIcon = {
            if (checked) {
                Icon(Icons.Filled.Check, null, tint = SECTION_LABEL, modifier = Modifier.size(16.dp))
            } else {
                Spacer(Modifier.size(16.dp))
            }
        },
    )
}
