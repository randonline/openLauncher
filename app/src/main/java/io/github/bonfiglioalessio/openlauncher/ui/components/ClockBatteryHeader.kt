package io.github.bonfiglioalessio.openlauncher.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.os.BatteryManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.bonfiglioalessio.openlauncher.ui.theme.DigitalSevenSegment
import io.github.bonfiglioalessio.openlauncher.ui.theme.HomeTextColor
import io.github.bonfiglioalessio.openlauncher.ui.theme.LocalOverlayText
import io.github.bonfiglioalessio.openlauncher.ui.theme.WallpaperTextShadow
import io.github.bonfiglioalessio.openlauncher.util.AppFontPreset
import io.github.bonfiglioalessio.openlauncher.util.ClockFontPreset
import io.github.bonfiglioalessio.openlauncher.util.ClockFontWeight
import io.github.bonfiglioalessio.openlauncher.util.ClockFormat
import io.github.bonfiglioalessio.openlauncher.util.ClockFontSpec
import io.github.bonfiglioalessio.openlauncher.util.ClockStyle
import io.github.bonfiglioalessio.openlauncher.util.HeaderSayingsCycle
import io.github.bonfiglioalessio.openlauncher.util.headerSayingNeedsOwnLine
import io.github.bonfiglioalessio.openlauncher.util.localEpochDay
import io.github.bonfiglioalessio.openlauncher.util.resolveHeaderSayingIndex
import io.github.bonfiglioalessio.openlauncher.util.customAppFontVersion
import io.github.bonfiglioalessio.openlauncher.util.resolveClockFontSpec
import io.github.bonfiglioalessio.openlauncher.util.resolveClockOutlineTypeface
import java.text.SimpleDateFormat
import java.util.Date

@Composable
fun ClockBatteryHeader(
    onClockClick: () -> Unit,
    onDateClick: () -> Unit,
    clockFontPreset: String = ClockFontPreset.JOSEFIN_SANS.id,
    clockFontWeight: String = ClockFontWeight.BOLD.id,
    clockFontCustomName: String? = null,
    appFontPreset: String = AppFontPreset.DEFAULT.id,
    clockStyle: String = ClockStyle.OUTLINE.id,
    clockFormat: String = ClockFormat.SYSTEM.id,
    headerSayings: List<String> = emptyList(),
    headerSayingsCycle: String = HeaderSayingsCycle.ON_UNLOCK.id,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var currentTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var batteryPercent by remember { mutableIntStateOf(readBatteryPercent(context)) }
    var unlockAdvances by rememberSaveable { mutableIntStateOf(0) }
    var tapAdvances by rememberSaveable { mutableIntStateOf(0) }
    var stoppedSinceResume by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(context, lifecycleOwner) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_BATTERY_CHANGED -> {
                        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                        if (level >= 0 && scale > 0) {
                            batteryPercent = (level * 100) / scale
                        }
                    }
                    Intent.ACTION_TIME_TICK,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    -> {
                        currentTimeMs = System.currentTimeMillis()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        var isRegistered = false
        var initialAttach = true

        fun applyBatteryIntent(intent: Intent?) {
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            if (level >= 0 && scale > 0) {
                batteryPercent = (level * 100) / scale
            }
        }

        fun register() {
            val fromInitialAttach = initialAttach
            initialAttach = false
            if (!isRegistered) {
                val sticky = context.registerReceiver(receiver, filter)
                isRegistered = true
                if (fromInitialAttach) {
                    applyBatteryIntent(sticky)
                    return
                }
            }
            currentTimeMs = System.currentTimeMillis()
            batteryPercent = readBatteryPercent(context)
        }

        fun unregister() {
            if (isRegistered) {
                runCatching { context.unregisterReceiver(receiver) }
                isRegistered = false
            }
        }

        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            register()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> register()
                Lifecycle.Event.ON_STOP -> {
                    unregister()
                    stoppedSinceResume = true
                }
                Lifecycle.Event.ON_RESUME -> {
                    // Only a resume that follows a real stop (screen off, another app) advances the saying.
                    if (stoppedSinceResume) {
                        stoppedSinceResume = false
                        unlockAdvances += 1
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            unregister()
        }
    }

    val date = remember(currentTimeMs / 60_000L) { Date(currentTimeMs) }
    val locale = rememberAppLocale()
    // Re-read each minute: the phone's 24-hour setting can change while Home is open.
    val use24h = remember(clockFormat, currentTimeMs / 60_000L) {
        ClockFormat.fromId(clockFormat).is24Hour(context)
    }
    val hoursFormat = remember(locale, use24h) { SimpleDateFormat(if (use24h) "HH" else "h", locale) }
    val minutesFormat = remember(locale) { SimpleDateFormat("mm", locale) }
    val dateFormat = remember(locale) { SimpleDateFormat("EEE d MMM", locale) }
    val overlayTextColor = LocalOverlayText.current.text
    val dateAnnotated = remember(date, batteryPercent, locale, overlayTextColor) {
        val rawDate = dateFormat.format(date)
            .lowercase(locale)
            .replace(".", "")
            .replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
            }
        buildAnnotatedString {
            append(rawDate)
            if (batteryPercent >= 0) {
                withStyle(SpanStyle(color = overlayTextColor.copy(alpha = 0.50f))) {
                    append("  ·  ")
                }
                withStyle(SpanStyle(color = overlayTextColor.copy(alpha = 0.90f))) {
                    append("$batteryPercent%")
                }
            }
        }
    }

    val appFontVersion by customAppFontVersion.collectAsState()
    val fontSpec = remember(clockFontPreset, clockFontWeight, clockFontCustomName, appFontPreset, appFontVersion) {
        resolveClockFontSpec(context, clockFontPreset, appFontPreset, clockFontWeight)
    }
    val resolvedStyle = remember(clockStyle) { ClockStyle.fromId(clockStyle) }

    Column(modifier = modifier) {
        ClockTimeText(
            hours = hoursFormat.format(date),
            minutes = minutesFormat.format(date),
            fontSpec = fontSpec,
            style = resolvedStyle,
            clockFontPreset = clockFontPreset,
            clockFontWeight = clockFontWeight,
            clockFontCustomName = clockFontCustomName,
            appFontPreset = appFontPreset,
            appFontVersion = appFontVersion,
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClockClick,
            ),
        )
        val dateLineStyle = MaterialTheme.typography.titleMedium.copy(
            fontSize = 16.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = (-0.15).sp,
            fontFeatureSettings = "tnum",
            shadow = LocalOverlayText.current.shadow,
        )
        val sayingIndex = if (headerSayings.isEmpty()) {
            -1
        } else {
            resolveHeaderSayingIndex(
                cycle = HeaderSayingsCycle.fromId(headerSayingsCycle),
                sayingCount = headerSayings.size,
                nowMs = currentTimeMs,
                localEpochDay = localEpochDay(currentTimeMs),
                unlockAdvances = unlockAdvances,
                tapAdvances = tapAdvances,
            )
        }
        val dateClickModifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onDateClick,
        )
        if (sayingIndex < 0) {
            // No sayings: the header looks exactly as it did before Header sayings existed.
            Row(
                modifier = Modifier.padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = dateAnnotated,
                    style = dateLineStyle,
                    color = overlayTextColor,
                    maxLines = 1,
                    modifier = dateClickModifier,
                )
            }
        } else {
            val sayingText = headerSayings[sayingIndex]
            val sayingWithSeparatorAnnotated = remember(sayingText, overlayTextColor) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = overlayTextColor.copy(alpha = 0.50f))) {
                        append("  ·  ")
                    }
                    withStyle(SpanStyle(color = overlayTextColor.copy(alpha = 0.90f))) {
                        append(sayingText)
                    }
                }
            }
            val sayingOwnLineAnnotated = remember(sayingText, overlayTextColor) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = overlayTextColor.copy(alpha = 0.90f))) {
                        append(sayingText)
                    }
                }
            }
            val textMeasurer = rememberTextMeasurer()
            // Measure the date and the inline saying (separator included) once per text/style/locale,
            // then decide inline vs own line for the width the header actually gets.
            val dateWidthPx = remember(textMeasurer, dateAnnotated, dateLineStyle) {
                textMeasurer
                    .measure(text = dateAnnotated, style = dateLineStyle, maxLines = 1, softWrap = false)
                    .size
                    .width
            }
            val sayingWithSeparatorWidthPx = remember(
                textMeasurer,
                sayingWithSeparatorAnnotated,
                dateLineStyle,
            ) {
                textMeasurer
                    .measure(
                        text = sayingWithSeparatorAnnotated,
                        style = dateLineStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                    .size
                    .width
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) {
                val maxWidthPx = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
                val sayingNeedsOwnLine = headerSayingNeedsOwnLine(
                    dateWidth = dateWidthPx,
                    sayingWithSeparatorWidth = sayingWithSeparatorWidthPx,
                    maxWidth = maxWidthPx,
                )
                if (!sayingNeedsOwnLine) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = dateAnnotated,
                            style = dateLineStyle,
                            color = overlayTextColor,
                            maxLines = 1,
                            modifier = dateClickModifier,
                        )
                        Text(
                            text = sayingWithSeparatorAnnotated,
                            style = dateLineStyle,
                            color = overlayTextColor,
                            maxLines = 1,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { tapAdvances += 1 },
                                ),
                        )
                    }
                } else {
                    Column {
                        Text(
                            text = dateAnnotated,
                            style = dateLineStyle,
                            color = overlayTextColor,
                            maxLines = 1,
                            modifier = dateClickModifier,
                        )
                        // Full saying under the date line, wrapping as needed with no separator
                        // and no ellipsis. fillMaxWidth starts it at the date line's start edge.
                        Text(
                            text = sayingOwnLineAnnotated,
                            style = dateLineStyle,
                            color = overlayTextColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { tapAdvances += 1 },
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ClockTimeText(
    hours: String,
    minutes: String,
    fontSpec: ClockFontSpec,
    style: ClockStyle,
    scale: Float = 1f,
    clockFontPreset: String = ClockFontPreset.JOSEFIN_SANS.id,
    clockFontWeight: String = ClockFontWeight.BOLD.id,
    clockFontCustomName: String? = null,
    appFontPreset: String = AppFontPreset.DEFAULT.id,
    appFontVersion: Int = 0,
    modifier: Modifier = Modifier,
) {
    val baseStyle = MaterialTheme.typography.displayLarge
    val overlayText = LocalOverlayText.current
    val textColor = overlayText.text
    val textShadow = overlayText.shadow
    when (style) {
        ClockStyle.CLASSIC,
        ClockStyle.MINIMAL,
        -> {
            val isMinimal = style == ClockStyle.MINIMAL
            val fontSizeSp = (if (isMinimal) 58f else 62f) * scale
            val lineHeightSp = (if (isMinimal) 60f else 64f) * scale
            val letterSpacingSp = (if (isMinimal) 1.5f else -1.2f) * scale
            val weight = fontSpec.fontWeight
            val colonAlpha = if (isMinimal) 0.40f else 0.62f

            val textStyle = remember(baseStyle, fontSpec, weight, fontSizeSp, lineHeightSp, letterSpacingSp, textShadow) {
                baseStyle.copy(
                    fontFamily = fontSpec.fontFamily,
                    fontWeight = weight,
                    fontSize = fontSizeSp.sp,
                    lineHeight = lineHeightSp.sp,
                    letterSpacing = letterSpacingSp.sp,
                    fontFeatureSettings = "tnum",
                    shadow = textShadow,
                )
            }
            val timeAnnotated = remember(hours, minutes, colonAlpha, textColor) {
                buildAnnotatedString {
                    append(hours)
                    withStyle(SpanStyle(color = textColor.copy(alpha = colonAlpha))) {
                        append(":")
                    }
                    append(minutes)
                }
            }
            Text(
                text = timeAnnotated,
                style = textStyle,
                color = textColor,
                modifier = modifier,
            )
        }

        ClockStyle.OUTLINE -> {
            val timeText = remember(hours, minutes) { "$hours:$minutes" }
            CleanOutlineClockText(
                timeText = timeText,
                clockFontPreset = clockFontPreset,
                clockFontWeight = clockFontWeight,
                clockFontCustomName = clockFontCustomName,
                appFontPreset = appFontPreset,
                appFontVersion = appFontVersion,
                scale = scale,
                modifier = modifier,
            )
        }

        ClockStyle.STACKED -> {
            val isDigital = fontSpec.fontFamily == DigitalSevenSegment
            val lineSize = (58f * scale).sp
            val lineHeight = ((if (isDigital) 60f else 56f) * scale).sp
            val rowSpacing = ((if (isDigital) 5f else 0f) * scale).dp
            val tracking = ((if (isDigital) 0.5f else -1.5f) * scale).sp
            val hourStyle = remember(baseStyle, fontSpec, lineSize, lineHeight, tracking, textShadow) {
                baseStyle.copy(
                    fontFamily = fontSpec.fontFamily,
                    fontWeight = fontSpec.fontWeight,
                    fontSize = lineSize,
                    lineHeight = lineHeight,
                    letterSpacing = tracking,
                    fontFeatureSettings = "tnum",
                    shadow = textShadow,
                )
            }
            val minStyle = remember(baseStyle, fontSpec, lineSize, lineHeight, tracking, textShadow) {
                baseStyle.copy(
                    fontFamily = fontSpec.fontFamily,
                    fontWeight = FontWeight.Light,
                    fontSize = lineSize,
                    lineHeight = lineHeight,
                    letterSpacing = tracking,
                    fontFeatureSettings = "tnum",
                    shadow = textShadow,
                )
            }
            Column(
                modifier = modifier,
                verticalArrangement = Arrangement.spacedBy(rowSpacing),
            ) {
                Text(text = hours, style = hourStyle, color = textColor)
                Text(text = minutes, style = minStyle, color = textColor.copy(alpha = 0.85f))
            }
        }
    }
}

private data class PreparedOutlineClock(
    val path: AndroidPath,
    val widthPx: Float,
    val heightPx: Float,
)

@Composable
private fun CleanOutlineClockText(
    timeText: String,
    clockFontPreset: String,
    clockFontWeight: String,
    clockFontCustomName: String?,
    appFontPreset: String,
    appFontVersion: Int,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val typeface = remember(context, clockFontPreset, clockFontWeight, clockFontCustomName, appFontPreset, appFontVersion) {
        resolveClockOutlineTypeface(context, clockFontPreset, appFontPreset, clockFontWeight)
    }
    val textSizePx = with(density) { (64f * scale).sp.toPx() }
    val strokePx = with(density) { (1.45f * scale).dp.toPx().coerceAtLeast(1.2f) }
    val shadowOffsetPx = with(density) { (1f * scale).dp.toPx() }

    val prepared = remember(timeText, typeface, textSizePx, strokePx, shadowOffsetPx) {
        val measurePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            this.textSize = textSizePx
            letterSpacing = 0.045f
            fontFeatureSettings = "tnum"
        }

        val rawPath = AndroidPath()
        measurePaint.getTextPath(timeText, 0, timeText.length, 0f, 0f, rawPath)
        rawPath.fillType = AndroidPath.FillType.WINDING

        val simplified = AndroidPath()
        val ok = simplified.op(rawPath, AndroidPath(), AndroidPath.Op.UNION)
        val finalPath = if (ok && !simplified.isEmpty) simplified else rawPath

        val refPath = AndroidPath()
        measurePaint.getTextPath("08", 0, 2, 0f, 0f, refPath)
        val refBounds = RectF()
        refPath.computeBounds(refBounds, true)

        val textBounds = RectF()
        finalPath.computeBounds(textBounds, true)

        val pad = strokePx * 0.75f
        val topRef = minOf(refBounds.top, textBounds.top)
        val bottomRef = maxOf(refBounds.bottom, textBounds.bottom)
        finalPath.offset(-textBounds.left + pad, -topRef + pad)

        PreparedOutlineClock(
            path = finalPath,
            widthPx = (textBounds.width() + pad * 2f).coerceAtLeast(1f),
            heightPx = (bottomRef - topRef + pad * 2f + shadowOffsetPx).coerceAtLeast(1f),
        )
    }

    val overlayText = LocalOverlayText.current
    val fgColorInt = overlayText.text.toArgb()
    val shadowColorInt = if (overlayText.shadow != null) {
        Color.Black.copy(alpha = 0.38f).toArgb()
    } else {
        Color.Transparent.toArgb()
    }
    val shadowPaint = remember(strokePx, shadowColorInt) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
            strokeJoin = AndroidPaint.Join.ROUND
            strokeCap = AndroidPaint.Cap.ROUND
            strokeWidth = strokePx
            color = shadowColorInt
        }
    }
    val fgPaint = remember(strokePx, fgColorInt) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
            strokeJoin = AndroidPaint.Join.ROUND
            strokeCap = AndroidPaint.Cap.ROUND
            strokeWidth = strokePx
            color = fgColorInt
        }
    }

    val widthDp = with(density) { prepared.widthPx.toDp() }
    val heightDp = with(density) { prepared.heightPx.toDp() }

    Canvas(
        modifier = modifier
            .size(widthDp, heightDp)
            .semantics { contentDescription = timeText },
    ) {
        val canvas = drawContext.canvas.nativeCanvas
        canvas.save()
        canvas.translate(0f, shadowOffsetPx)
        canvas.drawPath(prepared.path, shadowPaint)
        canvas.restore()
        canvas.drawPath(prepared.path, fgPaint)
    }
}

private fun readBatteryPercent(context: Context): Int {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return -1
    val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    return if (pct in 0..100) pct else -1
}
