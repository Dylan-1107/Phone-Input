package app.phoneinput.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import app.phoneinput.android.focusActions
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.phoneinput.android.QuickAction
import app.phoneinput.android.QuickActionStore
import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.QuickChannel
import app.phoneinput.android.stream.StreamUiState
import app.phoneinput.generated.resources.*
import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.QuickKind
import app.phoneinput.protocol.QuickStatus
import app.phoneinput.secure.accepts
import app.phoneinput.ui.components.PmTile
import app.phoneinput.ui.components.SectionLabel
import app.phoneinput.ui.icons.PmIcons
import app.phoneinput.ui.theme.PmColors
import app.phoneinput.ui.theme.PmRadius
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private data class ActionIcon(val id: String, val image: ImageVector?, val label: StringResource)

private val icons = listOf(
    ActionIcon("copy", PmIcons.Copy, Res.string.common_copy),
    ActionIcon("paste", PmIcons.Paste, Res.string.common_paste),
    ActionIcon("switch", PmIcons.SwitchApp, Res.string.common_switch_app),
    ActionIcon("desktop", PmIcons.Monitor, Res.string.connection_desktop),
    ActionIcon("screenshot", PmIcons.Screenshot, Res.string.common_screenshot),
    ActionIcon("lock", PmIcons.Lock, Res.string.connection_lock_pc),
    ActionIcon("app", PmIcons.Grid, Res.string.quick_program),
    ActionIcon("key", PmIcons.Keyboard, Res.string.common_keyboard),
    ActionIcon("text", PmIcons.Pencil, Res.string.quick_text),
    ActionIcon("link", PmIcons.Link, Res.string.quick_web),
    ActionIcon("home", PmIcons.Home, Res.string.phone_home),
    ActionIcon("play", PmIcons.Play, Res.string.settings_play_pause),
    ActionIcon("speaker", PmIcons.Speaker, Res.string.common_speaker),
    ActionIcon("settings", PmIcons.Sliders, Res.string.common_settings),
    ActionIcon("mic", PmIcons.Mic, Res.string.common_microphone),
    ActionIcon("orca", PmIcons.Orca, Res.string.quick_program),
    ActionIcon("chrome", PmIcons.Chrome, Res.string.quick_program),
    ActionIcon("codex", PmIcons.Codex, Res.string.quick_program),
    ActionIcon("magpie", PmIcons.Magpie, Res.string.quick_program),
    ActionIcon("", null, Res.string.quick_initial),
)
private val shortcuts = listOf("Ctrl+C", "Ctrl+V", "Alt+Tab", "Win+D", "PrintScreen", "Win+L")

private val controlPresets = focusActions + listOf(
    "复制" to "Ctrl+C", "粘贴" to "Ctrl+V", "撤销" to "Ctrl+Z", "切换应用" to "Alt+Tab",
    "显示桌面" to "Win+D", "截图" to "PrintScreen", "锁屏" to "Win+L", "播放/暂停" to "PlayPause",
    "音量减" to "VolumeDown", "音量加" to "VolumeUp",
).map { (name, keys) -> QuickAction(name, "", QuickKind.Shortcut, keys) }

@Composable
internal fun ControlActions(store: QuickActionStore) {
    val actions by store.controlState.collectAsState()
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Packet.QuickReply?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEachIndexed { index, action ->
            key(index, action) {
                QuickTile(action, true, Modifier, { editing = index }, { failure = it }, true)
            }
        }
        Box {
            Box(Modifier.height(48.dp).clip(Capsule).background(ControlCard).drawBehind {
                val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                drawRoundRect(PmColors.TextMuted, cornerRadius = CornerRadius(size.height / 2), style = Stroke(2.dp.toPx(), pathEffect = dash))
            }.clickable(role = Role.Button) { menu = true }.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text("＋ 添加", color = PmColors.Text, fontSize = 14.sp)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = ControlDialog) {
                DropdownMenuItem(text = { Text("自定义") }, onClick = { menu = false; editing = actions.size })
                controlPresets.filterNot { item -> actions.any { it.kind == item.kind && it.argument == item.argument } }.forEach { item ->
                    DropdownMenuItem(text = { Text(item.name) }, onClick = { menu = false; store.saveControl(actions.size, item) })
                }
            }
        }
    }
    editing?.let { index ->
        val action = actions.getOrNull(index)
        ActionEditor(action ?: QuickAction("", "", QuickKind.Shortcut, ""), onDismiss = { editing = null },
            remove = if (action == null) null else ({ store.saveControl(index, null); editing = null })) {
            store.saveControl(index, it)
            editing = null
        }
    }
    failure?.let { reply ->
        val message = if (reply.status == QuickStatus.ProgramFailed) "未能切到应用窗口，请检查电脑上的安装位置" else reason(reply)
        LaunchedEffect(reply) {
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            failure = null
        }
    }
}

@Composable
internal fun QuickActionsBlock(store: QuickActionStore, stream: StreamUiState, modifier: Modifier, compact: Boolean = false) {
    val saved by store.state.collectAsState()
    val connected = stream.link == LinkState.Live || stream.link == LinkState.Standby
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var failure by remember { mutableStateOf<Packet.QuickReply?>(null) }
    val hint = if (stream.inputAccess == InputAccess.Allowed) Res.string.quick_long_press else Res.string.connection_asks_computer_first
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!compact) Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(Res.string.connection_quick_actions), Modifier.weight(1f).padding(start = 4.dp))
            Text(stringResource(hint), color = PmColors.TextMuted, fontSize = 12.sp, modifier = Modifier.widthIn(max = 164.dp))
        }
        val columns = if (compact) 6 else 3
        repeat(6 / columns) { row ->
            Row(if (compact) Modifier.horizontalScroll(rememberScrollState()) else Modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(columns) { column ->
                    val index = row * columns + column
                    val icon = icons[index]
                    val label = stringResource(icon.label)
                    val action = saved[index] ?: remember(label) { QuickAction(label, icon.id, QuickKind.Shortcut, shortcuts[index]) }
                    QuickTile(action, connected, if (compact) Modifier else Modifier.weight(1f), { editing = index }, { failure = it }, compact)
                    if (editing == index) ActionEditor(action, onDismiss = { editing = null }) {
                        store.save(index, it)
                        editing = null
                    }
                }
            }
        }
        failure?.let {
            Text(reason(it), color = PmColors.Danger, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
            LaunchedEffect(it) { delay(4_000); failure = null }
        }
    }
}

@Composable
private fun QuickTile(action: QuickAction, connected: Boolean, modifier: Modifier, edit: () -> Unit, feedback: (Packet.QuickReply?) -> Unit, compact: Boolean) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf<Boolean?>(null) }
    val tint = when (success) {
        true -> PmColors.Accent
        false -> PmColors.Danger
        null -> if (connected) PmColors.Iris else PmColors.TextFaint
    }
    val image = icons.firstOrNull { it.id == action.icon }?.image ?: when (action.name.lowercase()) {
        "orca" -> PmIcons.Orca
        "chrome" -> PmIcons.Chrome
        "codex" -> PmIcons.Codex
        "magpie" -> PmIcons.Magpie
        else -> null
    }
    val initial = remember(action.name) { initial(action.name) }
    val editLabel = stringResource(Res.string.quick_edit)
    val touch = Modifier.combinedClickable(
                enabled = connected && !pending, role = Role.Button, onLongClickLabel = editLabel, onLongClick = edit,
                onClick = {
                    if (!pending) {
                        pending = true
                        success = null
                        feedback(null)
                        scope.launch {
                            val result = QuickChannel.run(action.kind, action.argument)
                            val ok = result.status == QuickStatus.Ok
                            if (!ok) feedback(result)
                            success = ok
                            pending = false
                        }
                    }
                },
            )
    val background = when (success) { true -> PmColors.AccentBg; false -> PmColors.DangerBg; null -> PmColors.Surface }
    if (compact) {
        Row(modifier.heightIn(min = 48.dp).clip(Capsule).background(if (success == null) ControlCard else background.copy(alpha = .4f))
            .border(1.dp, ControlLine, Capsule).then(touch).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (pending) CircularProgressIndicator(Modifier.size(16.dp), color = tint, strokeWidth = 2.dp)
            else (when (success) { true -> PmIcons.Check; false -> PmIcons.Alert; null -> image })?.let {
                Icon(it, null, Modifier.size(16.dp), tint = tint)
            }
            Text(action.name, Modifier.widthIn(max = 128.dp), color = PmColors.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else PmTile(
        onClick = null, modifier = modifier.heightIn(min = 78.dp),
        background = background,
        border = if (success == null) PmColors.Border else tint,
        radius = 20.dp, padding = PaddingValues(0.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 78.dp).then(touch).padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            val symbol = when (success) { true -> PmIcons.Check; false -> PmIcons.Alert; null -> image }
            if (pending) CircularProgressIndicator(Modifier.size(20.dp), color = tint, strokeWidth = 2.dp)
            else if (symbol == null) Text(initial, color = tint, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
            else Icon(symbol, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            Text(action.name, color = if (connected) PmColors.Text else PmColors.TextMuted, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    LaunchedEffect(success) { if (success != null) { delay(800); success = null } }
}

private fun initial(name: String): String = name.trimStart().let { if (it.isEmpty()) "" else it.substring(0, it.offsetByCodePoints(0, 1)) }

@Composable
private fun reason(reply: Packet.QuickReply): String {
    val res = when (reply.status) {
        QuickStatus.Ok -> return ""
        QuickStatus.Waiting -> Res.string.quick_wait
        QuickStatus.Denied -> Res.string.quick_denied
        QuickStatus.Disconnected -> Res.string.settings_not_connected
        QuickStatus.Unavailable -> Res.string.connection_not_available
        QuickStatus.Unsupported -> Res.string.connection_needs_computer_update
        QuickStatus.Invalid -> Res.string.quick_invalid
        QuickStatus.ProgramFailed -> Res.string.quick_program_failed
        QuickStatus.CommandFailed -> Res.string.quick_command_failed
        QuickStatus.BrowserFailed -> Res.string.quick_browser_failed
        QuickStatus.InputFailed -> Res.string.quick_input_failed
        QuickStatus.SignatureFailed -> Res.string.quick_verify_failed
        QuickStatus.Timeout -> Res.string.quick_timeout
        QuickStatus.NoReply -> Res.string.quick_no_reply
        QuickStatus.Exit -> return stringResource(Res.string.quick_exit, reply.exitCode)
    }
    return stringResource(res)
}

private val QuickKind.title: StringResource get() = when (this) {
    QuickKind.Program, QuickKind.Focus -> Res.string.quick_program
    QuickKind.Command -> Res.string.quick_command
    QuickKind.Shortcut -> Res.string.quick_shortcut
    QuickKind.Text -> Res.string.quick_text
    QuickKind.Web -> Res.string.quick_web
}

@Composable
private fun ActionEditor(action: QuickAction, onDismiss: () -> Unit, remove: (() -> Unit)? = null, save: (QuickAction) -> Unit) {
    var name by rememberSaveable { mutableStateOf(action.name) }
    var icon by rememberSaveable { mutableStateOf(icons.find { it.id == action.icon }?.id.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(action.kind) }
    var value by rememberSaveable { mutableStateOf(action.argument) }
    var picking by remember { mutableStateOf(false) }
    val argument = if (kind == QuickKind.Text || kind == QuickKind.Command) value else value.trim()
    val valid = remember(kind, argument) { kind.accepts(argument) }
    val invalid = value.isNotEmpty() && !valid
    val control = remove != null || action.name.isEmpty()
    val fieldColor = if (control) ControlCard else PmColors.Surface2
    val label = when (kind) {
        QuickKind.Program, QuickKind.Focus -> Res.string.quick_path
        QuickKind.Command -> Res.string.quick_line
        QuickKind.Shortcut -> Res.string.quick_keys
        QuickKind.Text -> Res.string.quick_content
        QuickKind.Web -> Res.string.quick_url
    }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = if (control) ControlDialog else PmColors.Surface,
        title = { Text(if (action.name.isEmpty()) "添加快捷操作" else stringResource(Res.string.quick_edit), color = PmColors.Text) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(Res.string.quick_name)) },
                )
                Box {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(PmRadius.Key)).background(fieldColor)
                            .clickable(role = Role.Button) { picking = true }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(Res.string.quick_type), Modifier.weight(1f), color = PmColors.TextMuted)
                        Text(if (kind == QuickKind.Focus) value else stringResource(kind.title), color = PmColors.Text)
                        Icon(PmIcons.ChevronDown, null, Modifier.padding(start = 6.dp).size(18.dp), tint = PmColors.Iris)
                    }
                    DropdownMenu(expanded = picking, onDismissRequest = { picking = false }, containerColor = if (control) ControlDialog else PmColors.Surface2) {
                        if (control) QuickKind.focusApps.forEach { app ->
                            DropdownMenuItem(text = { Text(app) }, onClick = {
                                if (name.isBlank() || name == value) name = app
                                kind = QuickKind.Focus
                                value = app
                                picking = false
                            })
                        }
                        QuickKind.entries.filterNot { it == QuickKind.Focus }.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(stringResource(option.title)) },
                                onClick = {
                                    if (option != kind) { kind = option; value = "" }
                                    picking = false
                                },
                            )
                        }
                    }
                }
                if (kind != QuickKind.Focus) OutlinedTextField(
                    value, { value = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(label)) },
                    singleLine = kind != QuickKind.Text, maxLines = if (kind == QuickKind.Text) 5 else 1,
                    keyboardOptions = KeyboardOptions(keyboardType = if (kind == QuickKind.Web) KeyboardType.Uri else KeyboardType.Text),
                    isError = invalid,
                )
                when {
                    invalid && argument.encodeToByteArray().size > QuickKind.MAX_BYTES ->
                        Text(stringResource(Res.string.quick_too_long, QuickKind.MAX_BYTES), color = PmColors.Danger)
                    kind == QuickKind.Shortcut || kind == QuickKind.Web -> Text(
                        stringResource(if (kind == QuickKind.Shortcut) Res.string.quick_keys_hint else Res.string.quick_url_hint),
                        color = if (invalid) PmColors.Danger else PmColors.TextMuted,
                    )
                    invalid -> Text(stringResource(Res.string.quick_invalid), color = PmColors.Danger)
                }
                Text(stringResource(Res.string.quick_icon), color = PmColors.TextMuted)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = (maxWidth / 52.dp).toInt().coerceIn(1, 6)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        icons.chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                row.forEach { choice ->
                                    val selected = choice.id == icon
                                    val tint = if (selected) PmColors.IrisSoft else PmColors.TextBody
                                    Box(
                                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(PmRadius.Key))
                                            .background(if (selected) PmColors.IrisLine else fieldColor)
                                            .selectable(selected, role = Role.RadioButton) { icon = choice.id },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (choice.image != null) Icon(choice.image, stringResource(choice.label), Modifier.size(21.dp), tint = tint)
                                        else {
                                            val description = stringResource(choice.label)
                                            Text(initial(name).ifEmpty { description }, Modifier.semantics { contentDescription = description }, color = tint, maxLines = 1)
                                        }
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && valid, onClick = { save(QuickAction(name.trim(), icon, kind, argument)) }) {
                Text(stringResource(Res.string.connect_save))
            }
        },
        dismissButton = {
            Row {
                if (remove != null) TextButton(onClick = remove) { Text("删除", color = PmColors.Danger) }
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_cancel)) }
            }
        },
    )
}
