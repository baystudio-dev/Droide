package com.baystudio.droide.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.baystudio.droide.R
import com.baystudio.droide.core.AgentQuestionField
import com.baystudio.droide.core.AgentQuestionField.Type
import com.baystudio.droide.core.ExternalAgentQuestions
import com.baystudio.droide.core.PendingQuestion
import com.baystudio.droide.core.QuestionManager
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/** One open question as the panel shows it. A [message] means one form page from a CLI, otherwise one question per step. */
internal class AgentQuestionView(
    val key: String,
    val asker: String,
    val message: String?,
    val fields: List<AgentQuestionField>,
    val send: (JsonObject) -> Unit,
    val decline: () -> Unit = {},
    val cancel: () -> Unit = {},
) {
    val summary: String get() = message ?: fields.first().title

    companion object {
        fun of(question: PendingQuestion, manager: QuestionManager) = AgentQuestionView("droide:${question.id}",
            question.provenance.uiPrefix().ifBlank { "Droide" }, null, question.fields, { manager.reply(question.id, it) })

        fun of(question: ExternalAgentQuestions.Pending, name: String, questions: ExternalAgentQuestions) = AgentQuestionView(
            "${question.agentId}:${question.id}", name, question.message, question.fields,
            send = { questions.reply(question.id, ExternalAgentQuestions.Reply.Accept(it)) },
            decline = { questions.reply(question.id, ExternalAgentQuestions.Reply.Decline) },
            cancel = { questions.reply(question.id, ExternalAgentQuestions.Reply.Cancel) })
    }
}

/** What the user entered so far. It outlives the pane, so closing it or turning the phone loses nothing. */
internal class AgentQuestionPanelState(val fields: List<AgentQuestionField>, collapsed: Boolean) {
    var collapsed by mutableStateOf(collapsed)
    var step by mutableIntStateOf(0)
        private set
    val drafts = mutableStateListOf<AgentQuestionField.Draft>().apply { addAll(fields.map(AgentQuestionField::draft)) }
    val last: Boolean get() = step == fields.lastIndex
    /** A step with choices needs one of them or own words; leaving it open is what Skip is for. */
    val stepReady: Boolean get() = fields[step].let { it.valid(drafts[step]) && (it.type != Type.CHOICE || !it.blank(drafts[step])) }
    val formReady: Boolean get() = fields.indices.all { fields[it].valid(drafts[it]) }

    fun next() { if (!last) step++ }
    fun back() { if (step > 0) step-- }
    fun skip() { drafts[step] = AgentQuestionField.Draft() }
    fun content(): JsonObject = buildJsonObject { fields.forEachIndexed { index, field -> field.write(drafts[index], this) } }
}

private val CardShape = RoundedCornerShape(12.dp)
private val TitleStyle = TextStyle(fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)
private val BodyStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
private val OptionStyle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
private val SmallStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)

/** Takes the composer's place while open. Only the middle scrolls, so the buttons never leave the screen. */
@Composable
internal fun AgentQuestionPanel(
    question: AgentQuestionView,
    state: AgentQuestionPanelState,
    maxHeight: Dp,
    wide: Boolean,
    onTextFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val form = question.message != null
    val heading: @Composable () -> Unit = {
        if (form) Text(question.message.orEmpty(), style = TitleStyle, color = DroideColors.Text)
        else state.fields[state.step].let { field ->
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(field.title, style = TitleStyle, color = DroideColors.Text)
                if (field.description.isNotBlank()) Text(field.description, style = BodyStyle, color = DroideColors.Muted)
            }
        }
    }
    val answers: @Composable () -> Unit = {
        if (form) Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            state.fields.indices.forEach { key(it) { QuestionField(state, it, labelled = true, onTextFocus) } }
        } else key(state.step) { QuestionField(state, state.step, labelled = false, onTextFocus) }
    }
    val header: @Composable (Modifier) -> Unit = { QuestionHeader(question, state, form, it) }
    val footer: @Composable (Modifier) -> Unit = { QuestionFooter(question, state, form, it) }
    Surface(modifier.fillMaxWidth().heightIn(max = maxHeight), color = DroideColors.Surface, contentColor = DroideColors.Text,
        shape = if (wide) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        border = BorderStroke(1.dp, DroideColors.BorderStrong)) {
        if (wide) Row(Modifier.fillMaxWidth().height(maxHeight)) {
            Column(Modifier.weight(.42f).fillMaxHeight()) {
                header(Modifier)
                key(state.step) { Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) { heading() } }
                footer(Modifier)
            }
            VerticalDivider(color = DroideColors.Border)
            key(state.step) {
                Column(Modifier.weight(.58f).fillMaxHeight().background(DroideColors.Background).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp)) { answers() }
            }
        } else Column(Modifier.fillMaxWidth()) {
            header(Modifier)
            key(state.step) {
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    heading()
                    answers()
                }
            }
            HorizontalDivider(color = DroideColors.Border)
            footer(Modifier)
        }
    }
}

/** The folded panel: one row above a composer that stays usable. */
@Composable
internal fun AgentQuestionWaitingRow(question: AgentQuestionView, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Surface(onOpen, modifier.fillMaxWidth().heightIn(min = 52.dp), shape = CardShape, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = DroideColors.Text, border = BorderStroke(1.dp, DroideColors.Primary)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(uiString(R.string.ui_question_waiting, question.asker), style = BodyStyle, fontWeight = FontWeight.SemiBold)
                Text(question.summary.replace('\n', ' '), style = SmallStyle, color = DroideColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(stringResource(R.string.ui_question_answer), style = BodyStyle, fontWeight = FontWeight.SemiBold, color = DroideColors.Primary)
        }
    }
}

@Composable
private fun QuestionHeader(question: AgentQuestionView, state: AgentQuestionPanelState, form: Boolean, modifier: Modifier) {
    val line = uiString(if (form) R.string.ui_question_asks_cli else R.string.ui_question_asks, question.asker)
    val at = line.indexOf(question.asker)
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(buildAnnotatedString {
            append(line)
            if (at >= 0) addStyle(SpanStyle(if (form) DroideColors.Warning else DroideColors.Primary, fontWeight = FontWeight.SemiBold),
                at, at + question.asker.length)
        }, Modifier.weight(1f), style = SmallStyle, color = DroideColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!form && state.fields.size > 1) Text(uiString(R.string.ui_question_position, state.step + 1, state.fields.size),
            style = SmallStyle, color = DroideColors.Muted)
        IconButton({ state.collapsed = true }, Modifier.size(44.dp)) {
            Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.ui_question_collapse), Modifier.size(22.dp), tint = DroideColors.Muted)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionFooter(question: AgentQuestionView, state: AgentQuestionPanelState, form: Boolean, modifier: Modifier) {
    val padding = PaddingValues(horizontal = 14.dp)
    @Composable fun Plain(label: Int, color: Color, onClick: () -> Unit) = TextButton(onClick, Modifier.heightIn(min = 46.dp),
        shape = CardShape, contentPadding = padding, colors = ButtonDefaults.textButtonColors(contentColor = color)) { ButtonText(label) }
    fun advance() { if (state.last) question.send(state.content()) else state.next() }
    FlowRow(modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End), verticalArrangement = Arrangement.Center) {
        if (form) {
            Plain(R.string.ui_cancel, DroideColors.Muted, question.cancel)
            Plain(R.string.ui_decline, DroideColors.Error, question.decline)
        } else Plain(R.string.ui_question_skip, DroideColors.Muted) { state.skip(); advance() }
        Spacer(Modifier.weight(1f))
        if (!form && state.step > 0) OutlinedButton(state::back, Modifier.heightIn(min = 46.dp), shape = CardShape,
            border = BorderStroke(1.dp, DroideColors.BorderStrong), contentPadding = padding,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = DroideColors.Text)) { ButtonText(R.string.ui_back) }
        Spacer(Modifier.width(4.dp))
        Button({ if (form) question.send(state.content()) else advance() }, Modifier.heightIn(min = 46.dp), shape = CardShape,
            enabled = if (form) state.formReady else state.stepReady, contentPadding = PaddingValues(horizontal = 20.dp)) {
            ButtonText(if (form || state.last) R.string.agent_composer_send else R.string.ui_question_next)
        }
    }
}

@Composable
private fun ButtonText(label: Int) = Text(stringResource(label), style = OptionStyle, maxLines = 1, softWrap = false)

@Composable
private fun QuestionField(state: AgentQuestionPanelState, index: Int, labelled: Boolean, onTextFocus: (Boolean) -> Unit) {
    val field = state.fields[index]
    val draft = state.drafts[index]
    fun update(next: AgentQuestionField.Draft) { state.drafts[index] = next }
    val wrong = !field.valid(draft) && !field.blank(draft)
    if (field.type == Type.SWITCH) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(draft.on == true, role = Role.Switch) { update(draft.copy(on = it)) },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FieldLabel(field, Modifier.weight(1f), always = true)
            Switch(draft.on == true, onCheckedChange = null)
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (labelled) FieldLabel(field, Modifier.fillMaxWidth(), always = state.fields.size > 1)
        val hint = questionHint(field)
        if (field.type == Type.CHOICE) {
            hint?.let { Text(it, style = SmallStyle, color = if (wrong) DroideColors.Error else DroideColors.Muted) }
            val exclusive = !field.multiple
            for (option in field.options) OptionRow(option.label, option.description, option.value in draft.picks, exclusive) { update(field.pick(draft, option.value)) }
            var asked by remember { mutableStateOf(false) }
            if (field.ownKey != null) {
                OptionRow(stringResource(R.string.ui_question_own), "", draft.own, exclusive && !field.required) {
                    asked = !draft.own
                    update(field.toggleOwn(draft))
                }
                if (draft.own) AnswerInput(draft.text, stringResource(R.string.ui_question_your_answer), lines = 3, focus = asked, onFocus = onTextFocus) { update(draft.copy(text = it)) }
            }
        } else {
            val number = field.type == Type.NUMBER || field.type == Type.INTEGER
            val label = if (labelled) null else stringResource(if (field.required) R.string.ui_question_your_answer else R.string.ui_question_your_answer_optional)
            AnswerInput(draft.text, label, lines = if (number || field.format != null || field.secret) 1 else 3, wrong = wrong, secret = field.secret,
                keyboard = when {
                    field.secret -> KeyboardType.Password
                    field.type == Type.INTEGER && (field.minimum ?: -1.0) >= 0 -> KeyboardType.Number
                    number -> KeyboardType.Text
                    field.format == "email" -> KeyboardType.Email
                    field.format == "uri" -> KeyboardType.Uri
                    else -> KeyboardType.Text
                }, onFocus = onTextFocus) { update(draft.copy(text = it)) }
            hint?.let { Text(it, style = SmallStyle, color = if (wrong) DroideColors.Error else DroideColors.Muted) }
        }
    }
}

@Composable
private fun FieldLabel(field: AgentQuestionField, modifier: Modifier, always: Boolean) {
    val title = field.title.ifBlank { if (always) field.key.replace('_', ' ').replace('-', ' ') else "" }
    if (title.isBlank() && field.description.isBlank() && !field.required) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (title.isNotBlank()) Text(title, style = BodyStyle, fontWeight = FontWeight.Medium)
        if (field.description.isNotBlank()) Text(field.description, style = SmallStyle, color = DroideColors.Muted)
        if (field.required && field.type != Type.SWITCH) Text(stringResource(R.string.ui_question_required), style = SmallStyle, color = DroideColors.Muted)
    }
}

@Composable
private fun OptionRow(label: String, description: String, on: Boolean, exclusive: Boolean, onPick: () -> Unit) {
    val action = if (exclusive) Modifier.selectable(on, role = Role.RadioButton, onClick = onPick) else Modifier.toggleable(on, role = Role.Checkbox) { onPick() }
    Surface(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(CardShape).then(action), shape = CardShape,
        color = if (on) MaterialTheme.colorScheme.primaryContainer else DroideColors.Background, contentColor = DroideColors.Text,
        border = BorderStroke(1.dp, if (on) DroideColors.Primary else DroideColors.BorderStrong)) {
        Row(Modifier.padding(horizontal = 13.dp, vertical = 11.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = if (description.isBlank()) Alignment.CenterVertically else Alignment.Top) {
            val shape = if (exclusive) CircleShape else RoundedCornerShape(6.dp)
            Surface(Modifier.padding(top = 1.dp).size(20.dp), shape = shape, color = if (on) DroideColors.Primary else Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onPrimary, border = BorderStroke(2.dp, if (on) DroideColors.Primary else DroideColors.Muted)) {
                if (on) Icon(Icons.Default.Check, null, Modifier.padding(3.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = OptionStyle)
                if (description.isNotBlank()) Text(description, style = SmallStyle, color = DroideColors.Muted)
            }
        }
    }
}

@Composable
private fun AnswerInput(value: String, label: String?, lines: Int, wrong: Boolean = false, secret: Boolean = false,
                        keyboard: KeyboardType = KeyboardType.Text, focus: Boolean = false, onFocus: (Boolean) -> Unit, onChange: (String) -> Unit) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val report by rememberUpdatedState(onFocus)
    if (focus) LaunchedEffect(Unit) { requester.requestFocus() }
    DisposableEffect(Unit) { onDispose { if (focused) report(false) } }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) Text(label, style = SmallStyle, color = DroideColors.Muted)
        OutlinedTextField(value, { onChange(it.take(MAX_ANSWER_CHARS)) }, Modifier.fillMaxWidth().focusRequester(requester).onFocusChanged {
            if (it.isFocused != focused) { focused = it.isFocused; report(it.isFocused) }
        }, placeholder = { Text(stringResource(R.string.ui_question_write_here), style = OptionStyle, fontWeight = FontWeight.Normal) },
            textStyle = OptionStyle.copy(fontWeight = FontWeight.Normal), shape = CardShape, isError = wrong, singleLine = lines == 1,
            minLines = lines, maxLines = if (lines == 1) 1 else 8, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = DroideColors.BorderStrong,
                focusedContainerColor = DroideColors.Background, unfocusedContainerColor = DroideColors.Background, errorContainerColor = DroideColors.Background))
    }
}

/** The limits an agent set, in words. The same line turns red when the answer does not meet them. */
@Composable
private fun questionHint(field: AgentQuestionField): String? {
    fun plain(value: Double?) = value?.toBigDecimal()?.stripTrailingZeros()?.toPlainString()
    val low = plain(field.minimum) ?: field.minSize?.takeIf { it > 0 }?.toString()
    val high = plain(field.maximum) ?: field.maxSize?.toString()
    val ids = when (field.type) {
        Type.NUMBER, Type.INTEGER -> intArrayOf(R.string.ui_question_number_between, R.string.ui_question_number_min, R.string.ui_question_number_max)
        Type.CHOICE -> if (!field.multiple) return null
            else intArrayOf(R.string.ui_question_pick_between, R.string.ui_question_pick_min, R.string.ui_question_pick_max)
        else -> intArrayOf(R.string.ui_question_text_between, R.string.ui_question_text_min, R.string.ui_question_text_max)
    }
    return when {
        low != null && high != null -> uiString(ids[0], low, high)
        low != null -> uiString(ids[1], low)
        high != null -> uiString(ids[2], high)
        field.type == Type.CHOICE -> stringResource(R.string.ui_question_pick_many)
        field.type == Type.INTEGER -> stringResource(R.string.ui_question_integer)
        field.type == Type.NUMBER -> stringResource(R.string.ui_question_number)
        field.format == "email" -> stringResource(R.string.ui_question_email)
        field.format == "uri" -> stringResource(R.string.ui_question_uri)
        field.format == "date" -> stringResource(R.string.ui_question_date)
        field.format == "date-time" -> stringResource(R.string.ui_question_date_time)
        field.pattern != null -> uiString(R.string.ui_question_pattern, field.pattern)
        else -> null
    }
}

private const val MAX_ANSWER_CHARS = 20_000
