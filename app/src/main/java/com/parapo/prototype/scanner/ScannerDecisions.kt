package com.parapo.prototype.scanner

import com.parapo.prototype.data.JourneyMatch
import com.parapo.prototype.data.RouteCatalog
import com.parapo.prototype.data.VerificationStatus
import com.parapo.prototype.data.normalizeAlias
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.util.Locale

data class SignBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val area: Float get() = max(0f, width) * max(0f, height)
}

fun unletterbox(box: SignBox, imageWidth: Int, imageHeight: Int, inputSize: Int = 320): SignBox {
    if (imageWidth <= 0 || imageHeight <= 0) return SignBox(0f, 0f, 0f, 0f)
    val scale = min(inputSize.toFloat() / imageWidth, inputSize.toFloat() / imageHeight)
    val padX = ((inputSize - (imageWidth * scale).roundToInt()) / 2).toFloat()
    val padY = ((inputSize - (imageHeight * scale).roundToInt()) / 2).toFloat()
    return clipBox(
        SignBox((box.left - padX) / scale, (box.top - padY) / scale,
            (box.right - padX) / scale, (box.bottom - padY) / scale),
        imageWidth.toFloat(), imageHeight.toFloat(),
    )
}

fun clipBox(box: SignBox, width: Float, height: Float): SignBox = SignBox(
    box.left.coerceIn(0f, width), box.top.coerceIn(0f, height),
    box.right.coerceIn(0f, width), box.bottom.coerceIn(0f, height),
)

fun toPreviewBox(box: SignBox, frameWidth: Int, frameHeight: Int, viewWidth: Int, viewHeight: Int): SignBox {
    if (frameWidth <= 0 || frameHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return SignBox(0f, 0f, 0f, 0f)
    val scale = max(viewWidth.toFloat() / frameWidth, viewHeight.toFloat() / frameHeight)
    val offsetX = (viewWidth - frameWidth * scale) / 2f
    val offsetY = (viewHeight - frameHeight * scale) / 2f
    return SignBox(
        box.left * scale + offsetX, box.top * scale + offsetY,
        box.right * scale + offsetX, box.bottom * scale + offsetY,
    )
}

// A detector box grown by a fraction of its size on each side; callers clip it to the frame. ML Kit reads text better with
// real surrounding pixels than from a tight crop (the aligned read gets them for free).
fun expandBox(box: SignBox, fraction: Float): SignBox = SignBox(
    box.left - box.width * fraction, box.top - box.height * fraction,
    box.right + box.width * fraction, box.bottom + box.height * fraction,
)

// Pixel rectangle (left, top, width, height) of a sign box plus context padding, clamped to the image; null if too small to show.
fun paddedCropRect(box: SignBox, imageWidth: Int, imageHeight: Int, pad: Float = 0.15f): IntArray? {
    val left = (box.left - box.width * pad).toInt().coerceIn(0, imageWidth)
    val top = (box.top - box.height * pad).toInt().coerceIn(0, imageHeight)
    val right = (box.right + box.width * pad).toInt().coerceIn(0, imageWidth)
    val bottom = (box.bottom + box.height * pad).toInt().coerceIn(0, imageHeight)
    return if (right - left < 8 || bottom - top < 8) null else intArrayOf(left, top, right - left, bottom - top)
}

fun intersectionOverUnion(a: SignBox, b: SignBox): Float {
    val overlap = max(0f, min(a.right, b.right) - max(a.left, b.left)) *
        max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
    val union = a.area + b.area - overlap
    return if (union <= 0f) 0f else overlap / union
}

data class SignDetection(val box: SignBox, val score: Float)

fun decodeYoloOutput(
    value: Any,
    imageWidth: Int,
    imageHeight: Int,
    scoreThreshold: Float = 0.25f,
    inputSize: Int = 320,
): List<SignDetection> {
    val batch = when (value) {
        is Array<*> -> value.firstOrNull() as? Array<*> ?: return emptyList()
        else -> return emptyList()
    }
    val features = batch.mapNotNull { it as? FloatArray }
    if (features.isEmpty()) return emptyList()
    val channelsFirst = features[0].size > 8 || (features.size in 5..8 && features[0].size < features.size)
    if (if (channelsFirst) features.size < 5 else features.any { it.size < 5 }) return emptyList()
    val count = if (channelsFirst) features[0].size else features.size
    val raw = (0 until count).mapNotNull { index ->
        val get = if (channelsFirst) { channel: Int -> features.getOrNull(channel)?.getOrNull(index) }
            else { channel: Int -> features.getOrNull(index)?.getOrNull(channel) }
        val cx = get(0) ?: return@mapNotNull null
        val cy = get(1) ?: return@mapNotNull null
        val width = get(2) ?: return@mapNotNull null
        val height = get(3) ?: return@mapNotNull null
        val score = get(4) ?: return@mapNotNull null
        if (!score.isFinite() || score < scoreThreshold || !cx.isFinite() || !cy.isFinite() ||
            !width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f
        ) return@mapNotNull null
        SignDetection(SignBox(cx - width / 2f, cy - height / 2f, cx + width / 2f, cy + height / 2f), score)
    }.sortedByDescending(SignDetection::score)

    val kept = mutableListOf<SignDetection>()
    for (detection in raw) {
        if (kept.none { intersectionOverUnion(it.box, detection.box) > 0.7f }) kept += detection
        if (kept.size == 300) break
    }
    return kept.mapNotNull { detection ->
        val clipped = unletterbox(detection.box, imageWidth, imageHeight, inputSize)
        if (clipped.area <= 0f) null else SignDetection(clipped, detection.score)
    }
}

// Live-scanner cleanup after decoding (the decoder's own NMS stays at 0.7 for desktop/phone parity): boxes that overlap a
// better-scoring box by more than 10% IoU, or sit mostly (30%+) inside it, are the same sign drawn twice. Without this
// they look "ambiguous" to SingleSignTarget (any overlap does) and wipe the target. Adjacent boxes that do not overlap are kept.
fun suppressOverlappingDetections(detections: List<SignDetection>): List<SignDetection> {
    val kept = mutableListOf<SignDetection>()
    for (candidate in detections.sortedByDescending(SignDetection::score)) {
        val duplicate = kept.any { other ->
            val overlap = max(0f, min(candidate.box.right, other.box.right) - max(candidate.box.left, other.box.left)) *
                max(0f, min(candidate.box.bottom, other.box.bottom) - max(candidate.box.top, other.box.top))
            val smaller = min(candidate.box.area, other.box.area)
            intersectionOverUnion(candidate.box, other.box) > 0.1f || (smaller > 0f && overlap / smaller > 0.3f)
        }
        if (!duplicate) kept += candidate
    }
    return kept
}

class SingleSignTarget {
    private var sequence = 0
    var selectedId: String? = null
        private set
    var selectedBox: SignBox? = null
        private set

    fun select(box: SignBox): String {
        selectedId = "target-${++sequence}"
        selectedBox = box
        return selectedId!!
    }

    // A handheld camera shifts a wide, thin sign box between ~2 fps frames, so a missing or moved box is tolerated for up to
    // MAX_MISSES frames (no box is returned, so nothing is read from a stale region). Two competing boxes still clear at once.
    fun associate(boxes: List<SignBox>): SignBox? {
        val previous = selectedBox ?: return null
        val ranked = boxes.map { it to intersectionOverUnion(previous, it) }.sortedByDescending { it.second }
        val candidates = ranked.filter { it.second >= MIN_ASSOCIATION_IOU || isNearby(previous, it.first) }
        if (candidates.isEmpty()) {
            if (++misses > MAX_MISSES) clear()
            return null
        }
        val best = candidates.first()
        if (ranked.size > 1 && (best.second - ranked.first { it.first != best.first }.second < AMBIGUITY_MARGIN ||
                ranked.filter { it.first != best.first }.any { intersectionOverUnion(best.first, it.first) > 0f })
        ) return null.also { clear() }
        misses = 0
        selectedBox = best.first
        return selectedBox
    }

    fun clear() {
        selectedId = null
        selectedBox = null
        misses = 0
    }

    // Same-size box whose center is still within half a box of the previous one.
    private fun isNearby(previous: SignBox, box: SignBox): Boolean {
        val ratio = if (previous.area > 0f) box.area / previous.area else return false
        val dx = kotlin.math.abs((box.left + box.right) / 2f - (previous.left + previous.right) / 2f)
        val dy = kotlin.math.abs((box.top + box.bottom) / 2f - (previous.top + previous.bottom) / 2f)
        return ratio in 0.33f..3f && dx <= previous.width * 0.75f && dy <= previous.height * 1.0f
    }

    private var misses = 0

    private companion object {
        const val MIN_ASSOCIATION_IOU = 0.2f
        const val AMBIGUITY_MARGIN = 0.08f
        const val MAX_MISSES = 3
    }
}

enum class DirectionSource { SIGN, USER }

enum class DecisionKind {
    MATCH, NO_MATCH, CONFIRM_DIRECTION, UNREADABLE, UNSUPPORTED, UNCERTAIN, IDENTIFIED,
}

data class ScannerDecision(
    val kind: DecisionKind,
    val routeId: String? = null,
    val routeName: String? = null,
    val patternId: String? = null,
    val direction: String? = null,
    val directionSource: DirectionSource? = null,
) {
    val signature: String get() = listOf(kind, routeId, patternId, directionSource).joinToString("|")

    val message: String get() = when (kind) {
        DecisionKind.MATCH -> "✓ Matches your selected journey"
        DecisionKind.NO_MATCH -> "✕ No direct match for this journey"
        DecisionKind.CONFIRM_DIRECTION -> "? Route identified — confirm direction"
        DecisionKind.UNREADABLE -> "? Cannot read route — try again or select manually"
        DecisionKind.UNSUPPORTED -> "? Route outside verified coverage"
        DecisionKind.UNCERTAIN -> "! Uncertain — select one sign and confirm route"
        DecisionKind.IDENTIFIED -> "ℹ Route identified"
    }
}

sealed interface RouteTextResolution {
    data class Found(val routeId: String) : RouteTextResolution
    data class Ambiguous(val routeIds: Set<String>) : RouteTextResolution
    data object Unsupported : RouteTextResolution
    data object Unreadable : RouteTextResolution
}

object ScannerDecisions {
    fun printedCodes(text: String): List<String> =
        Regex("(?<![\\p{L}\\p{N}])\\d+(?![\\p{L}\\p{N}])").findAll(text)
            .map { it.value }.distinct().toList()

    fun normalizedCode(code: String): String = code.trimStart('0').ifEmpty { "0" }

    // Philippine plates ("FAP 8899", "FWG872"): three capitals plus 3-4 digits. CPU is a route word, not a plate prefix.
    private val licensePlate = Regex("\\b(?!CPU\\b)[A-Z]{3}\\s?\\d{3,4}\\b")

    fun routeFromText(rawText: String, catalog: RouteCatalog): RouteTextResolution {
        val text = rawText.replace(licensePlate, " ")
        val normalized = " ${normalizeText(text)} "
        val codes = printedCodes(text).map(::normalizedCode).toSet()
        val knownCodes = catalog.routes.flatMap { routeNumbers(listOf(it.name) + it.aliases) }
            .map(::normalizedCode).toSet()
        // A lone one-digit number (e.g. a "(1)" browser-tab count) is not a route code, unless it is labelled
        // ("Route 7", "R7") or printed beside a supported code. Zero-padded ("07") and multi-digit ("13") numbers still count.
        val strayCodes = if (codes.any { it in knownCodes }) emptySet() else printedCodes(text)
            .filter { it.length == 1 && !Regex("(?<![a-z0-9])(?:route|r)\\s*$it(?![a-z0-9])").containsMatchIn(normalized) }
            .map(::normalizedCode).toSet()
        val realCodes = codes - strayCodes
        val exactMatches = catalog.routes.filter { route ->
            val aliases = listOf(route.name) + route.aliases
            aliases.any { alias ->
                val normalizedAlias = normalizeText(alias)
                normalizedAlias.isNotEmpty() && normalized.contains(" $normalizedAlias ")
            } || routeNumbers(aliases).any { normalizedCode(it) in codes }
        }.map { it.id }.toSet()
        // Misread text with no printed number may still be close enough to a route's wording ("UKA CPU").
        val matches = if (exactMatches.isEmpty() && realCodes.isEmpty()) fuzzyRoutes(normalized, catalog) else exactMatches
        if (matches.isNotEmpty() && realCodes.any { it !in knownCodes }) return RouteTextResolution.Ambiguous(matches)
        return when (matches.size) {
            1 -> RouteTextResolution.Found(matches.first())
            in 2..Int.MAX_VALUE -> RouteTextResolution.Ambiguous(matches)
            else -> if (Regex("(?<![a-z0-9])(?:route\\s*)?\\d+(?![a-z0-9])").containsMatchIn(normalized)) {
                RouteTextResolution.Unsupported
            } else RouteTextResolution.Unreadable
        }
    }

    fun patternFromHeadsign(routeId: String, text: String, catalog: RouteCatalog): Set<String> {
        val normalized = " ${normalizeText(text)} "
        return catalog.patterns.asSequence()
            .filter { it.routeId == routeId && it.active && it.verificationStatus == VerificationStatus.VERIFIED }
            .filter { pattern ->
                val headsign = normalizeText(pattern.branchHeadsign)
                headsign.isNotEmpty() && normalized.contains(" $headsign ")
            }
            .map { it.id }
            .toSet()
    }

    fun unverifiedPatternFromHeadsign(routeId: String, text: String, catalog: RouteCatalog): Boolean {
        val normalized = " ${normalizeText(text)} "
        return catalog.patterns.any { pattern ->
            pattern.routeId == routeId && (!pattern.active || pattern.verificationStatus != VerificationStatus.VERIFIED) &&
                normalized.contains(" ${normalizeText(pattern.branchHeadsign)} ")
        }
    }

    fun conflictsWithConfirmation(
        routeResolution: RouteTextResolution,
        patternIds: Set<String>,
        confirmedRouteId: String?,
        confirmedPatternId: String?,
        observedText: String,
        catalog: RouteCatalog,
    ): Boolean {
        if (confirmedRouteId == null || confirmedPatternId == null) return false
        val routeConflict = when (routeResolution) {
            is RouteTextResolution.Found -> routeResolution.routeId != confirmedRouteId
            is RouteTextResolution.Ambiguous, RouteTextResolution.Unsupported -> true
            RouteTextResolution.Unreadable -> false
        }
        return routeConflict || patternIds.any { it != confirmedPatternId } ||
            (patternIds.isEmpty() && unverifiedPatternFromHeadsign(confirmedRouteId, observedText, catalog))
    }

    fun decide(
        routeResolution: RouteTextResolution,
        patternIds: Set<String>,
        userConfirmedPatternId: String?,
        catalog: RouteCatalog,
        eligibleJourneys: List<JourneyMatch>,
        neutral: Boolean,
        observedText: String = "",
    ): ScannerDecision {
        val routeId = (routeResolution as? RouteTextResolution.Found)?.routeId
        if (routeResolution is RouteTextResolution.Ambiguous || patternIds.size > 1 ||
            (userConfirmedPatternId != null && (
                catalog.patterns.firstOrNull { it.id == userConfirmedPatternId }?.routeId != routeId ||
                    (patternIds.isNotEmpty() && userConfirmedPatternId !in patternIds)
                ))
        ) return ScannerDecision(DecisionKind.UNCERTAIN)
        if (routeResolution == RouteTextResolution.Unreadable) return ScannerDecision(DecisionKind.UNREADABLE)
        if (routeResolution == RouteTextResolution.Unsupported) return ScannerDecision(DecisionKind.UNSUPPORTED)
        if (routeId == null) return ScannerDecision(DecisionKind.UNCERTAIN)

        val route = catalog.routes.firstOrNull { it.id == routeId }
            ?: return ScannerDecision(DecisionKind.UNSUPPORTED)
        if (catalog.patterns.none { it.routeId == routeId && it.active && it.verificationStatus == VerificationStatus.VERIFIED }) {
            return ScannerDecision(DecisionKind.UNSUPPORTED, routeId, route.name)
        }
        if (patternIds.isEmpty() && unverifiedPatternFromHeadsign(routeId, observedText, catalog)) {
            return ScannerDecision(DecisionKind.UNSUPPORTED, routeId, route.name)
        }
        val patternId = patternIds.singleOrNull() ?: userConfirmedPatternId
        val pattern = patternId?.let { id -> catalog.patterns.firstOrNull { it.id == id && it.routeId == routeId } }
        if (patternId != null && (pattern == null || !pattern.active || pattern.verificationStatus != VerificationStatus.VERIFIED)) {
            return ScannerDecision(DecisionKind.UNSUPPORTED, routeId, route.name)
        }
        if (neutral) return ScannerDecision(DecisionKind.IDENTIFIED, routeId, route.name, patternId, pattern?.direction)
        if (pattern == null) return ScannerDecision(DecisionKind.CONFIRM_DIRECTION, routeId, route.name)

        val source = if (patternIds.singleOrNull() != null) DirectionSource.SIGN else DirectionSource.USER
        val kind = if (eligibleJourneys.any { it.routeId == routeId && it.patternId == pattern.id }) {
            DecisionKind.MATCH
        } else DecisionKind.NO_MATCH
        return ScannerDecision(kind, routeId, route.name, pattern.id, pattern.direction, source)
    }

    // Routes whose wording is within a couple of typos of consecutive observed words. Number-free aliases only,
    // and purely alphabetic observed words, so codes like "03UNGKA" or "A03B" keep their conservative outcomes.
    // shortcut: plain edit distance over spaces-removed letters; upgrade if real OCR needs word-level scoring.
    private fun fuzzyRoutes(normalizedText: String, catalog: RouteCatalog): Set<String> {
        // Digits glued to a word are OCR noise here ("3UNGKA" is the "03" badge plus UNGKA); a lone "03UNGKA" still
        // cannot match a two-word alias, so it stays unreadable.
        val words = normalizedText.trim().split(" ").map { it.filter(Char::isLetter) }.filter { it.isNotEmpty() }
        val windows = mutableSetOf<String>()
        for (start in words.indices) {
            for (end in start until minOf(words.size, start + 4)) {
                val parts = words.subList(start, end + 1)
                if (parts.any { word -> word.any { !it.isLetter() } }) break
                windows += parts.joinToString("")
            }
        }
        val observedWords = words.filter { word -> word.all { it.isLetter() } }
        // Whole words as read, without digits stuck to them, for the single-distinctive-word rule below.
        val pureWords = normalizedText.trim().split(" ").filter { w -> w.isNotEmpty() && w.all { it.isLetter() } }
        return catalog.routes.filter { route ->
            (listOf(route.name) + route.aliases).any { alias ->
                val squashed = normalizeText(alias).replace(" ", "")
                val aliasWords = normalizeText(alias).split(" ").filter { it.isNotEmpty() }
                (squashed.length >= 5 && squashed.all { it.isLetter() } &&
                    windows.any { it.length >= 4 && editDistance(it, squashed) <= minOf(2, (squashed.length + 1) / 4) }) ||
                    // Condensed fonts garble the words in between, so every word of a multi-word alias may also match anywhere.
                    (aliasWords.size >= 2 && aliasWords.all { w ->
                        w.length >= 3 && w.all { it.isLetter() } &&
                            observedWords.any { o ->
                                editDistance(o, w) <= (if (w.length >= 8) 2 else 1) ||
                                    // "UNGKA" glued to the next word ("UNCKATCSL"): accept a route word at the start of a longer one.
                                    (w.length >= 5 && o.length > w.length && editDistance(o.take(w.length), w) <= 1)
                            }
                    })
            } || distinctiveWords(route, catalog).any { w ->
                // One close hit on a word only this route uses is enough: 5+ letters allow a typo (8+ allow two),
                // 4-letter words must match exactly so "LIKE" never becomes "LIKO".
                pureWords.any { o ->
                    editDistance(o, w) <= (if (w.length >= 8) 2 else if (w.length >= 5) 1 else 0) ||
                        (w.length >= 5 && o.length > w.length && editDistance(o.take(w.length), w) <= 1)
                }
            }
        }.map { it.id }.toSet()
    }

    // Alphabetic words (4+ letters) of a route's name and aliases that no other route uses: "ungka", "tagbak", "liko"...
    private fun distinctiveWords(route: com.parapo.prototype.data.Route, catalog: RouteCatalog): Set<String> {
        fun vocabulary(r: com.parapo.prototype.data.Route) = (listOf(r.name) + r.aliases)
            .flatMap { normalizeText(it).split(" ") }.filter { it.length >= 4 && it.all(Char::isLetter) }.toSet()
        return vocabulary(route) - catalog.routes.filter { it.id != route.id }.flatMap(::vocabulary).toSet()
    }

    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1).also { it[0] = i }
            for (j in 1..b.length) {
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = current
        }
        return previous[b.length]
    }

    private fun routeNumbers(aliases: List<String>): Set<String> = aliases.flatMap { alias ->
        Regex("(?i)\\broute\\s+(\\d+)\\b").findAll(alias).map { it.groupValues[1] }.toList()
    }.toSet()

    private fun normalizeText(value: String): String = normalizeAlias(value.lowercase(Locale.ROOT))
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")
}

data class ScannerSettings(
    val version: String = "scanner-v2",
    val agreementObservations: Int = 2,
    // A detect-plus-OCR cycle takes about a second on the phone, so 1 s windows could never agree or stay visible.
    val agreementWindowMs: Long = 3_000,
    val freshnessMs: Long = 3_000,
)

class TemporalDecisionTracker(private val settings: ScannerSettings = ScannerSettings()) {
    private var session = 0L
    private var contextKey = ""
    private var targetId: String? = null
    private var pendingSignature: String? = null
    private var count = 0
    private var firstCaptureMs = 0L
    private var lastCaptureMs = 0L
    private var decision: ScannerDecision? = null

    fun beginSession(context: String): Long {
        session++
        contextKey = context
        targetId = null
        resetVotes()
        return session
    }

    fun updateContext(context: String): Long {
        if (context != contextKey) {
            session++
            contextKey = context
            targetId = null
            resetVotes()
        }
        return session
    }

    fun selectTarget(id: String?) {
        if (id != targetId) {
            targetId = id
            resetVotes()
        }
    }

    fun acceptsCallback(callbackSession: Long, callbackContext: String, callbackTarget: String): Boolean =
        callbackSession == session && callbackContext == contextKey && callbackTarget == targetId

    fun observe(
        callbackSession: Long,
        callbackContext: String,
        callbackTarget: String,
        capturedAtMs: Long,
        observed: ScannerDecision,
    ): Boolean {
        if (!acceptsCallback(callbackSession, callbackContext, callbackTarget) || capturedAtMs <= lastCaptureMs) return false
        if (decision != null && pendingSignature == observed.signature && capturedAtMs - lastCaptureMs <= settings.freshnessMs) {
            lastCaptureMs = capturedAtMs
            decision = observed
            return true
        }
        if (decision != null && capturedAtMs - lastCaptureMs > settings.freshnessMs) resetVotes()
        if (pendingSignature != observed.signature || capturedAtMs - firstCaptureMs > settings.agreementWindowMs) {
            pendingSignature = observed.signature
            count = 1
            firstCaptureMs = capturedAtMs
            decision = null
        } else count++
        lastCaptureMs = capturedAtMs
        if (count >= settings.agreementObservations) decision = observed
        return decision != null
    }

    fun current(nowMs: Long): ScannerDecision? {
        if (decision != null && nowMs - lastCaptureMs > settings.freshnessMs) resetVotes()
        return decision
    }

    fun invalidate() {
        resetVotes()
    }

    private fun resetVotes() {
        pendingSignature = null
        count = 0
        firstCaptureMs = 0
        lastCaptureMs = 0
        decision = null
    }
}
