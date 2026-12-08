package eu.kanade.translation.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.crossesPageEdge
import eu.kanade.translation.model.fontSourceSymHeight
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.model.resolvedLayoutRegion
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SmartTranslationBlock(
    modifier: Modifier = Modifier,
    block: TranslationBlock,
    scaleFactor: Float,
    pageWidth: Float,
    pageHeight: Float,
    fontFamily: FontFamily,
    layoutRegionOverride: TranslationRegion? = null,
    contourLeftOverride: List<Float>? = null,
    contourRightOverride: List<Float>? = null,
    onLongClick: (() -> Unit)? = null,
    // EXPERIMENTAL (cronos-exp): identity for the debug-only CronosFit dump; no effect on layout
    debugPageInfo: CronosFitPageInfo? = null,
    debugBlockIndex: Int = -1,
) {
    if (block.captionOnly) {
        StylizedCaption(block, scaleFactor, pageHeight, modifier, pageWidth, debugPageInfo, debugBlockIndex)
        return
    }
    if (TranslationRecoveryPolicy.isSidewaysLine(block)) {
        SidewaysLine(block, scaleFactor, pageWidth, pageHeight, fontFamily, modifier, debugPageInfo, debugBlockIndex)
        return
    }
    // Fork: shouts, narration/system boxes and sound effects get their own font (setting, on by default)
    val typeFonts = remember {
        runCatching { Injekt.get<TranslationPreferences>().fontPerBalloonType().get() }.getOrDefault(true)
    }
    @Suppress("NAME_SHADOWING")
    val fontFamily = if (typeFonts) TranslationTypeFonts.familyFor(block.regionType, fontFamily, block.fontStyle) else fontFamily
    val outlineColor = block.outlineColor?.takeIf { usefulOutline(block, it) }?.let { Color(it) }
    // Fork: experimental "blend lettering into the art" (off by default): scan grain measured on the block's
    // text-free patch (once, off the UI thread, usually already done by the prewarm) and matched outline width.
    val blendLettering = remember { blendLetteringEnabled() }
    val grainPatch = block.aotPatchBase64?.takeIf { blendLettering && it.isNotBlank() }
    val grainStd by produceState(initialValue = grainPatch?.let(::cachedPatchGrainStd), grainPatch) {
        // the state outlives a patch change (refined page): the old grain stays until the new one is known
        value = grainPatch?.let { p -> cachedPatchGrainStd(p) ?: withContext(Dispatchers.Default) { measurePatchGrain(p) } }
    }
    val inkColor = block.foregroundColor ?: 0xFF000000.toInt()
    // Fork: gradient lettering (top/bottom ink from the PC server) drawn as a vertical gradient; outline unchanged
    val inkBrush = remember(block.gradientTopColor, block.gradientBottomColor, inkColor, grainStd) {
        val gradient = gradientInk(block)
        grainInkBrush(gradient?.first ?: inkColor, gradient?.second ?: inkColor, grainStd)
            ?: gradient?.let { (top, bottom) -> Brush.verticalGradient(listOf(Color(top), Color(bottom))) }
    }
    val matchedOutlinePx = block.outlineWidthPx?.takeIf { blendLettering && outlineColor != null }
    val sourceFontPx = block.symHeight * (if (block.balloonDetected) SOURCE_FONT_SIZE_MULTIPLIER else ART_FONT_SIZE_MULTIPLIER)
    val acrossSlices = block.crossesPageEdge(pageHeight)
    val region = layoutRegionOverride?.takeUnless { acrossSlices } ?: block.resolvedLayoutRegion(pageWidth, pageHeight)
    val effectiveLeftFracs = contourLeftOverride?.takeIf { it.isNotEmpty() && !acrossSlices } ?: block.contourLeftFractions
    val effectiveRightFracs = contourRightOverride?.takeIf { it.isNotEmpty() && !acrossSlices } ?: block.contourRightFractions
    val xPx = region.x * scaleFactor
    val yPx = region.y * scaleFactor
    val width = region.width.pxToDp()
    val height = region.height.pxToDp()
    val rotation = block.angle.takeIf { abs(it) in 12f..78f } ?: 0f
    // Experimental (cronos-exp): a translation follows the original's capitals (all-caps lettering stays all caps)
    val expCaps = CronosExp.on("caps")
    val expAnchor = CronosExp.on("anchor")
    val expMargin = CronosExp.on("margin")
    // EXP: keep each line centred where the ORIGINAL text was (page px -> local px), inside its band
    val expAnchorXPx: Float? = if (CronosExp.on("anchorx") && region.width > 1f) {
        ((block.x + block.width / 2f) - region.x) / region.width
    } else {
        null
    }
    val cleanText = normalizeTranslationText(block.translation).let { t ->
        if (expCaps && (CronosExp.upperShare(block.text) ?: 0f) >= 0.9f) t.uppercase() else t
    }
    val textMeasurer = rememberTextMeasurer()
    val baseTextStyle = LocalTextStyle.current
    val contourFittingEnabled = remember {
        runCatching { Injekt.get<TranslationPreferences>().balloonContourFitting().get() }.getOrDefault(true)
    }
    // EXPERIMENTAL (cronos-exp): debug-only fit dump state (read-only, never feeds the layout)
    val fitLogMemo = remember { CronosFitLogMemo() }
    val regionFromOverride = layoutRegionOverride != null && !acrossSlices
    val contourFromOverride = contourLeftOverride?.takeIf { it.isNotEmpty() && !acrossSlices } != null
    if (cleanText.isEmpty()) {
        return
    }

    val hasContourClip = contourFittingEnabled &&
        !block.layoutCustomized &&
        block.balloonDetected &&
        rotation == 0f &&
        effectiveLeftFracs.size >= 3 &&
        effectiveLeftFracs.size == effectiveRightFracs.size &&
        block.regionType != TranslationBlock.REGION_TYPE_CAPTION

    // Fork: a short interjection ("Hehe", "Fufu...") in a tiny balloon may spill a little past the balloon, like
    // stylized lettering does; cutting its edges off read worse than letting it overflow.
    val shortInterjection = cleanText.count { it.isLetter() } <= 12 && cleanText.trim().split(' ').size <= 3
    // Fork: balloon text is fitted to the balloon already; clipping it cut letters whenever a line came out a
    // hair wider than measured, which read far worse than a letter touching the balloon line.
    val clipModifier = if (shortInterjection || block.balloonDetected) {
        Modifier
    } else if (hasContourClip) {
        val contourClipShape = remember(effectiveLeftFracs, effectiveRightFracs) {
            GenericShape { size, _ ->
                val w = size.width
                val h = size.height
                val leftF = effectiveLeftFracs
                val rightF = effectiveRightFracs
                val n = leftF.size
                val topSpan = BalloonTextShaper.interpolateSlice(leftF, rightF, 0f)
                moveTo(topSpan.centerFraction * w, 0f)
                lineTo(topSpan.leftFraction * w, h * 0.02f)
                for (i in 0 until n) {
                    val y = ((i + 0.5f) / n) * h
                    lineTo(leftF[i].coerceIn(0f, 0.90f) * w, y)
                }
                val botSpan = BalloonTextShaper.interpolateSlice(leftF, rightF, 1f)
                lineTo(botSpan.leftFraction * w, h * 0.98f)
                lineTo(botSpan.centerFraction * w, h)
                lineTo(botSpan.rightFraction * w, h * 0.98f)
                for (i in n - 1 downTo 0) {
                    val y = ((i + 0.5f) / n) * h
                    lineTo(rightF[i].coerceIn(0.10f, 1f) * w, y)
                }
                lineTo(topSpan.rightFraction * w, h * 0.02f)
                close()
            }
        }
        Modifier.clip(contourClipShape)
    } else {
        Modifier.clipToBounds()
    }

    var showFullTextDialog by remember { mutableStateOf(false) }
    if (showFullTextDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showFullTextDialog = false },
            title = { Text("Tradução completa do balão") },
            text = { Text(cleanText) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showFullTextDialog = false }) {
                    Text("Fechar")
                }
            },
        )
    }

    Box(
        modifier = modifier
            .offset(xPx.pxToDp(), yPx.pxToDp())
            .requiredSize(width, height)
            .graphicsLayer {
                scaleX = scaleFactor
                scaleY = scaleFactor
                transformOrigin = TransformOrigin(0f, 0f)
            }
            .then(clipModifier),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val shaperCache = remember(
            cleanText,
            fontFamily,
            baseTextStyle,
            effectiveLeftFracs,
            effectiveRightFracs,
            block.regionType,
            block.balloonDetected,
            block.symHeight,
            block.pageFontSymHeight,
            expAnchor,
            expMargin,
        ) {
            HashMap<Long, BalloonTextShaper.ShapedResult>(2)
        }
        SubcomposeLayout { _ ->
            val outerWidthPx = with(density) { width.roundToPx() }
            val outerHeightPx = with(density) { height.roundToPx() }
            val scalePx = (density.density * density.fontScale).coerceAtLeast(0.0001f)
            // Fork: same-sized balloons of a page share one starting size (TranslationPageFontNormalizer).
            val sourceSymbolHeightSp = block.fontSourceSymHeight() / scalePx
            val sourceMultiplier = if (block.balloonDetected) SOURCE_FONT_SIZE_MULTIPLIER else ART_FONT_SIZE_MULTIPLIER
            val sourceFontSizeCeiling = (sourceSymbolHeightSp * sourceMultiplier)
                .roundToInt()
                .coerceIn(ABSOLUTE_MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
            val fontSizeCeiling = TranslationTextFit.maximumFontSize(sourceFontSizeCeiling, block.balloonDetected)

            val canUseShapedLayout = !block.layoutCustomized &&
                rotation == 0f &&
                outerWidthPx > 8 &&
                outerHeightPx > 8
            val hasRealContour = contourFittingEnabled &&
                effectiveLeftFracs.size >= 3 &&
                effectiveLeftFracs.size == effectiveRightFracs.size
            val shapingLeftFracs = if (hasRealContour) effectiveLeftFracs else listOf(0.04f, 0.04f, 0.04f)
            val shapingRightFracs = if (hasRealContour) effectiveRightFracs else listOf(0.96f, 0.96f, 0.96f)
            // Fork: when the contour fit fails, the text falls back to a plain rectangle. That rectangle was the
            // balloon's bounding box, so in an irregular balloon (a narrow neck, a balloon cut by the panel) the
            // text was laid out across the wall. Fall back to the largest rectangle inside the contour instead.
            val wallRect = if (hasRealContour && canUseShapedLayout && CronosExp.on("wallbox")) {
                BalloonTextShaper.inscribedRect(shapingLeftFracs, shapingRightFracs)
            } else {
                null
            }
            val wallW = wallRect?.let { it[1] - it[0] } ?: 1f
            val wallH = wallRect?.let { it[3] - it[2] } ?: 1f
            val boxAlignment = wallRect?.let { r ->
                Alignment { size, space, _ ->
                    androidx.compose.ui.unit.IntOffset(
                        ((r[0] + r[1]) / 2f * space.width - size.width / 2f).roundToInt(),
                        ((r[2] + r[3]) / 2f * space.height - size.height / 2f).roundToInt(),
                    )
                }
            } ?: Alignment.Center

            val typeWeight = when (block.regionType) {
                TranslationBlock.REGION_TYPE_SFX -> FontWeight.Black
                TranslationBlock.REGION_TYPE_SHOUT -> FontWeight.ExtraBold
                else -> FontWeight.Bold
            }
            val typeStyle = if (block.regionType == TranslationBlock.REGION_TYPE_THOUGHT) FontStyle.Italic else FontStyle.Normal

            // Small non-balloon labels/SFX that cannot fit at legible 7sp stay untouched on artwork with tap-to-inspect badge
            // Fork: never keep the original under a badge; small labels shrink like everything else.
            val isSmallPreserveCandidate = false && TranslationBlockFitGuard.isSmallPreserveCandidate(block, outerWidthPx, outerHeightPx)
            if (isSmallPreserveCandidate) {
                val minFloorPx = MIN_READABLE_FONT_SIZE_SP * scalePx
                val testMeasure = textMeasurer.measure(
                    text = cleanText,
                    style = translationTextStyle(baseTextStyle, MIN_READABLE_FONT_SIZE_SP, fontFamily),
                    constraints = Constraints(maxWidth = (outerWidthPx - 1).coerceAtLeast(16)),
                    softWrap = true,
                    maxLines = (outerHeightPx / minFloorPx.coerceAtLeast(8f)).toInt().coerceAtLeast(1),
                )
                val lastBot = if (testMeasure.lineCount > 0) ceil(testMeasure.getLineBottom(testMeasure.lineCount - 1)).toInt() else testMeasure.size.height
                if (testMeasure.hasVisualOverflow || testMeasure.didOverflowHeight || lastBot > outerHeightPx) {
                    val inspectorChip = subcompose("label_inspector") {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.68f),
                            modifier = Modifier
                                .clickable { onLongClick?.invoke() ?: run { showFullTextDialog = true } },
                        ) {
                            Text(
                                text = "Aa",
                                color = Color.White,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }[0].measure(Constraints(maxWidth = outerWidthPx.coerceAtLeast(24), maxHeight = outerHeightPx.coerceAtLeast(20)))
                    return@SubcomposeLayout layout(outerWidthPx, outerHeightPx) {
                        inspectorChip.placeRelative(
                            x = (outerWidthPx - inspectorChip.width).coerceAtLeast(0),
                            y = (outerHeightPx - inspectorChip.height).coerceAtLeast(0),
                        )
                    }
                }
            }

            // EXPERIMENTAL (cronos-exp): why the contour path did not produce the final placement (debug dump only)
            var dbgContourFail: String? = when {
                block.layoutCustomized -> "notAttempted:customized"
                rotation != 0f -> "notAttempted:rotated"
                outerWidthPx <= 8 || outerHeightPx <= 8 -> "notAttempted:tooSmall"
                else -> null
            }
            var dbgContourLast: BalloonTextShaper.ShapedResult? = null
            var dbgContourPasses = 0

            if (canUseShapedLayout) {
                val isOutlinedText = (!block.balloonDetected && (!block.aotPatchBase64.isNullOrBlank() || block.backgroundColor == null)) || outlineColor != null
                fun measureContourLineHeight(fontPx: Float, nominalLh: Float): Float {
                    val candidateSp = (fontPx / scalePx).coerceAtLeast(2f)
                    val strokeExtraPx = if (isOutlinedText) {
                        with(density) { (candidateSp * 0.22f).coerceIn(2.0f, 6.0f).sp.toPx() }
                    } else {
                        0f
                    }
                    val measured = textMeasurer.measure(
                        text = "ÁÉÃÇÉÔÓgpqy|",
                        style = translationTextStyle(baseTextStyle, candidateSp.roundToInt().coerceAtLeast(2), fontFamily)
                            .copy(
                                fontSize = candidateSp.sp,
                                lineHeight = (nominalLh / scalePx).sp,
                                fontWeight = typeWeight,
                                fontStyle = typeStyle,
                            ),
                        softWrap = false,
                        maxLines = 1,
                    )
                    val visualHeight = if (measured.lineCount > 0) {
                        ceil(measured.getLineBottom(0) - measured.getLineTop(0)).toFloat()
                    } else {
                        measured.size.height.toFloat()
                    }
                    return maxOf(nominalLh, measured.size.height.toFloat(), visualHeight) + strokeExtraPx
                }

                fun measureShapedWidth(sample: String, fontPx: Float): Float {
                    val candidateSp = (fontPx / scalePx).coerceAtLeast(2f)
                    val strokeExtraPx = if (isOutlinedText) {
                        with(density) { (candidateSp * 0.22f).coerceIn(2.0f, 6.0f).sp.toPx() }
                    } else {
                        0f
                    }
                    val measured = textMeasurer.measure(
                        text = sample,
                        style = translationTextStyle(baseTextStyle, candidateSp.roundToInt().coerceAtLeast(2), fontFamily)
                            .copy(fontSize = candidateSp.sp, fontWeight = typeWeight, fontStyle = typeStyle),
                        softWrap = false,
                        maxLines = 1,
                    )
                    val renderedLineW = if (measured.lineCount > 0) {
                        ceil(measured.getLineRight(0) - measured.getLineLeft(0))
                    } else {
                        0f
                    }
                    // Fork: 6% safety: the drawn line came out wider than measured and lost its edge letters
                    return maxOf(measured.size.width.toFloat(), renderedLineW) * (if (expMargin) 1.02f else SHAPED_WIDTH_SAFETY) + strokeExtraPx
                }

                val safeHorizontalPaddingPx = if (hasRealContour && expMargin) {
                    maxOf(outerWidthPx * 0.02f, 3f) // EXP: the contour already carries two insets from the geometry
                } else if (hasRealContour) {
                    maxOf(outerWidthPx * 0.06f, 6f)
                } else {
                    maxOf(outerWidthPx * 0.04f, 4f)
                }

                fun solveContour(
                    minFloorSp: Float,
                    maxCeilingSp: Float = fontSizeCeiling * scalePx,
                    allowWordSplit: Boolean = true,
                ) = BalloonTextShaper.solve(
                    text = cleanText,
                    boxWidthPx = outerWidthPx.toFloat(),
                    boxHeightPx = outerHeightPx.toFloat(),
                    contourLeftFractions = shapingLeftFracs,
                    contourRightFractions = shapingRightFracs,
                    minFontSizePx = minFloorSp.coerceAtMost(maxCeilingSp),
                    maxFontSizePx = maxCeilingSp,
                    lineHeightMultiplier = if (block.regionType == TranslationBlock.REGION_TYPE_SHOUT) 1.12f else TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER,
                    horizontalPaddingPx = safeHorizontalPaddingPx,
                    measureLineHeight = ::measureContourLineHeight,
                    measureWidth = ::measureShapedWidth,
                    allowWordSplit = allowWordSplit,
                    anchorYFraction = if (expAnchor && hasRealContour && region.height > 1f) {
                        ((block.y + block.height / 2f) - region.y) / region.height
                    } else {
                        null
                    },
                )

                val sizeKey = (outerWidthPx.toLong() shl 32) or (outerHeightPx.toLong() and 0xffffffffL)
                var shaped = shaperCache.getOrPut(sizeKey) {
                    // Fork: whole words first (shrinking down to a small font), split words only as a last resort
                    val fits = { r: BalloonTextShaper.ShapedResult ->
                        TranslationBlockFitGuard.verifyResultFitsWithoutClipping(r, outerHeightPx.toFloat())
                    }
                    solveContour(MIN_READABLE_FONT_SIZE_SP * scalePx, allowWordSplit = false).takeIf(fits)
                        ?: solveContour(SMALL_WHOLE_WORD_FONT_SIZE_SP * scalePx, allowWordSplit = false).takeIf(fits)
                        ?: solveContour(EMERGENCY_MIN_FONT_SIZE_SP * scalePx)
                }

                val dbgSolverFits = TranslationBlockFitGuard.verifyResultFitsWithoutClipping(shaped, outerHeightPx.toFloat())
                if (dbgSolverFits) {
                    var shapedSp = (shaped.fontSizePx / scalePx).coerceAtLeast(2f)
                    var lineHeightSp = (shaped.lineHeightPx / scalePx).coerceAtLeast(2f)
                    var passIdx = 0
                    var finalPlaceable: androidx.compose.ui.layout.Placeable? = null
                    while (passIdx < 4) {
                        val currentLines = shaped.lines
                        val currentYOff = shaped.yOffsetPx
                        val currentLineHPx = shaped.lineHeightPx
                        val placeable = subcompose("shaped_$passIdx") {
                            ShapedContourLines(
                                lines = currentLines,
                                leftFracs = shapingLeftFracs,
                                rightFracs = shapingRightFracs,
                                outerWidthPx = outerWidthPx,
                                outerHeightPx = outerHeightPx,
                                yOffsetPx = currentYOff,
                                lineHeightPx = currentLineHPx,
                                fontSizeSp = shapedSp,
                                lineHeightSp = lineHeightSp,
                                fontFamily = fontFamily,
                                fontWeight = typeWeight,
                                fontStyle = typeStyle,
                                color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
                                outlined = isOutlinedText,
                                outlineColor = outlineColor,
                                brush = inkBrush,
                                matchedOutlinePx = matchedOutlinePx,
                                sourceFontPx = sourceFontPx,
                                anchorXFraction = expAnchorXPx.takeIf { hasRealContour },
                            )
                        }[0].measure(Constraints(maxWidth = outerWidthPx))
                        if (placeable.height <= outerHeightPx && placeable.width <= outerWidthPx) {
                            finalPlaceable = placeable
                            break
                        }
                        if (shapedSp <= EMERGENCY_MIN_FONT_SIZE_SP.toFloat()) {
                            break
                        }
                        shapedSp = (shapedSp - 0.8f).coerceAtLeast(EMERGENCY_MIN_FONT_SIZE_SP.toFloat())
                        shaped = solveContour(
                            minFloorSp = EMERGENCY_MIN_FONT_SIZE_SP * scalePx,
                            maxCeilingSp = shapedSp * scalePx,
                        )
                        shapedSp = (shaped.fontSizePx / scalePx).coerceAtLeast(2f)
                        lineHeightSp = (shaped.lineHeightPx / scalePx).coerceAtLeast(2f)
                        passIdx++
                    }
                    dbgContourPasses = passIdx

                    if (finalPlaceable != null) {
                        val maxPlaceableY = (outerHeightPx - finalPlaceable.height).coerceAtLeast(0)
                        val placedY = if (hasRealContour) {
                            shaped.yOffsetPx.roundToInt().coerceIn(0, maxPlaceableY)
                        } else {
                            maxPlaceableY / 2
                        }
                        if (CronosFitLog.enabled) {
                            val logShaped = shaped
                            val logSp = shapedSp
                            val logLhSp = lineHeightSp
                            val columnH = finalPlaceable.height
                            CronosFitLog.logIfChanged(
                                fitLogMemo,
                                "contour|$outerWidthPx|$outerHeightPx|$placedY|$columnH|${logShaped.fontSizePx}|$logSp|" +
                                    "$logLhSp|${logShaped.lines}|$region|$scaleFactor|${cleanText.hashCode()}|$passIdx",
                            ) {
                                cronosFitBase("contour", block, region, regionFromOverride, acrossSlices, scaleFactor, pageWidth, pageHeight, debugPageInfo, debugBlockIndex, cleanText, density).apply {
                                    put("outer", listOf(outerWidthPx, outerHeightPx))
                                    put(
                                        "contour",
                                        linkedMapOf(
                                            "real" to hasRealContour,
                                            "fromOverride" to contourFromOverride,
                                            "L" to CronosFitLog.fracs(shapingLeftFracs),
                                            "R" to CronosFitLog.fracs(shapingRightFracs),
                                        ),
                                    )
                                    put(
                                        "res",
                                        linkedMapOf(
                                            "fontSp" to CronosFitLog.n3(logSp),
                                            "fontPx" to with(density) { logSp.sp.toPx() },
                                            "fontPxSolver" to logShaped.fontSizePx,
                                            "lhSp" to CronosFitLog.n3(logLhSp),
                                            "lhPx" to with(density) { logLhSp.sp.toPx() },
                                            "lhPxSolver" to logShaped.lineHeightPx,
                                            "yOffPx" to logShaped.yOffsetPx,
                                            "placedY" to placedY,
                                            "columnH" to columnH,
                                            "passes" to passIdx,
                                            "hPadPx" to safeHorizontalPaddingPx,
                                            "outlined" to isOutlinedText,
                                            "fitsInside" to logShaped.fitsInside,
                                            "maxLineWSolver" to logShaped.maxLineWidthUsedPx,
                                            "lines" to cronosFitContourLines(
                                                textMeasurer = textMeasurer,
                                                style = cronosFitContourStyle(baseTextStyle, logSp, logLhSp, fontFamily, typeWeight, typeStyle),
                                                lines = logShaped.lines,
                                                leftFracs = shapingLeftFracs,
                                                rightFracs = shapingRightFracs,
                                                outerW = outerWidthPx,
                                                outerH = outerHeightPx,
                                                yOffsetPx = logShaped.yOffsetPx,
                                                lineHeightPx = logShaped.lineHeightPx,
                                                placedY = placedY,
                                                regionX = region.x,
                                                regionY = region.y,
                                                horizontalPaddingPx = safeHorizontalPaddingPx,
                                                solverWidth = { measureShapedWidth(it, logShaped.fontSizePx) },
                                                anchorXFraction = expAnchorXPx.takeIf { hasRealContour },
                                            ),
                                        ),
                                    )
                                }
                            }
                        }
                        return@SubcomposeLayout layout(outerWidthPx, outerHeightPx) {
                            finalPlaceable.placeRelative(x = 0, y = placedY)
                        }
                    }
                }

                dbgContourLast = shaped
                if (dbgContourFail == null) dbgContourFail = if (dbgSolverFits) "measuredTooTall" else "solverDidNotFit"

                // Fork: the balloon shape left no room; fit the text in the plain box below instead of a badge.
            }

            var fitted: FittedTranslationText? = null
            var splitWordFallback: FittedTranslationText? = null
            var readableFloorFallback: FittedTranslationText? = null
            val profiles = TranslationFitPolicy.progressiveProfiles(block)
            // EXPERIMENTAL (cronos-exp): which profile produced the result (debug dump only)
            var dbgFittedIdx = -1
            var dbgSplitIdx = -1
            var dbgFloorIdx = -1
            var dbgBoxStage = "fit"
            for ((dbgProfileIdx, profile) in profiles.withIndex()) {
                if (fitted != null) break
                val envelopeWidthPx = (outerWidthPx * wallW * profile.widthRatio).toInt().coerceAtLeast(1)
                val envelopeHeightPx = (outerHeightPx * wallH * profile.heightRatio).toInt().coerceAtLeast(1)
                val rotationScale = TranslationRotationFit.scaleToFit(
                    outerWidth = envelopeWidthPx.toFloat(),
                    outerHeight = envelopeHeightPx.toFloat(),
                    contentWidth = envelopeWidthPx.toFloat(),
                    contentHeight = envelopeHeightPx.toFloat(),
                    angleDegrees = rotation,
                )
                val innerWidthPx = ((envelopeWidthPx * rotationScale).toInt() - 1).coerceAtLeast(1)
                val innerHeightPx = (envelopeHeightPx * rotationScale).toInt().coerceAtLeast(1)
                val minimum = profile.minimumFontSizeSp.coerceAtMost(fontSizeCeiling)
                val selection = TranslationTextFit.select(
                    minimum = minimum,
                    maximum = fontSizeCeiling,
                ) { candidate ->
                    val paragraph = textMeasurer.measure(
                        text = cleanText,
                        style = translationTextStyle(baseTextStyle, candidate, fontFamily),
                        constraints = Constraints(minWidth = innerWidthPx, maxWidth = innerWidthPx),
                        softWrap = true,
                        overflow = TextOverflow.Clip,
                    )
                    val lastLineBottom = if (paragraph.lineCount > 0) {
                        ceil(paragraph.getLineBottom(paragraph.lineCount - 1)).toInt()
                    } else {
                        paragraph.size.height
                    }
                    TranslationTextFit.Measurement(
                        fits = !paragraph.hasVisualOverflow &&
                            !paragraph.didOverflowHeight &&
                            !paragraph.didOverflowWidth &&
                            lastLineBottom <= innerHeightPx,
                        keepsWords = TranslationTextFit.keepsWords(
                            cleanText,
                            (0 until paragraph.lineCount - 1).map { paragraph.getLineEnd(it, visibleEnd = true) },
                        ),
                    )
                }
                val candidate = FittedTranslationText(innerWidthPx, innerHeightPx, selection.fontSizeSp)
                if (selection.fits && selection.keepsWords) {
                    fitted = candidate
                    dbgFittedIdx = dbgProfileIdx
                } else if (selection.fits) {
                    // Try the remaining existing safe envelopes before accepting
                    // an emergency word split; retain the original fitting fallback.
                    if (splitWordFallback == null) {
                        splitWordFallback = candidate
                        dbgSplitIdx = dbgProfileIdx
                    }
                } else {
                    readableFloorFallback = candidate
                    dbgFloorIdx = dbgProfileIdx
                }
            }

            var rectOverflow = false
            val selected = fitted ?: splitWordFallback ?: run {
                val floorFallback = requireNotNull(readableFloorFallback)
                val emergencyMax = (floorFallback.fontSizeSp - 1).coerceAtLeast(EMERGENCY_MIN_FONT_SIZE_SP)
                val widestProfile = profiles.last()
                val envelopeWidthPx = (outerWidthPx * wallW * widestProfile.widthRatio).toInt().coerceAtLeast(1)
                val envelopeHeightPx = (outerHeightPx * wallH * widestProfile.heightRatio).toInt().coerceAtLeast(1)
                val rotationScale = TranslationRotationFit.scaleToFit(
                    outerWidth = envelopeWidthPx.toFloat(),
                    outerHeight = envelopeHeightPx.toFloat(),
                    contentWidth = envelopeWidthPx.toFloat(),
                    contentHeight = envelopeHeightPx.toFloat(),
                    angleDegrees = rotation,
                )
                val innerWidthPx = ((envelopeWidthPx * rotationScale).toInt() - 1).coerceAtLeast(1)
                val innerHeightPx = (envelopeHeightPx * rotationScale).toInt().coerceAtLeast(1)
                val emergencySelection = TranslationTextFit.select(
                    minimum = EMERGENCY_MIN_FONT_SIZE_SP,
                    maximum = emergencyMax,
                ) { candidate ->
                    val paragraph = textMeasurer.measure(
                        text = cleanText,
                        style = translationTextStyle(baseTextStyle, candidate, fontFamily),
                        constraints = Constraints(minWidth = innerWidthPx, maxWidth = innerWidthPx),
                        softWrap = true,
                        overflow = TextOverflow.Clip,
                    )
                    val lastLineBottom = if (paragraph.lineCount > 0) {
                        ceil(paragraph.getLineBottom(paragraph.lineCount - 1)).toInt()
                    } else {
                        paragraph.size.height
                    }
                    TranslationTextFit.Measurement(
                        fits = !paragraph.hasVisualOverflow &&
                            !paragraph.didOverflowHeight &&
                            !paragraph.didOverflowWidth &&
                            lastLineBottom <= innerHeightPx,
                        keepsWords = TranslationTextFit.keepsWords(
                            cleanText,
                            (0 until paragraph.lineCount - 1).map { paragraph.getLineEnd(it, visibleEnd = true) },
                        ),
                    )
                }
                if (emergencySelection.fits) {
                    dbgBoxStage = "emergency"
                    FittedTranslationText(innerWidthPx, innerHeightPx, emergencySelection.fontSizeSp)
                } else {
                    dbgBoxStage = "tiny"
                    // Fork: keep shrinking (the reader can zoom in) rather than leaving the original text.
                    val tinySelection = TranslationTextFit.select(
                        minimum = TINY_FONT_SIZE_SP,
                        maximum = EMERGENCY_MIN_FONT_SIZE_SP,
                    ) { candidate ->
                        val paragraph = textMeasurer.measure(
                            text = cleanText,
                            style = translationTextStyle(baseTextStyle, candidate, fontFamily),
                            constraints = Constraints(minWidth = innerWidthPx, maxWidth = innerWidthPx),
                            softWrap = true,
                            overflow = TextOverflow.Clip,
                        )
                        val lastLineBottom = if (paragraph.lineCount > 0) {
                            ceil(paragraph.getLineBottom(paragraph.lineCount - 1)).toInt()
                        } else {
                            paragraph.size.height
                        }
                        TranslationTextFit.Measurement(
                            fits = !paragraph.didOverflowWidth && lastLineBottom <= innerHeightPx,
                            keepsWords = true,
                        )
                    }
                    FittedTranslationText(innerWidthPx, innerHeightPx, tinySelection.fontSizeSp)
                }
            }
            if (rectOverflow && !block.layoutCustomized) {
                val inspectorChip = subcompose("rect_preserve_inspector") {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        modifier = Modifier
                            .clickable { onLongClick?.invoke() ?: run { showFullTextDialog = true } },
                    ) {
                        Text(
                            text = "Aa",
                            color = Color.White,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }[0].measure(Constraints(maxWidth = outerWidthPx.coerceAtLeast(24), maxHeight = outerHeightPx.coerceAtLeast(20)))
                return@SubcomposeLayout layout(outerWidthPx, outerHeightPx) {
                    inspectorChip.placeRelative(
                        x = (outerWidthPx - inspectorChip.width).coerceAtLeast(0),
                        y = (outerHeightPx - inspectorChip.height).coerceAtLeast(0),
                    )
                }
            }
            val innerWidth = with(density) { (selected.widthPx / density.density).dp }

            var finalFontSp = selected.fontSizeSp
            var placeable = subcompose("final_0") {
                Box(
                    modifier = Modifier.requiredSize(width, height),
                    contentAlignment = boxAlignment,
                ) {
                    TranslationText(
                        text = cleanText,
                        fontSizeSp = finalFontSp,
                        fontFamily = fontFamily,
                        color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
                        width = innerWidth,
                        outlined = (!block.balloonDetected && (!block.aotPatchBase64.isNullOrBlank() || block.backgroundColor == null)) || outlineColor != null,
                        outlineColor = outlineColor,
                        brush = inkBrush,
                        matchedOutlinePx = matchedOutlinePx,
                        sourceFontPx = sourceFontPx,
                        modifier = Modifier.rotate(rotation),
                    )
                    if (rectOverflow) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.72f),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 2.dp)
                                .clickable {
                                    onLongClick?.invoke() ?: run { showFullTextDialog = true }
                                },
                        ) {
                            Text(
                                text = "•••",
                                color = Color.White,
                                fontSize = 9.sp,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }[0].measure(Constraints(maxWidth = outerWidthPx, maxHeight = outerHeightPx))
            var stepAttempt = 1
            while (placeable.height > outerHeightPx && finalFontSp > TINY_FONT_SIZE_SP && stepAttempt <= 4) {
                finalFontSp = (finalFontSp - 1).coerceAtLeast(TINY_FONT_SIZE_SP)
                placeable = subcompose("final_$stepAttempt") {
                    Box(
                        modifier = Modifier.requiredSize(width, height),
                        contentAlignment = boxAlignment,
                    ) {
                        TranslationText(
                            text = cleanText,
                            fontSizeSp = finalFontSp,
                            fontFamily = fontFamily,
                            color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
                            width = innerWidth,
                            outlined = (!block.balloonDetected && (!block.aotPatchBase64.isNullOrBlank() || block.backgroundColor == null)) || outlineColor != null,
                            outlineColor = outlineColor,
                            brush = inkBrush,
                            matchedOutlinePx = matchedOutlinePx,
                            sourceFontPx = sourceFontPx,
                            modifier = Modifier.rotate(rotation),
                        )
                    }
                }[0].measure(Constraints(maxWidth = outerWidthPx, maxHeight = outerHeightPx))
                stepAttempt++
            }

            if (CronosFitLog.enabled) {
                val boxStage = when {
                    fitted != null -> "fit"
                    splitWordFallback != null -> "splitWord"
                    else -> dbgBoxStage
                }
                val boxProfileIdx = when (boxStage) {
                    "fit" -> dbgFittedIdx
                    "splitWord" -> dbgSplitIdx
                    else -> profiles.lastIndex
                }
                CronosFitLog.logIfChanged(
                    fitLogMemo,
                    "box|$boxStage|$boxProfileIdx|$finalFontSp|${selected.widthPx}|${selected.heightPx}|$outerWidthPx|" +
                        "$outerHeightPx|$region|$scaleFactor|${cleanText.hashCode()}|$dbgContourFail|$rotation",
                ) {
                    val (textBox, boxLines, boxLayout) = cronosFitBoxLines(
                        textMeasurer = textMeasurer,
                        style = translationTextStyle(baseTextStyle, finalFontSp, fontFamily),
                        text = cleanText,
                        innerW = selected.widthPx,
                        outerW = outerWidthPx,
                        outerH = outerHeightPx,
                        regionX = region.x,
                        regionY = region.y,
                    )
                    val profile = profiles.getOrNull(boxProfileIdx)
                    cronosFitBase("box", block, region, regionFromOverride, acrossSlices, scaleFactor, pageWidth, pageHeight, debugPageInfo, debugBlockIndex, cleanText, density).apply {
                        put("outer", listOf(outerWidthPx, outerHeightPx))
                        put(
                            "contour",
                            linkedMapOf(
                                "real" to hasRealContour,
                                "fromOverride" to contourFromOverride,
                                "L" to CronosFitLog.fracs(shapingLeftFracs),
                                "R" to CronosFitLog.fracs(shapingRightFracs),
                            ),
                        )
                        put(
                            "box",
                            linkedMapOf(
                                "stage" to boxStage,
                                "profileIdx" to boxProfileIdx,
                                "profile" to profile?.let {
                                    listOf(CronosFitLog.n3(it.widthRatio), CronosFitLog.n3(it.heightRatio), it.minimumFontSizeSp)
                                },
                                "fitIdx" to dbgFittedIdx,
                                "splitIdx" to dbgSplitIdx,
                                "floorIdx" to dbgFloorIdx,
                                "afterContour" to canUseShapedLayout,
                                "contourFail" to dbgContourFail,
                                "contourPasses" to dbgContourPasses,
                                "contourLast" to dbgContourLast?.let {
                                    linkedMapOf(
                                        "fontPx" to it.fontSizePx,
                                        "lhPx" to it.lineHeightPx,
                                        "yOffPx" to it.yOffsetPx,
                                        "nLines" to it.lines.size,
                                        "fitsInside" to it.fitsInside,
                                        "overflowInspector" to it.overflowRequiresInspector,
                                    )
                                },
                            ),
                        )
                        put(
                            "res",
                            linkedMapOf(
                                "fontSp" to finalFontSp,
                                "fontSpSelected" to selected.fontSizeSp,
                                "stepDowns" to (stepAttempt - 1),
                                "fontPx" to with(density) { finalFontSp.sp.toPx() },
                                "lhPx" to with(density) { (finalFontSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp.toPx() },
                                "innerW" to selected.widthPx,
                                "innerH" to selected.heightPx,
                                "rot" to rotation,
                                "outlined" to ((!block.balloonDetected && (!block.aotPatchBase64.isNullOrBlank() || block.backgroundColor == null)) || outlineColor != null),
                                "textBox" to textBox,
                                "overflowH" to boxLayout.didOverflowHeight,
                                "visualOverflow" to boxLayout.hasVisualOverflow,
                                "lines" to boxLines,
                            ),
                        )
                    }
                }
            }

            layout(outerWidthPx, outerHeightPx) {
                placeable.placeRelative(x = 0, y = 0)
            }
        }
    }
}

@Composable
private fun ShapedContourLines(
    lines: List<String>,
    leftFracs: List<Float>,
    rightFracs: List<Float>,
    outerWidthPx: Int,
    outerHeightPx: Int,
    yOffsetPx: Float,
    lineHeightPx: Float,
    fontSizeSp: Float,
    lineHeightSp: Float,
    fontFamily: FontFamily,
    fontWeight: FontWeight,
    fontStyle: FontStyle,
    color: Color,
    outlined: Boolean,
    outlineColor: Color? = null,
    brush: Brush? = null,
    matchedOutlinePx: Float? = null,
    sourceFontPx: Float = 0f,
    anchorXFraction: Float? = null,
) {
    val density = LocalDensity.current
    val outerWidthDp = with(density) { outerWidthPx.toDp() }
    val baseStyle = translationTextStyle(LocalTextStyle.current, fontSizeSp.roundToInt().coerceAtLeast(2), fontFamily)
        .copy(
            fontSize = fontSizeSp.sp,
            lineHeight = lineHeightSp.sp,
            fontWeight = fontWeight,
            fontStyle = fontStyle,
        )
    val luminance = 0.299f * color.red + 0.587f * color.green + 0.114f * color.blue
    val strokeColor = outlineColor ?: if (luminance < 0.5f) Color.White else Color.Black
    val strokeWidthPx = with(density) {
        // Fork: "blend lettering": outline as thick as the original's, within the room the fit reserved for it
        LetteringBlendMath.matchedOutlineStrokePx(
            contornoPx = matchedOutlinePx,
            fontPx = fontSizeSp.sp.toPx(),
            sourceFontPx = sourceFontPx,
            minPx = (fontSizeSp * 0.10f).coerceAtLeast(1.2f).sp.toPx(),
            maxPx = (fontSizeSp * 0.22f).coerceIn(2.0f, 6.0f).sp.toPx(),
        ) ?: (fontSizeSp * 0.16f).coerceIn(1.6f, 4.5f).sp.toPx()
    }
    val safeHeight = outerHeightPx.coerceAtLeast(1).toFloat()
    val startY = yOffsetPx.coerceIn(0f, (safeHeight - lines.size * lineHeightPx).coerceAtLeast(0f))

    Column(
        modifier = Modifier.width(outerWidthDp),
        horizontalAlignment = Alignment.Start,
    ) {
        lines.forEachIndexed { idx, line ->
            val yTopFrac = ((startY + idx * lineHeightPx) / safeHeight).coerceIn(0f, 1f)
            val yBotFrac = ((startY + (idx + 1) * lineHeightPx) / safeHeight).coerceIn(0f, 1f)
            val slice = BalloonTextShaper.bandSpan(leftFracs, rightFracs, yTopFrac, yBotFrac)
            val sliceLeftDp = with(density) { (outerWidthPx * slice.leftFraction).toDp() }
            val sliceWidthDp = with(density) { (outerWidthPx * slice.widthFraction).coerceAtLeast(4f).toDp() }
            val anchorInBandPx = anchorXFraction?.let { it * outerWidthPx - outerWidthPx * slice.leftFraction }
            Box(
                modifier = Modifier
                    .offset(x = sliceLeftDp)
                    .width(sliceWidthDp),
                contentAlignment = if (anchorInBandPx == null) {
                    Alignment.Center
                } else {
                    Alignment { size, space, _ ->
                        val x = if (size.width >= space.width) {
                            (space.width - size.width) / 2
                        } else {
                            (anchorInBandPx - size.width / 2f).roundToInt().coerceIn(0, space.width - size.width)
                        }
                        IntOffset(x, (space.height - size.height) / 2)
                    }
                },
            ) {
                if (outlined) {
                    Text(
                        text = line,
                        color = strokeColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Visible,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.wrapContentWidth(unbounded = true),
                        style = baseStyle.copy(
                            drawStyle = Stroke(width = strokeWidthPx, join = StrokeJoin.Round),
                        ),
                    )
                }
                // Fork: a line a little wider than its band spills evenly instead of losing its edge letters
                Text(
                    text = line,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.wrapContentWidth(unbounded = true),
                    // a brush in the style wins over the flat color
                    style = if (brush != null) baseStyle.copy(brush = brush) else baseStyle,
                )
            }
        }
    }
}

@Composable
private fun TranslationText(
    text: String,
    fontSizeSp: Int,
    fontFamily: FontFamily,
    color: Color,
    width: Dp,
    outlined: Boolean = false,
    outlineColor: Color? = null,
    brush: Brush? = null,
    matchedOutlinePx: Float? = null,
    sourceFontPx: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val style = translationTextStyle(LocalTextStyle.current, fontSizeSp, fontFamily)
    // Fork: gradient lettering; a brush in the style wins over the flat color (the outline pass keeps its color)
    val fillStyle = if (brush != null) style.copy(brush = brush) else style
    if (outlined) {
        val density = LocalDensity.current
        val strokeWidthPx = with(density) {
            LetteringBlendMath.matchedOutlineStrokePx(
                contornoPx = matchedOutlinePx,
                fontPx = fontSizeSp.sp.toPx(),
                sourceFontPx = sourceFontPx,
                minPx = (fontSizeSp * 0.10f).coerceAtLeast(1.2f).sp.toPx(),
                maxPx = (fontSizeSp * 0.22f).coerceIn(2.0f, 6.0f).sp.toPx(),
            ) ?: (fontSizeSp * 0.16f).coerceIn(1.8f, 4.8f).sp.toPx()
        }
        val luminance = 0.299f * color.red + 0.587f * color.green + 0.114f * color.blue
        val strokeColor = outlineColor ?: if (luminance < 0.5f) Color.White else Color.Black
        Box(modifier = modifier.width(width), contentAlignment = Alignment.Center) {
            Text(
                text = text,
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
                fontFamily = fontFamily,
                color = strokeColor,
                softWrap = true,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center,
                style = style.copy(
                    drawStyle = Stroke(
                        width = strokeWidthPx,
                        join = StrokeJoin.Round,
                    ),
                ),
                modifier = Modifier.width(width),
            )
            Text(
                text = text,
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
                fontFamily = fontFamily,
                color = color,
                softWrap = true,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center,
                style = fillStyle,
                modifier = Modifier.width(width),
            )
        }
    } else {
        Text(
            text = text,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
            fontFamily = fontFamily,
            color = color,
            softWrap = true,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center,
            style = fillStyle,
            modifier = modifier.width(width),
        )
    }
}

private fun inkLuma(c: Int): Float =
    (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f

/**
 * Fork: the server measures an outline from the letter edges; a scan's grey anti-aliasing or a white letter's
 * own edge came back as an "outline" and was drawn thick around the translation, making it unreadable.
 * Kept only when it differs clearly from the letter and the letter alone would not stand out.
 */
internal fun usefulOutline(block: TranslationBlock, outline: Int): Boolean {
    val fg = inkLuma(block.foregroundColor ?: 0xFF000000.toInt())
    if (kotlin.math.abs(inkLuma(outline) - fg) < 0.4f) return false
    val bg = block.backgroundColor ?: return true
    return !(block.balloonDetected && kotlin.math.abs(inkLuma(bg) - fg) >= 0.45f)
}

internal fun translationTextStyle(base: TextStyle, fontSizeSp: Int, fontFamily: FontFamily): TextStyle = base.copy(
    fontSize = fontSizeSp.sp,
    lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
    fontFamily = fontFamily,
    textAlign = TextAlign.Center,
    lineBreak = LineBreak.Paragraph,
    hyphens = Hyphens.Auto,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    ),
)

private data class FittedTranslationText(
    val widthPx: Int,
    val heightPx: Int,
    val fontSizeSp: Int,
)

private const val MAX_FONT_SIZE_SP = 48
private const val ABSOLUTE_MIN_FONT_SIZE_SP = 6
private const val MIN_READABLE_FONT_SIZE_SP = 7
private const val EMERGENCY_MIN_FONT_SIZE_SP = 5
private const val SHAPED_WIDTH_SAFETY = 1.06f
private const val TINY_FONT_SIZE_SP = 3
private const val SMALL_WHOLE_WORD_FONT_SIZE_SP = 4
private const val SOURCE_FONT_SIZE_MULTIPLIER = 1.45f

/**
 * Fork: sentence lettered sideways along the page edge. Drawn as one rotated line over the erased strip,
 * as thick as the original letters and shrunk only if it would not fit the strip's length.
 */
@Composable
private fun SidewaysLine(
    block: TranslationBlock,
    scaleFactor: Float,
    pageWidth: Float,
    pageHeight: Float,
    fontFamily: FontFamily,
    modifier: Modifier,
    debugPageInfo: CronosFitPageInfo? = null,
    debugBlockIndex: Int = -1,
) {
    val text = normalizeTranslationText(block.translation).lines().joinToString(" ")
    val fitLogMemo = remember { CronosFitLogMemo() }
    if (text.isEmpty()) return
    val region = block.resolvedLayoutRegion(pageWidth, pageHeight)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val thickPx = minOf(region.width, block.width * 1.2f) * scaleFactor
    val longPx = region.height * scaleFactor
    val baseSp = with(density) { (thickPx * 0.62f).toSp() }
    val style = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
        fontSize = baseSp,
    )
    val lineWidth = remember(text, baseSp, fontFamily) {
        measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toFloat()
    }
    val fit = (longPx * 0.96f / lineWidth.coerceAtLeast(1f)).coerceAtMost(1f)
    if (CronosFitLog.enabled) {
        // EXPERIMENTAL (cronos-exp): one rotated line (+90 deg, clockwise) centred in the strip box.
        // The Box is NOT scaled by graphicsLayer here: its coordinates are parent px = page px * scaleFactor.
        CronosFitLog.logIfChanged(fitLogMemo, "sideways|$text|$region|$scaleFactor|$baseSp|$fit") {
            val sideStyle = style.copy(fontSize = baseSp * fit, textAlign = TextAlign.Center)
            val longW = longPx.roundToInt()
            val r = measurer.measure(
                text = text,
                style = sideStyle,
                softWrap = false,
                maxLines = 1,
                constraints = Constraints.fixedWidth(longW.coerceAtLeast(0)),
            )
            val s = scaleFactor.takeIf { it > 0f } ?: 1f
            val boxW = (region.width * scaleFactor)
            val cx = (region.x * scaleFactor).roundToInt() + boxW / 2f
            val cy = (region.y * scaleFactor).roundToInt() + longPx / 2f
            val h = r.size.height.toFloat()
            val w = r.size.width.toFloat()
            val l = if (r.lineCount > 0) r.getLineLeft(0) else 0f
            val rr = if (r.lineCount > 0) r.getLineRight(0) else w
            val top = if (r.lineCount > 0) r.getLineTop(0) else 0f
            val bot = if (r.lineCount > 0) r.getLineBottom(0) else h
            val line = linkedMapOf<String, Any?>(
                "s" to text,
                "w" to (rr - l) / s,
                "x0" to (cx - (bot - h / 2f)) / s,
                "x1" to (cx - (top - h / 2f)) / s,
                "y0" to (cy + (l - w / 2f)) / s,
                "y1" to (cy + (rr - w / 2f)) / s,
            )
            cronosFitBase(
                "sideways", block, region, false, false, scaleFactor, pageWidth, pageHeight,
                debugPageInfo, debugBlockIndex, text, density,
            ).apply {
                put(
                    "res",
                    linkedMapOf(
                        "fontSp" to CronosFitLog.n3((baseSp * fit).value),
                        "fontPx" to with(density) { (baseSp * fit).toPx() },
                        "fontPxPage" to with(density) { (baseSp * fit).toPx() } / s,
                        "fit" to CronosFitLog.n3(fit),
                        "rot" to 90f,
                        "overflowW" to r.didOverflowWidth,
                        "lines" to listOf(line),
                    ),
                )
            }
        }
    }
    Box(
        modifier = modifier
            .offset((region.x * scaleFactor).pxToDp(), (region.y * scaleFactor).pxToDp())
            .requiredSize((region.width * scaleFactor).pxToDp(), longPx.pxToDp()),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = style.copy(fontSize = baseSp * fit),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.requiredWidth(longPx.pxToDp()).rotate(90f),
            textAlign = TextAlign.Center,
        )
    }
}

/** Lettering drawn on the art (no balloon): the translation stays about as big as the original letters. */
private const val ART_FONT_SIZE_MULTIPLIER = 1.15f

/**
 * Fork: stylized sound effect/logo kept as drawn; its translation goes in a small translucent tag just
 * under it (above it when it sits at the bottom of the page), like scanlation translator notes.
 */
@Composable
private fun StylizedCaption(
    block: TranslationBlock,
    scaleFactor: Float,
    pageHeight: Float,
    modifier: Modifier,
    pageWidth: Float = 0f,
    debugPageInfo: CronosFitPageInfo? = null,
    debugBlockIndex: Int = -1,
) {
    val text = normalizeTranslationText(block.translation)
    val fitLogMemo = remember { CronosFitLogMemo() }
    val captionMeasurer = if (CronosFitLog.enabled) rememberTextMeasurer() else null
    val captionBaseStyle = LocalTextStyle.current
    val captionDensity = LocalDensity.current
    if (text.isEmpty()) return
    val nearBottom = block.y + block.height + 40f > pageHeight
    val anchorY = if (nearBottom) (block.y - 28f).coerceAtLeast(0f) else block.y + block.height + 2f
    if (CronosFitLog.enabled && captionMeasurer != null) {
        // EXPERIMENTAL (cronos-exp): translucent tag (Surface + 6dp/2dp padding, 8sp italic) anchored under/over
        // the original. NOT scaled by graphicsLayer: parent px = page px * scaleFactor; output converted to page px.
        CronosFitLog.logIfChanged(fitLogMemo, "caption|$text|${block.x}|${block.y}|${block.width}|${block.height}|$scaleFactor|$pageHeight") {
            val s = scaleFactor.takeIf { it > 0f } ?: 1f
            val padX = with(captionDensity) { 6.dp.toPx() }
            val padY = with(captionDensity) { 2.dp.toPx() }
            val maxW = maxOf(block.width * 1.6f, 140f) * scaleFactor
            val r = captionMeasurer.measure(
                text = text,
                style = captionBaseStyle.merge(
                    TextStyle(fontSize = 8.sp, lineHeight = 9.sp, fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold),
                ),
                constraints = Constraints(maxWidth = (maxW - 2f * padX).roundToInt().coerceAtLeast(0)),
            )
            val ox = (block.x * scaleFactor).roundToInt() + padX
            val oy = (anchorY * scaleFactor).roundToInt() + padY
            val lines = (0 until r.lineCount).map { i ->
                linkedMapOf<String, Any?>(
                    "s" to text.substring(r.getLineStart(i), r.getLineEnd(i, visibleEnd = true)),
                    "w" to (r.getLineRight(i) - r.getLineLeft(i)) / s,
                    "x0" to (ox + r.getLineLeft(i)) / s,
                    "x1" to (ox + r.getLineRight(i)) / s,
                    "y0" to (oy + r.getLineTop(i)) / s,
                    "y1" to (oy + r.getLineBottom(i)) / s,
                )
            }
            val region = TranslationRegion(block.x, block.y, block.width, block.height)
            cronosFitBase(
                "caption", block, region, false, false, scaleFactor, pageWidth, pageHeight,
                debugPageInfo, debugBlockIndex, text, captionDensity,
            ).apply {
                put(
                    "res",
                    linkedMapOf(
                        "fontSp" to 8,
                        "fontPx" to with(captionDensity) { 8.sp.toPx() },
                        "fontPxPage" to with(captionDensity) { 8.sp.toPx() } / s,
                        "nearBottom" to nearBottom,
                        "tagBox" to CronosFitLog.rect(
                            block.x,
                            anchorY,
                            (r.size.width + 2f * padX) / s,
                            (r.size.height + 2f * padY) / s,
                        ),
                        "lines" to lines,
                    ),
                )
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color.Black.copy(alpha = 0.55f),
        modifier = modifier
            .offset((block.x * scaleFactor).pxToDp(), (anchorY * scaleFactor).pxToDp())
            .widthIn(max = (maxOf(block.width * 1.6f, 140f) * scaleFactor).pxToDp()),
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 8.sp,
            lineHeight = 9.sp,
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
