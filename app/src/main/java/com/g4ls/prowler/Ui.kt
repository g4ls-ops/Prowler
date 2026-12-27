package com.g4ls.prowler

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ---------- palette: Tracer's obsidian black and neutral lines with a red tint; amber for trouble, so red can mean movement ---------- */
val Bg = Color(0xFF000000)
val Surface1 = Color(0xFF100B0C)
val Surface2 = Color(0xFF1C1416)
val SheetBg = Color(0xFF160F11)
val NavBg = Color(0xF50E090A)
val ToastBg = Color(0xF22C1A1D)
val FieldBg = Color(0xFF0A0708)
val Line = Color(0x14FFFFFF)
val Line2 = Color(0x1FFFFFFF)
val Text1 = Color(0xFFF3EDEE)
val Text2 = Color(0xFFA7989B)
val Text3 = Color(0xFF7B6C6F)
val IconTint = Color(0xFFC5B8BA)
val Accent = Color(0xFFFF3347)
val AccentText = Color(0xFFFF7A86)
val OnAccent = Color(0xFFFFFFFF)
val Amber = Color(0xFFFFB020)
val Danger = Color(0xFFFFC863)
val PrimaryBrush = Brush.verticalGradient(listOf(Color(0xFFF23A4C), Color(0xFFCC1F33)))

/** What the user picked under Settings › Appearance. */
object Look {
    var lang by mutableStateOf("")
    var cardT by mutableIntStateOf(15)
    var rest by mutableStateOf(Rest.LYING)
    fun load(store: Store) {
        lang = store.lang
        cardT = store.cardT
        rest = Rest.of(store.rest)
        I18n.isId = { when (lang) { "id" -> true; "en" -> false; else -> I18n.phone } }
    }
}

/* ---------- type: Outfit for the interface, Geist Mono for numbers ---------- */
val Sans = FontFamily(
    Font(R.font.outfit_regular, FontWeight.Normal), Font(R.font.outfit_regular, FontWeight.Medium),
    Font(R.font.outfit_bold, FontWeight.SemiBold), Font(R.font.outfit_bold, FontWeight.Bold)
)
val Mono = FontFamily(
    Font(R.font.geist_mono_regular, FontWeight.Normal), Font(R.font.geist_mono_regular, FontWeight.Medium),
    Font(R.font.geist_mono_bold, FontWeight.SemiBold), Font(R.font.geist_mono_bold, FontWeight.Bold)
)
val Pixel = FontFamily(Font(R.font.silkscreen_regular, FontWeight.Normal))
val Signature = FontFamily(Font(R.font.nothing_you_could_do, FontWeight.Normal))
val Base = TextStyle(fontFamily = Sans, letterSpacing = 0.sp, color = Text1)
val Num = TextStyle(fontFamily = Mono, fontFeatureSettings = "tnum", letterSpacing = (-0.2).sp)

val LocalCardAlpha = compositionLocalOf { 0.85f }
val LocalAnimations = compositionLocalOf { true }

/* ---------- building blocks ---------- */

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    borderColor: Color = Line,
    glow: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(Surface1.copy(alpha = LocalCardAlpha.current)).border(0.5.dp, borderColor, shape)
            .then(if (glow != null) Modifier.drawBehind {
                drawRect(Brush.radialGradient(listOf(glow.copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.06f), radius = (size.maxDimension * 0.8f).coerceAtLeast(1f)))
            } else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(padding),
        content = content
    )
}

@Composable
fun Section(text: String, trailing: String? = null, onTrailing: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 24.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t(text).uppercase(), color = Text2, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = if (onTrailing != null) AccentText else Text3, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(RoundedCornerShape(6.dp)).then(if (onTrailing != null) Modifier.clickable(onClick = onTrailing) else Modifier).padding(horizontal = 4.dp, vertical = 2.dp))
    }
}

/** State of something, in a word. */
enum class Tone { GOOD, REVIEW, INFO, MUTED }

@Composable
fun Pill(text: String, tone: Tone) {
    val shape = RoundedCornerShape(50)
    val (bg, fg, border) = when (tone) {
        Tone.GOOD -> Triple(Accent.copy(alpha = 0.15f), AccentText, Color.Transparent)
        Tone.REVIEW -> Triple(Amber.copy(alpha = 0.08f), Danger, Amber.copy(alpha = 0.55f))
        Tone.INFO -> Triple(Color.White.copy(alpha = 0.07f), Text2, Color.Transparent)
        Tone.MUTED -> Triple(Color.Transparent, Text3, Line2)
    }
    Row(Modifier.clip(shape).background(bg).border(1.dp, border, shape).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (tone != Tone.MUTED) { Box(Modifier.size(6.dp).clip(CircleShape).background(fg)); Spacer(Modifier.width(5.dp)) }
        Text(t(text), color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** An empty list says so in a card, with what to do next. */
@Composable
fun Empty(icon: ImageVector, title: String, sub: String) {
    Spacer(Modifier.height(10.dp))
    Panel(padding = 0.dp) { RowItem(icon, title, sub) }
}

/** A round icon button inside a text field. */
@Composable
fun FieldIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = t(label), tint = Text2, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun IconChip(icon: ImageVector, size: Dp = 32.dp, tint: Color = IconTint) {
    val shape = RoundedCornerShape(9.dp)
    Box(Modifier.size(size).clip(shape).border(1.dp, Line2, shape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.52f))
    }
}

@Composable
fun RoundIcon(icon: ImageVector, label: String, tint: Color = Text2, size: Dp = 36.dp, onClick: () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).border(1.dp, Line2, CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/** onClick stays last: a trailing { } must always mean "when tapped". As the trailing slot it would run while drawing. */
@Composable
fun RowItem(
    icon: ImageVector?, title: String, sub: String? = null, monoTitle: Boolean = false, tint: Color = IconTint,
    titleColor: Color = Text1, chevron: Boolean = false, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) { IconChip(icon, 36.dp, tint); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Text(t(title), color = titleColor, fontSize = if (monoTitle) 14.5.sp else 16.sp, fontWeight = if (monoTitle) FontWeight.Normal else FontWeight.Medium,
                style = if (monoTitle) Num else Base, maxLines = if (monoTitle) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrBlank()) { Spacer(Modifier.height(1.dp)); Text(t(sub), color = Text2, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 17.sp) }
        }
        if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
        if (chevron) Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Text3, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun Hairline(inset: Dp = 64.dp) {
    Box(Modifier.padding(start = inset).fillMaxWidth().height(0.5.dp).background(Line))
}

@Composable
fun SettingSwitch(icon: ImageVector, title: String, sub: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconChip(icon, 36.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(t(title), color = if (enabled) Text1 else Text3, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (!sub.isNullOrBlank()) { Spacer(Modifier.height(1.dp)); Text(t(sub), color = Text2, fontSize = 13.sp, lineHeight = 17.sp) }
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = OnAccent, checkedTrackColor = Accent, checkedBorderColor = Accent,
                uncheckedThumbColor = Text2, uncheckedTrackColor = Surface2, uncheckedBorderColor = Line2
            )
        )
    }
}

@Composable
fun ToggleChip(label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val pill = RoundedCornerShape(50)
    Row(
        modifier.clip(pill).background(if (on) Accent.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.04f))
            .border(0.5.dp, if (on) Accent.copy(alpha = 0.55f) else Line2, pill)
            .clickable(onClick = onClick).padding(horizontal = 11.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (on) { Icon(Icons.Rounded.Check, contentDescription = null, tint = AccentText, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(4.dp)) }
        Text(t(label), color = if (on) AccentText else Text2, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun SmallAction(label: String, danger: Boolean = false, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    val pill = RoundedCornerShape(50)
    val c = when { !enabled -> Text3; danger -> Danger; else -> AccentText }
    Row(
        Modifier.clip(pill).border(1.dp, c.copy(alpha = 0.5f), pill).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) { Icon(icon, contentDescription = null, tint = c, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(5.dp)) }
        Text(t(label), color = c, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun PrimaryButton(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, loading: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val pill = RoundedCornerShape(50)
    Box(
        modifier.clip(pill).background(if (enabled) PrimaryBrush else SolidColor(Surface2))
            .clickable(enabled = enabled && !loading, onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (loading) { CircularProgressIndicator(Modifier.size(14.dp), color = OnAccent, strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
            else if (icon != null) { Icon(icon, contentDescription = null, tint = if (enabled) OnAccent else Text3, modifier = Modifier.size(17.dp)); Spacer(Modifier.width(6.dp)) }
            Text(t(label), color = if (enabled) OnAccent else Text3, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
    mono: Boolean = true, singleLine: Boolean = true, keyboard: KeyboardType = KeyboardType.Uri,
    ime: ImeAction = ImeAction.Done, password: Boolean = false, onAction: () -> Unit = {}, trailing: (@Composable () -> Unit)? = null
) {
    val shape = RoundedCornerShape(12.dp)
    val style = (if (mono) Num else Base).copy(color = Text1, fontSize = if (mono) 14.sp else 15.sp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(FieldBg).border(0.5.dp, Line2, shape)
            .padding(start = 12.dp, end = if (trailing != null) 4.dp else 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top
    ) {
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = singleLine, textStyle = style,
            cursorBrush = SolidColor(Accent),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, keyboardType = if (password) KeyboardType.Password else keyboard, imeAction = ime),
            keyboardActions = KeyboardActions(onDone = { onAction() }, onSearch = { onAction() }, onGo = { onAction() }),
            modifier = Modifier.weight(1f).padding(vertical = 9.dp),
            decorationBox = { inner -> Box { if (value.isEmpty()) Text(placeholder, style = style.copy(color = Text3)); inner() } }
        )
        if (trailing != null) trailing()
    }
}

@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(t(text), color = Text3, fontSize = 12.sp, lineHeight = 16.sp, modifier = modifier.padding(start = 4.dp, top = 8.dp, end = 4.dp))
}

@Composable
fun Tile(label: String, value: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.clip(shape).background(Surface1.copy(alpha = LocalCardAlpha.current)).border(0.5.dp, Line, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(11.dp)
    ) {
        Text(label, color = Text2, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(value, color = Text1, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, style = Num, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Top-level tab page: large title, then content. */
@Composable
fun TabPage(title: String?, action: (@Composable () -> Unit)? = null, content: LazyListScope.() -> Unit) {
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp)) {
        if (title != null) item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 14.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Text1, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, modifier = Modifier.weight(1f))
                action?.invoke()
            }
        }
        content()
    }
}

/** A pushed screen with a back button. */
@Composable
fun SubPage(title: String, onBack: () -> Unit, sub: String? = null, actions: @Composable RowScope.() -> Unit = {},
    list: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(), content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(60.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundIcon(Icons.AutoMirrored.Rounded.ArrowBack, t("Back"), tint = Text1, size = 42.dp, onClick = onBack)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t(title), color = Text1, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) Text(t(sub), color = Text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 28.dp), content = content)
    }
}

/** Bottom sheet over a dimmed page. */
@Composable
fun Sheet(title: String, sub: String? = null, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().imePadding().background(Color.Black.copy(alpha = 0.62f)).clickable(remember { MutableInteractionSource() }, indication = null) { onDismiss() }) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = 640.dp)
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(SheetBg)
                .clickable(remember { MutableInteractionSource() }, indication = null) { }
                .navigationBarsPadding().imePadding().padding(16.dp)
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(Line2))
            Spacer(Modifier.height(12.dp))
            Text(t(title), color = Text1, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (sub != null) { Spacer(Modifier.height(3.dp)); Text(t(sub), color = Text2, fontSize = 14.sp, lineHeight = 19.sp) }
            Spacer(Modifier.height(10.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
        }
    }
}

/** One tappable row inside a Sheet. */
@Composable
fun SheetRow(label: String, value: String = "", danger: Boolean = false, accent: Boolean = false, top: Boolean = false, onClick: () -> Unit) {
    if (top) Hairline(0.dp)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t(label), color = if (danger) Danger else if (accent) AccentText else Text1, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (value.isNotEmpty()) Text(value, color = Text2, fontSize = 14.sp)
    }
}

/** Soft light at the top of a page. */
@Composable
fun Ambient(modifier: Modifier = Modifier, color: Color = Accent) {
    Box(modifier.fillMaxWidth().height(360.dp).drawBehind {
        drawRect(Brush.radialGradient(listOf(color.copy(alpha = 0.2f), color.copy(alpha = 0.06f), Color.Transparent),
            center = Offset(size.width / 2f, -size.height * 0.1f), radius = (size.width * 1.1f).coerceAtLeast(1f)))
    })
}
