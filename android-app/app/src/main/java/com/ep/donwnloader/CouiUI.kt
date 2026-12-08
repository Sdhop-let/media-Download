package com.ep.donwnloader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/** Shared app palette: COUI-Kit spacing/surface roles with the user's chosen brand accent. */
data class EqColors(
    val isDark: Boolean,
    val bg: Color,
    val text: Color,
    val text2: Color,
    val faint: Color,
    val primary: Color,
    val primaryAction: Color,
    val primarySoft: Color,
    val primaryContrast: Color,
    val accent: Color,
    val teal: Color,
    val ok: Color,
    val warn: Color,
    val info: Color,
    val err: Color,
    val errText: Color,
    val line: Color,
    val rim: Color,
    val fill: Color,
    val surface: Color,
    val surface2: Color,
    val onPrimary: Color,
)

object EqTheme {
    val DEFAULT_SEED = Color(0xFF0080FF)
    private val COUI_BG_LIGHT = Color(0xFFF0F1F2)
    private val COUI_BG_DARK = Color(0xFF101113)
    private val COUI_SURFACE_DARK = Color(0xFF1D1E21)
    private val COUI_SURFACE2_DARK = Color(0xFF282A2E)

    fun resolve(dark: Boolean, seed: Color? = null): EqColors {
        val primary = seed ?: DEFAULT_SEED
        val onPrimary = if (primary.luminance() > 0.48f) Color(0xFF10211D) else Color.White
        return if (dark) EqColors(
            isDark = true,
            bg = COUI_BG_DARK,
            text = Color(0xFFF3F4F5), text2 = Color(0xFFCFD1D4), faint = Color(0xFF9A9DA3),
            primary = primary,
            primaryAction = Color(0xFF0066CC),
            primarySoft = Color(0xFF26384D),
            primaryContrast = Color(0xFF9CC8FF),
            accent = primary, teal = Color(0xFF39A98F),
            ok = Color(0xFF39A98F), warn = Color(0xFFE7A84C), info = Color(0xFF8AB4F8),
            err = Color(0xFFE46C67), errText = Color(0xFFFFAAA4),
            line = Color(0xFF34363A), rim = Color(0xFF34363A),
            fill = COUI_SURFACE_DARK,
            surface = COUI_SURFACE_DARK, surface2 = COUI_SURFACE2_DARK, onPrimary = onPrimary,
        ) else EqColors(
            isDark = false,
            bg = COUI_BG_LIGHT,
            text = Color(0xFF1A1A1A), text2 = Color(0xFF4F5358), faint = Color(0xFF626262),
            primary = primary,
            primaryAction = Color(0xFF0066CC),
            primarySoft = Color(0xFFE0EFFF),
            primaryContrast = Color(0xFF005FB8),
            accent = primary, teal = Color(0xFF168F77),
            ok = Color(0xFF168F77), warn = Color(0xFF8A5200), info = Color(0xFF005FB8),
            err = Color(0xFFBD3028), errText = Color(0xFFBD3028),
            line = Color(0xFFD1D2D2), rim = Color(0xFFE7E7E7),
            fill = Color.White,
            surface = Color.White, surface2 = Color(0xFFF0F1F2), onPrimary = Color.White,
        )
    }
}

val LocalEq = staticCompositionLocalOf { EqTheme.resolve(false) }
@Composable fun eq(): EqColors = LocalEq.current

fun eqScheme(c: EqColors): androidx.compose.material3.ColorScheme = if (c.isDark) {
    androidx.compose.material3.darkColorScheme(
        primary = c.primaryAction, onPrimary = c.onPrimary,
        primaryContainer = c.primarySoft, onPrimaryContainer = c.primaryContrast,
        secondary = c.teal, onSecondary = Color.White,
        secondaryContainer = c.surface2, onSecondaryContainer = c.text,
        background = c.bg, onBackground = c.text,
        surface = c.surface, onSurface = c.text,
        surfaceVariant = c.surface2, onSurfaceVariant = c.text2,
        outline = c.line, outlineVariant = c.line,
        error = c.errText, onError = Color.White,
    )
} else {
    androidx.compose.material3.lightColorScheme(
        primary = c.primaryAction, onPrimary = c.onPrimary,
        primaryContainer = c.primarySoft, onPrimaryContainer = c.primaryContrast,
        secondary = c.teal, onSecondary = Color.White,
        secondaryContainer = c.surface2, onSecondaryContainer = c.text,
        background = c.bg, onBackground = c.text,
        surface = c.surface, onSurface = c.text,
        surfaceVariant = c.surface2, onSurfaceVariant = c.text2,
        outline = c.line, outlineVariant = c.line,
        error = c.errText, onError = Color.White,
    )
}

val OkColor = Color(0xFF168F77)
val ErrColor = Color(0xFFBD3028)
val WarnColor = Color(0xFF8A5200)
val InfoColor = Color(0xFF005FB8)
val TwColor = Color(0xFF1F2328)
val IgColor = Color(0xFFE1306C)
val BsColor = Color(0xFF1185FE)

enum class ButtonKind { Primary, Ghost }

enum class CouiIconType { Download, Library, Globe, Settings, Account, Storage, Palette, Info, Refresh, Router, Server, Wifi, Shield, ChevronDown, ChevronRight, Sort, Check, Search }

@Composable
fun CouiPageHeader(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    leadingActions: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = eq()
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingActions()
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 24.sp, lineHeight = 30.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = c.faint, fontSize = 13.sp, lineHeight = 18.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        actions()
    }
}

@Composable
fun CouiCenteredPageHeader(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    sideWidth: androidx.compose.ui.unit.Dp = 0.dp,
    leading: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
    trailing: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
) {
    val c = eq()
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(sideWidth).heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart, content = leading)
        Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, color = c.text, fontSize = 24.sp, lineHeight = 30.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center)
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, color = c.faint, fontSize = 13.sp, lineHeight = 18.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
        Box(Modifier.width(sideWidth).heightIn(min = 44.dp), contentAlignment = Alignment.CenterEnd, content = trailing)
    }
}

@Composable
fun CouiCard(
    modifier: Modifier = Modifier,
    topStripe: Color? = null,
    shape: RoundedCornerShape = RoundedCornerShape(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = eq()
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = c.surface, contentColor = c.text),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp, pressedElevation = 1.dp),
    ) {
        Column {
            if (topStripe != null) Box(Modifier.fillMaxWidth().height(4.dp).background(topStripe))
            content()
        }
    }
}

@Composable
fun CouiButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: ButtonKind = ButtonKind.Primary,
) {
    val c = eq()
    val shape = RoundedCornerShape(999.dp)
    if (kind == ButtonKind.Primary) {
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = 48.dp),
            enabled = enabled,
            shape = shape,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = c.primaryAction,
                contentColor = c.onPrimary,
                disabledContainerColor = c.surface2,
                disabledContentColor = c.faint,
            ),
        ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 48.dp),
            enabled = enabled,
            shape = shape,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = c.surface,
                contentColor = c.primary,
                disabledContainerColor = c.surface,
                disabledContentColor = c.faint,
            ),
            border = androidx.compose.foundation.BorderStroke(1.dp, if (enabled) c.line else c.surface2),
        ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
    }
}


@Composable
fun CouiTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val c = eq()
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = c.primary,
            disabledContentColor = c.faint,
        ),
        contentPadding = contentPadding,
        content = content,
    )
}

@Composable
fun CouiAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(),
) {
    val c = eq()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = RoundedCornerShape(24.dp),
        containerColor = c.surface,
        iconContentColor = c.primary,
        titleContentColor = c.text,
        textContentColor = c.text2,
        tonalElevation = 0.dp,
        properties = properties,
    )
}

@Composable
fun CouiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = false,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
) {
    val c = eq()
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        placeholder = { if (placeholder.isNotEmpty()) Text(placeholder, fontSize = 14.sp) },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, color = c.text),
        singleLine = singleLine,
        minLines = minLines,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = c.surface,
            unfocusedContainerColor = c.surface,
            focusedBorderColor = c.primary,
            unfocusedBorderColor = c.line,
            cursorColor = c.primary,
            focusedTextColor = c.text,
            unfocusedTextColor = c.text,
            focusedPlaceholderColor = c.faint,
            unfocusedPlaceholderColor = c.faint,
            disabledContainerColor = c.surface2,
            disabledBorderColor = c.line,
            disabledTextColor = c.faint,
            disabledPlaceholderColor = c.faint,
        ),
    )
}

@Composable
fun CouiFilterChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = eq()
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(999.dp))
            .background(if (selected) c.primarySoft else Color.Transparent)
            .then(if (selected) Modifier else Modifier.border(1.dp, c.line, RoundedCornerShape(999.dp)))
            .selectable(
                selected = selected,
                enabled = true,
                role = Role.Tab,
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) c.primaryContrast else c.text2, fontSize = 13.sp,
            lineHeight = 18.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun CouiSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = eq()
    Row(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(c.surface2)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, label ->
            val chosen = selected == index
            val interaction = remember(index) { MutableInteractionSource() }
            Box(
                Modifier.weight(1f).height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (chosen) c.primarySoft else Color.Transparent)
                    .selectable(
                        selected = chosen,
                        role = Role.Tab,
                        interactionSource = interaction,
                        indication = null,
                        onClick = { onSelect(index) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (chosen) c.primaryContrast else c.text2, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun CouiSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = eq()
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = c.surface,
            checkedTrackColor = c.primary,
            checkedBorderColor = c.primary,
            uncheckedThumbColor = c.surface,
            uncheckedTrackColor = c.surface2,
            uncheckedBorderColor = c.line,
        ),
    )
}

@Composable
fun CouiProgress(pct: Float?, modifier: Modifier = Modifier, color: Color? = null) {
    val c = eq()
    if (pct == null) {
        LinearProgressIndicator(modifier = modifier.fillMaxWidth(), color = color ?: c.primary,
            trackColor = c.surface2)
    } else {
        LinearProgressIndicator(progress = { pct.coerceIn(0f, 1f) }, modifier = modifier.fillMaxWidth(),
            color = color ?: c.primary, trackColor = c.surface2)
    }
}

@Composable
fun CouiNavigationBar(
    labels: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
    onSelect: (Int) -> Unit,
) {
    val c = eq()
    Column(modifier = modifier.fillMaxWidth().background(c.bg).padding(horizontal = 18.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp)
                .clip(RoundedCornerShape(21.dp))
                .background(c.surface)
                .border(1.dp, c.rim, RoundedCornerShape(21.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val chosen = selected == index
                val type = listOf(CouiIconType.Download, CouiIconType.Library, CouiIconType.Globe, CouiIconType.Settings)
                    .getOrElse(index) { CouiIconType.Settings }
                val interaction = remember(index) { MutableInteractionSource() }
                Column(
                    Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(14.dp))
                        .background(if (chosen) c.primarySoft else Color.Transparent)
                        .selectable(
                            selected = chosen,
                            enabled = true,
                            role = Role.Tab,
                            interactionSource = interaction,
                            indication = null,
                            onClick = { onSelect(index) },
                        )
                        .semantics { contentDescription = if (index == 0 && badgeCount > 0) "$label，$badgeCount 项" else label },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    TabIcon(type, if (chosen) c.primaryContrast else c.faint, Modifier.size(20.dp))
                    Spacer(Modifier.height(2.dp))
                    Text(label, fontSize = 12.sp, lineHeight = 14.sp,
                        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (chosen) c.primaryContrast else c.faint, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun EmptyState(
    icon: String,
    title: String,
    hint: String = "",
    actionText: String = "",
    onAction: (() -> Unit)? = null,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = eq()
    CouiCard(modifier.padding(horizontal = if (compact) 4.dp else 0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = if (compact) 20.dp else 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(if (compact) 48.dp else 64.dp).clip(CircleShape)
                .background(c.surface2), contentAlignment = Alignment.Center) {
                Text(icon, fontSize = if (compact) 22.sp else 28.sp)
            }
            Spacer(Modifier.height(12.dp))
            Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
                color = c.text, textAlign = TextAlign.Center)
            if (hint.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(hint, fontSize = 13.sp, lineHeight = 19.sp, color = c.faint,
                    textAlign = TextAlign.Center)
            }
            if (actionText.isNotBlank() && onAction != null) {
                Spacer(Modifier.height(14.dp))
                CouiButton(actionText, onAction, kind = ButtonKind.Ghost)
            }
        }
    }
}

@Composable
fun CouiRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
    destructive: Boolean = false,
) {
    val c = eq()
    Column {
        Row(
            Modifier.fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, lineHeight = 21.sp,
                    color = if (destructive) c.errText else c.text,
                    fontWeight = FontWeight.Medium)
                if (subtitle != null) Text(subtitle, fontSize = 13.sp, lineHeight = 18.sp,
                    color = c.faint, modifier = Modifier.padding(top = 2.dp))
            }
            if (trailing != null) { Spacer(Modifier.width(10.dp)); trailing() }
        }
        if (content != null) Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { content() }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val c = eq()
    Text(text, modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp),
        color = c.text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Chevron(open: Boolean, modifier: Modifier = Modifier, tint: Color? = null) {
    val c = eq()
    val rotation by animateFloatAsState(if (open) 90f else 0f, animationSpec = tween(160), label = "coui-chevron")
    Canvas(modifier.size(16.dp)) {
        val color = tint ?: c.faint
        val stroke = Stroke(width = 2.dp.toPx())
        val path = Path().apply {
            moveTo(size.width * .38f, size.height * .22f)
            lineTo(size.width * .66f, size.height * .5f)
            lineTo(size.width * .38f, size.height * .78f)
        }
        rotate(rotation, Offset(size.width / 2f, size.height / 2f)) { drawPath(path, color, style = stroke) }
    }
}

@Composable
fun StatusPill(text: String, color: Color) {
    val c = eq()
    val isPrimaryTone = color == BsColor || color == c.primary || color == c.primaryContrast || color == c.info
    val background = when {
        color == c.warn || color == WarnColor -> Color(0xFFFFF1D6)
        color == c.ok || color == OkColor -> Color(0xFFE5F4F0)
        color == c.err || color == c.errText || color == ErrColor -> Color(0xFFFFE9E7)
        isPrimaryTone -> c.primarySoft
        else -> c.surface2
    }
    val foreground = when {
        color == c.warn || color == WarnColor -> Color(0xFF8A5200)
        color == c.ok || color == OkColor -> Color(0xFF11634F)
        color == c.err || color == c.errText || color == ErrColor -> Color(0xFFBD3028)
        isPrimaryTone -> c.primaryContrast
        else -> c.text2
    }
    Text(text, color = foreground, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(background)
            .padding(horizontal = 9.dp, vertical = 4.dp))
}

@Composable
fun PlatBadge(platform: String) {
    val c = eq()
    val label = when (platform) { "twitter" -> "X"; "instagram" -> "Instagram"; "bluesky" -> "Bluesky"; else -> "其他" }
    val color = when (platform) { "twitter" -> c.text2; "instagram" -> IgColor; "bluesky" -> BsColor; else -> c.faint }
    Text(label, color = color, fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(c.surface2)
            .padding(horizontal = 8.dp, vertical = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun TabIcon(type: CouiIconType, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension / 24f
        val p = { x: Float, y: Float -> Offset(x * s, y * s) }
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val center = p(12f, 12f)
        when (type) {
            CouiIconType.Download -> {
                val tray = Path().apply { moveTo(4f*s, 16f*s); lineTo(4f*s, 20f*s); lineTo(20f*s, 20f*s); lineTo(20f*s, 16f*s) }
                val arrow = Path().apply { moveTo(7f*s, 11f*s); lineTo(12f*s, 16f*s); lineTo(17f*s, 11f*s) }
                drawPath(tray, color, style = stroke)
                drawLine(color, p(12f, 4f), p(12f, 15f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawPath(arrow, color, style = stroke)
            }
            CouiIconType.Library -> {
                drawRoundRect(color, topLeft = p(3f, 4f), size = androidx.compose.ui.geometry.Size(18f*s, 16f*s), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f*s), style = stroke)
                drawCircle(color, radius = 1.2f*s, center = p(15.5f, 8.5f))
                val mountain = Path().apply { moveTo(4f*s, 17f*s); lineTo(9f*s, 12f*s); lineTo(12f*s, 15f*s); lineTo(15f*s, 12f*s); lineTo(20f*s, 17f*s) }
                drawPath(mountain, color, style = stroke)
            }
            CouiIconType.Globe -> {
                drawCircle(color, radius = 9f*s, center = center, style = stroke)
                drawOval(color, topLeft = p(7.5f, 3f), size = androidx.compose.ui.geometry.Size(9f*s, 18f*s), style = stroke)
                drawLine(color, p(3.5f, 9f), p(20.5f, 9f), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(3.5f, 15f), p(20.5f, 15f), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.Settings -> {
                drawCircle(color, radius = 6.5f*s, center = center, style = stroke)
                for (i in 0..7) {
                    val angle = (i * Math.PI / 4.0)
                    val c = cos(angle).toFloat(); val sn = sin(angle).toFloat()
                    drawLine(color, p(12f + c*7.2f, 12f + sn*7.2f), p(12f + c*9.4f, 12f + sn*9.4f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                }
                drawCircle(color, radius = 2.2f*s, center = center, style = stroke)
            }
            CouiIconType.Account -> {
                drawCircle(color, radius = 3.4f*s, center = p(12f, 7.5f), style = stroke)
                val shoulders = Path().apply { moveTo(5f*s, 20f*s); lineTo(5f*s, 18f*s); cubicTo(5f*s, 14.8f*s, 7.8f*s, 13f*s, 12f*s, 13f*s); cubicTo(16.2f*s, 13f*s, 19f*s, 14.8f*s, 19f*s, 18f*s); lineTo(19f*s, 20f*s) }
                drawPath(shoulders, color, style = stroke)
            }
            CouiIconType.Storage -> {
                val folder = Path().apply { moveTo(4f*s, 6f*s); lineTo(9f*s, 6f*s); lineTo(11f*s, 9f*s); lineTo(20f*s, 9f*s); lineTo(20f*s, 18f*s); quadraticTo(20f*s, 20f*s, 18f*s, 20f*s); lineTo(5f*s, 20f*s); quadraticTo(3f*s, 20f*s, 3f*s, 18f*s); lineTo(3f*s, 7f*s); quadraticTo(3f*s, 6f*s, 4f*s, 6f*s) }
                drawPath(folder, color, style = stroke)
            }
            CouiIconType.Palette -> {
                drawCircle(color, radius = 9f*s, center = center, style = stroke)
                drawCircle(color, radius = 1.1f*s, center = p(7.7f, 10.2f))
                drawCircle(color, radius = 1.1f*s, center = p(11.5f, 6.8f))
                drawCircle(color, radius = 1.1f*s, center = p(15.8f, 9.1f))
                drawCircle(color, radius = 1.1f*s, center = p(8.5f, 15.2f))
            }
            CouiIconType.Info -> {
                drawCircle(color, radius = 9f*s, center = center, style = stroke)
                drawCircle(color, radius = 0.9f*s, center = p(12f, 8f))
                drawLine(color, p(12f, 11f), p(12f, 16.5f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.Refresh -> {
                drawArc(color, 35f, 295f, false, topLeft = p(3f, 3f), size = androidx.compose.ui.geometry.Size(18f*s, 18f*s), style = stroke)
                drawLine(color, p(16.5f, 4f), p(20f, 4f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(20f, 4f), p(20f, 7.5f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(7.5f, 20f), p(4f, 20f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(4f, 20f), p(4f, 16.5f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.Router -> {
                drawRoundRect(color, topLeft = p(3f, 12f), size = androidx.compose.ui.geometry.Size(18f*s, 8f*s), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f*s), style = stroke)
                drawLine(color, p(12f, 12f), p(12f, 9f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawArc(color, 200f, 140f, false, topLeft = p(7f, 2f), size = androidx.compose.ui.geometry.Size(10f*s, 10f*s), style = stroke)
                drawCircle(color, radius = 0.9f*s, center = p(7f, 16f))
                drawCircle(color, radius = 0.9f*s, center = p(11f, 16f))
                drawCircle(color, radius = 0.9f*s, center = p(17f, 16f))
            }
            CouiIconType.Server -> {
                for (y in listOf(4f, 13f)) {
                    drawRoundRect(color, topLeft = p(3f, y), size = androidx.compose.ui.geometry.Size(18f*s, 7f*s), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f*s), style = stroke)
                    drawCircle(color, radius = 0.8f*s, center = p(7f, y + 3.5f))
                    drawCircle(color, radius = 0.8f*s, center = p(10f, y + 3.5f))
                }
            }
            CouiIconType.Wifi -> {
                drawArc(color, 225f, 90f, false, topLeft = p(3f, 3f), size = androidx.compose.ui.geometry.Size(18f*s, 18f*s), style = stroke)
                drawArc(color, 225f, 90f, false, topLeft = p(6f, 7f), size = androidx.compose.ui.geometry.Size(12f*s, 12f*s), style = stroke)
                drawCircle(color, radius = 1.2f*s, center = p(12f, 19f))
            }
            CouiIconType.Shield -> {
                val shield = Path().apply { moveTo(12f*s, 2f*s); lineTo(20f*s, 5f*s); lineTo(19f*s, 13f*s); quadraticTo(18f*s, 19f*s, 12f*s, 22f*s); quadraticTo(6f*s, 19f*s, 5f*s, 13f*s); lineTo(4f*s, 5f*s); close() }
                drawPath(shield, color, style = stroke)
                drawLine(color, p(8f, 12f), p(11f, 15f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(11f, 15f), p(16f, 9f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.ChevronDown -> {
                drawLine(color, p(6f, 9f), p(12f, 15f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(12f, 15f), p(18f, 9f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.ChevronRight -> {
                drawLine(color, p(9f, 6f), p(15f, 12f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(15f, 12f), p(9f, 18f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.Sort -> {
                drawLine(color, p(7f, 20f), p(7f, 4f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(4f, 7f), p(7f, 4f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(7f, 4f), p(10f, 7f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(17f, 4f), p(17f, 20f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(14f, 17f), p(17f, 20f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(17f, 20f), p(20f, 17f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.Check -> {
                drawCircle(color, radius = 9f*s, center = center, style = stroke)
                drawLine(color, p(7f, 12f), p(10.5f, 15.5f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color, p(10.5f, 15.5f), p(17f, 8.5f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            CouiIconType.Search -> {
                drawCircle(color, radius = 6.5f*s, center = p(10.5f, 10.5f), style = stroke)
                drawLine(color, p(15.5f, 15.5f), p(21f, 21f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
        }
    }
}
