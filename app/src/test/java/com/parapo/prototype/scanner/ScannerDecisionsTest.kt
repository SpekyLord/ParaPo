package com.parapo.prototype.scanner

import com.parapo.prototype.StopSpec
import com.parapo.prototype.data.Pattern
import com.parapo.prototype.data.Route
import com.parapo.prototype.data.VerificationStatus
import com.parapo.prototype.patternSpec
import com.parapo.prototype.routing.JourneyPlanner
import com.parapo.prototype.syntheticCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerDecisionsTest {
    @Test fun leadingZeroCodesKeepWholeNumericBoundaries() {
        for (text in listOf("03", "3", "03 UNGKA-ILOILO CITY PROPER VIA CPU")) {
            assertEquals(RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText(text, catalog))
        }
        for (text in listOf("13", "30", "103")) {
            assertEquals(RouteTextResolution.Unsupported, ScannerDecisions.routeFromText(text, catalog))
        }
        assertTrue(ScannerDecisions.routeFromText("03 10", catalog) is RouteTextResolution.Ambiguous)
    }
    private val catalog = run {
        val base = syntheticCatalog(listOf(
            patternSpec("r3-to-wvsu", "Route 3", StopSpec("A", board = true), StopSpec("B", alight = true)),
            patternSpec("r3-to-jaro", "Route 3", StopSpec("B", board = true), StopSpec("A", alight = true)),
            patternSpec("r10-to-wvsu", "Route 10", StopSpec("A", board = true), StopSpec("B", alight = true)),
            patternSpec("r10-to-jaro", "Route 10", StopSpec("B", board = true), StopSpec("A", alight = true)),
        ))
        base.copy(
            routes = listOf(Route("R3", "Route 3", listOf("Route 3", "R3")), Route("R10", "Route 10", listOf("Route 10", "R10"))),
            patterns = listOf(
                Pattern("r3-to-wvsu", "R3", "Jaro to WVSU", "Toward WVSU", true, VerificationStatus.VERIFIED, "2026-11-06", "synthetic-source"),
                Pattern("r3-to-jaro", "R3", "WVSU to Jaro", "Toward Jaro Plaza", true, VerificationStatus.VERIFIED, "2026-11-06", "synthetic-source"),
                Pattern("r10-to-wvsu", "R10", "Jaro to WVSU", "Toward City Proper", true, VerificationStatus.VERIFIED, "2026-11-06", "synthetic-source"),
                Pattern("r10-to-jaro", "R10", "WVSU to Jaro", "Toward Tagbak", true, VerificationStatus.VERIFIED, "2026-11-06", "synthetic-source"),
            ),
        )
    }

    // Mirrors the real catalog's number-free aliases (data/iloilo-jaro-wvsu.json).
    private val wordedCatalog = catalog.copy(routes = listOf(
        Route("R3", "Route 3 — Ungka to City Proper via CPU", listOf("Ungka CPU", "Ungka-CPU jeep", "Jaro CPU", "Route 3")),
        Route("R10", "Route 10 — Buntatala/Tagbak to City Proper", listOf("Jaro Liko", "Jaro Liko jeep", "Route 10", "Tagbak")),
    ))

    @Test fun closeMisreadsOfRouteWordingStillResolveTheRoute() {
        for (text in listOf("UKA CPU", "ungka cpv", "UNGKA  CPU", "Ungka-CPU", "unka cpu jeep")) {
            assertEquals(text, RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        for (text in listOf("jaro lko", "JARO LIKO", "tagbac", "TAGBAK TERM")) {
            assertEquals(text, RouteTextResolution.Found("R10"), ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        assertEquals(RouteTextResolution.Ambiguous(setOf("R3", "R10")), ScannerDecisions.routeFromText("uka cpu tagbac", wordedCatalog))
        // An exact alias wins over a fuzzy one; fuzzy only runs when nothing matched exactly.
        assertEquals(RouteTextResolution.Found("R10"), ScannerDecisions.routeFromText("uka cpu tagbak", wordedCatalog))
    }

    @Test fun garbledCondensedFontReadsStillResolveTheRoute() {
        // Phone read of the Route 3 side sign: words merged and "VIA CPU" garbled to "VIL CRU".
        assertEquals(RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText("UNGKA-HLOILOCITPROPER VIL CRU", wordedCatalog))
        // The sign's own wording, read correctly but without the printed number, used to fail too.
        assertEquals(RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText("UNGKA-ILOILO CITY PROPER VIA CPU", wordedCatalog))
        // Phone reads of other Route 3 signs: "JARO CPU" is also Route 3, and "UNGKA" glued to the next word.
        for (text in listOf("JaRO CPU ROILO CITY", "JARO CPU ILOILO CITY", "CPU UNCKATCSL 1LOILO CITY")) {
            assertEquals(text, RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        // One matching word is not enough: other jeepney signs share "Jaro", "CPU" and "Ungka" individually.
        for (text in listOf("JARO PLAZA", "ILOILO CITY PROPER VIA", "LIKE US ON FACEBOOK")) {
            assertEquals(text, RouteTextResolution.Unreadable, ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        // Words from both routes are uncertain, not guessed.
        assertEquals(RouteTextResolution.Ambiguous(setOf("R3", "R10")), ScannerDecisions.routeFromText("UNGKA LIKO", wordedCatalog))
    }

    @Test fun oneCloseWordOnlyOneRouteUsesIsEnoughToAssignIt() {
        for (text in listOf("UNGKA", "ungkq", "UNKA ILOILO", "UNCKATCSL", "XX UNGKA XX", "UNGKA-ILOILO")) {
            assertEquals(text, RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        for (text in listOf("BUNTATALA", "BUNTATALA TERMINAL", "BUNTATAL", "TAGBAC", "LIKO")) {
            assertEquals(text, RouteTextResolution.Found("R10"), ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        // Shared words (Jaro, City, Proper, Jeep) and short look-alikes never decide a route alone.
        for (text in listOf("JARO", "CITY PROPER JEEP", "LIKE", "03UNGKA")) {
            assertEquals(text, RouteTextResolution.Unreadable, ScannerDecisions.routeFromText(text, wordedCatalog))
        }
    }

    // Exact phone OCR reads from the Garmino scanner test report (2026-11-23).
    @Test fun badgeNumberGluedToTheFirstWordStillResolves() {
        // Live phone read of the clear Route 3 side sign: the "03" badge came back as "3" stuck to UNGKA.
        for (text in listOf("3UNGKA ILOILO CITY PROPER VIA CPU", "03UNGKA ILOILO CITY PROPER VIA CPU", "O3UNGKA ILOILO CITY PROPER VIA CPU")) {
            assertEquals(text, RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        assertEquals(RouteTextResolution.Unreadable, ScannerDecisions.routeFromText("03UNGKA", wordedCatalog)) // one word is not enough
    }

    @Test fun phoneTestReportReads() {
        for (text in listOf("UROCPU LOLO CTY", "03 UNGKA ILOILO CITY PROPER VIA CPU FWG872 LTFRBDOVH O95LO CLUTAND i",
            "AUNGKA- LOILO GTY PROPERVIA CPU FVN 895 JARCPU")) {
            assertEquals(text, RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        // A license plate is not a route number: reading only the plate is "cannot read", not "outside coverage".
        assertEquals(RouteTextResolution.Unreadable, ScannerDecisions.routeFromText("FAP 8899", wordedCatalog))
        // Known limit: no route word survives this read, so it stays unreadable.
        assertEquals(RouteTextResolution.Unreadable, ScannerDecisions.routeFromText("KKLAOEIROP ER VIA CRU", wordedCatalog))
    }

    @Test fun fuzzyMatchingStaysConservative() {
        for (text in listOf("Jaro Plaza", "No readable route", "unreadable", "city proper", "cpu", "03UNGKA", "A03B", "03N", "")) {
            assertEquals(text, RouteTextResolution.Unreadable, ScannerDecisions.routeFromText(text, wordedCatalog))
        }
        // A printed number that is not a supported route is never overridden by similar words.
        assertEquals(RouteTextResolution.Unsupported, ScannerDecisions.routeFromText("UKA CPU 13", wordedCatalog))
        assertEquals(RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText("03 UKA CPU", wordedCatalog))
    }

    @Test fun strayOneDigitNumbersDoNotCancelAClearRouteWording() {
        // The phone screenshot case: the crop also caught a browser tab count.
        val screen = "s got DESTROYED- X G UNGKA CPU (1) Messenger | Facel"
        assertEquals(RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText(screen, wordedCatalog))
        assertEquals(RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText("G UKA CPU (1) Messenger", wordedCatalog))
        assertEquals(RouteTextResolution.Found("R10"), ScannerDecisions.routeFromText("Tagbak 1 2", wordedCatalog))
        // Real conflicts stay uncertain: labelled, zero-padded, multi-digit, or beside a supported code.
        for (text in listOf("Route 7 Tagbak", "R 7 Tagbak", "07 Tagbak", "13 Tagbak", "UNGKA CPU 13", "03 7", "Ungka CPU 3 7")) {
            assertTrue(text, ScannerDecisions.routeFromText(text, wordedCatalog) is RouteTextResolution.Ambiguous)
        }
    }

    @Test fun routeCodesAndAliasesUseWholeBoundariesAcrossCatalog() {
        assertEquals(RouteTextResolution.Found("R3"), ScannerDecisions.routeFromText("Route 3 toward WVSU", catalog))
        assertEquals(RouteTextResolution.Found("R10"), ScannerDecisions.routeFromText("R10 / Toward City Proper", catalog))
        assertEquals(RouteTextResolution.Ambiguous(setOf("R3", "R10")), ScannerDecisions.routeFromText("Route 3 and Route 10", catalog))
        assertEquals(RouteTextResolution.Unsupported, ScannerDecisions.routeFromText("Route 30", catalog))
        assertEquals(RouteTextResolution.Unsupported, ScannerDecisions.routeFromText("Seat 123", catalog))
        assertEquals(RouteTextResolution.Unreadable, ScannerDecisions.routeFromText("No readable route", catalog))
    }

    @Test fun directionAndJourneyEvidenceStaySeparateAndAnyEligibleRouteCanMatch() {
        val trips = JourneyPlanner(catalog).findDirectJourneys("A", "B")
        val route10 = ScannerDecisions.routeFromText("Route 10 Toward City Proper", catalog)
        val routeId = (route10 as RouteTextResolution.Found).routeId
        val direction = ScannerDecisions.patternFromHeadsign(routeId, "Route 10 Toward City Proper", catalog)
        assertEquals(setOf("r10-to-wvsu"), direction)
        val match = ScannerDecisions.decide(route10, direction, null, catalog, trips, neutral = false)
        assertEquals(DecisionKind.MATCH, match.kind)
        assertEquals("r10-to-wvsu", match.patternId)
        assertEquals(DirectionSource.SIGN, match.directionSource)

        val unresolved = ScannerDecisions.decide(
            RouteTextResolution.Found("R3"), emptySet(), null, catalog, trips, neutral = false,
        )
        assertEquals(DecisionKind.CONFIRM_DIRECTION, unresolved.kind)
        assertEquals(DecisionKind.NO_MATCH, ScannerDecisions.decide(
            route10, direction, null, catalog, trips.filterNot { it.routeId == "R10" }, neutral = false,
        ).kind)
        assertEquals(DecisionKind.IDENTIFIED, ScannerDecisions.decide(
            route10, direction, null, catalog, emptyList(), neutral = true,
        ).kind)
    }

    @Test fun conflictingHeadsignOverridesUserDirectionAndUnverifiedPatternsStayGray() {
        val route = RouteTextResolution.Found("R3")
        val conflict = ScannerDecisions.decide(route, setOf("r3-to-jaro"), "r3-to-wvsu", catalog,
            JourneyPlanner(catalog).findDirectJourneys("A", "B"), neutral = false)
        assertEquals(DecisionKind.UNCERTAIN, conflict.kind)
        assertTrue(ScannerDecisions.conflictsWithConfirmation(route, setOf("r3-to-jaro"), "R3", "r3-to-wvsu", "Route 3 Toward Jaro Plaza", catalog))
        assertFalse(ScannerDecisions.conflictsWithConfirmation(RouteTextResolution.Unreadable, emptySet(), "R3", "r3-to-wvsu", "", catalog))
        assertTrue(ScannerDecisions.conflictsWithConfirmation(RouteTextResolution.Unsupported, emptySet(), "R3", "r3-to-wvsu", "Route 55", catalog))

        val unverified = catalog.copy(patterns = catalog.patterns.map {
            if (it.id == "r3-to-wvsu") it.copy(verificationStatus = VerificationStatus.UNVERIFIED) else it
        })
        val outside = ScannerDecisions.decide(route, emptySet(), null, unverified, emptyList(), neutral = true,
            observedText = "Route 3 Toward WVSU")
        assertEquals(DecisionKind.UNSUPPORTED, outside.kind)
    }

    @Test fun everyDecisionTableStateHasItsOwnResultAndIcon() {
        val journeys = JourneyPlanner(catalog).findDirectJourneys("A", "B")
        val match = ScannerDecisions.decide(RouteTextResolution.Found("R3"), setOf("r3-to-wvsu"), null, catalog, journeys, false)
        val noMatch = ScannerDecisions.decide(RouteTextResolution.Found("R3"), setOf("r3-to-wvsu"), null, catalog, emptyList(), false)
        val confirm = ScannerDecisions.decide(RouteTextResolution.Found("R3"), emptySet(), null, catalog, journeys, false)
        val unreadable = ScannerDecisions.decide(RouteTextResolution.Unreadable, emptySet(), null, catalog, journeys, false)
        val unsupported = ScannerDecisions.decide(RouteTextResolution.Unsupported, emptySet(), null, catalog, journeys, false)
        val uncertain = ScannerDecisions.decide(RouteTextResolution.Ambiguous(setOf("R3", "R10")), emptySet(), null, catalog, journeys, false)
        val identified = ScannerDecisions.decide(RouteTextResolution.Found("R3"), emptySet(), null, catalog, emptyList(), true)

        assertEquals(listOf(DecisionKind.MATCH, DecisionKind.NO_MATCH, DecisionKind.CONFIRM_DIRECTION,
            DecisionKind.UNREADABLE, DecisionKind.UNSUPPORTED, DecisionKind.UNCERTAIN, DecisionKind.IDENTIFIED),
            listOf(match.kind, noMatch.kind, confirm.kind, unreadable.kind, unsupported.kind, uncertain.kind, identified.kind))
        assertTrue(match.message.startsWith("✓"))
        assertTrue(noMatch.message.startsWith("✕"))
        assertTrue(confirm.message.startsWith("?"))
        assertTrue(unreadable.message.startsWith("?"))
        assertTrue(unsupported.message.startsWith("?"))
        assertTrue(uncertain.message.startsWith("!"))
        assertTrue(identified.message.startsWith("ℹ"))
    }

    @Test fun letterboxRotationDimensionsAndPreviewCropMapBoxesWithinBounds() {
        val upright = unletterbox(SignBox(40f, 0f, 280f, 320f), 640, 480)
        assertEquals(SignBox(80f, 0f, 560f, 480f), upright)
        val rotated = unletterbox(SignBox(-40f, 40f, 180f, 300f), 480, 640)
        assertTrue(rotated.left >= 0f && rotated.top >= 0f)
        assertTrue(rotated.right <= 480f && rotated.bottom <= 640f)
        val preview = toPreviewBox(SignBox(0f, 0f, 640f, 480f), 640, 480, 300, 300)
        assertEquals(SignBox(-50f, 0f, 350f, 300f), preview)
        assertEquals(SignBox(0f, 20f, 640f, 480f), clipBox(SignBox(-5f, 20f, 650f, 500f), 640f, 480f))
    }

    @Test fun targetAssociationDoesNotCarryObservationAcrossAmbiguousOrLostTargets() {
        val target = SingleSignTarget()
        val first = SignBox(10f, 10f, 100f, 80f)
        val id = target.select(first)
        assertEquals(SignBox(12f, 10f, 102f, 80f), target.associate(listOf(SignBox(12f, 10f, 102f, 80f))))
        assertEquals(id, target.selectedId)
        // A few missed frames are tolerated (nothing is returned, so nothing is read), then the target is lost.
        repeat(3) {
            assertNull(target.associate(emptyList()))
            assertEquals(id, target.selectedId)
        }
        assertNull(target.associate(emptyList()))
        assertNull(target.selectedId)

        target.select(first)
        assertNull(target.associate(listOf(first, SignBox(80f, 10f, 180f, 80f))))
        assertNull(target.selectedId)

        target.select(first)
        assertNull(target.associate(listOf(SignBox(10f, 10f, 100f, 80f), SignBox(11f, 10f, 101f, 80f))))
        assertNull(target.selectedId)
    }

    @Test fun overlappingBoxesOnOneSignCollapseSoTheTargetSurvives() {
        // Report: "1-4 detected signs in 1 row" and the scanner resetting every second.
        val line = listOf(
            SignDetection(SignBox(100f, 100f, 300f, 140f), 0.80f),
            SignDetection(SignBox(110f, 98f, 260f, 142f), 0.55f),   // same line, shorter
            SignDetection(SignBox(150f, 105f, 290f, 135f), 0.40f),  // nested inside the first
            SignDetection(SignBox(230f, 95f, 380f, 145f), 0.35f),   // sticks out to the right, overlaps the first
        )
        val kept = suppressOverlappingDetections(line)
        assertEquals(listOf(line[0]), kept)
        val target = SingleSignTarget()
        target.select(SignBox(105f, 100f, 295f, 140f))
        assertEquals(line[0].box, target.associate(kept.map { it.box }))
        assertTrue(target.selectedId != null)
        // Separate signs and non-overlapping neighbours are all kept, best score first.
        val separate = listOf(
            SignDetection(SignBox(10f, 10f, 100f, 50f), 0.5f),
            SignDetection(SignBox(120f, 10f, 220f, 50f), 0.9f),
            SignDetection(SignBox(10f, 200f, 100f, 240f), 0.3f),
        )
        assertEquals(listOf(separate[1], separate[0], separate[2]), suppressOverlappingDetections(separate))
        assertEquals(emptyList<SignDetection>(), suppressOverlappingDetections(emptyList()))
    }

    @Test fun decoderHandlesBothOnnxLayoutsAndSuppressesDuplicateBoxes() {
        val channelFirst = arrayOf(arrayOf(
            floatArrayOf(160f, 161f), floatArrayOf(160f, 160f), floatArrayOf(100f, 98f),
            floatArrayOf(100f, 98f), floatArrayOf(0.8f, 0.7f),
        ))
        val channelLast = arrayOf(arrayOf(
            floatArrayOf(160f, 160f, 100f, 100f, 0.8f),
            floatArrayOf(161f, 160f, 98f, 98f, 0.7f),
        ))
        val first = decodeYoloOutput(channelFirst, 320, 320)
        val last = decodeYoloOutput(channelLast, 320, 320)
        assertEquals(1, first.size)
        assertEquals(1, last.size)
        assertEquals(0.8f, first.single().score)
        assertEquals(first.single().box, last.single().box)
    }

    @Test fun handheldShiftOfAThinSignKeepsTheTargetAndAMissedFrameDoesNot() {
        val target = SingleSignTarget()
        val id = target.select(SignBox(100f, 100f, 400f, 140f))      // wide, thin sign
        // Camera sways half a sign-height: overlap drops below 0.2 IoU but it is clearly the same sign.
        val shifted = SignBox(130f, 125f, 430f, 165f)
        assertTrue(intersectionOverUnion(SignBox(100f, 100f, 400f, 140f), shifted) < 0.5f)
        assertEquals(shifted, target.associate(listOf(shifted)))
        assertEquals(id, target.selectedId)
        // A frame with no box, then the sign is back: still the same target.
        assertNull(target.associate(emptyList()))
        assertEquals(shifted, target.associate(listOf(shifted)))
        assertEquals(id, target.selectedId)
        // A different, far-away box is not the same sign.
        assertNull(target.associate(listOf(SignBox(700f, 400f, 1000f, 440f))))
        assertEquals(id, target.selectedId) // counted as a miss, not an instant loss
    }

    @Test fun ocrCropGetsRealSurroundingPixelsButStaysInsideTheFrame() {
        val grown = expandBox(SignBox(100f, 100f, 300f, 140f), 0.15f)
        assertEquals(SignBox(70f, 94f, 330f, 146f), grown)
        // At the frame corner the grown box is clipped by the existing crop clipping, never past the image.
        assertEquals(SignBox(0f, 0f, 23f, 11.5f), clipBox(expandBox(SignBox(0f, 0f, 20f, 10f), 0.15f), 1000f, 1000f))
    }

    @Test fun pictureOfTheSelectedSignIsPaddedClampedAndSkippedWhenTiny() {
        assertEquals(listOf(70, 94, 260, 52), paddedCropRect(SignBox(100f, 100f, 300f, 140f), 1000, 1000)!!.toList()) // 15% of 200x40 each side
        assertEquals(listOf(0, 0, 23, 11), paddedCropRect(SignBox(0f, 0f, 20f, 10f), 1000, 1000)!!.toList()) // clamped at the corner
        assertEquals(listOf(900, 950, 100, 50), paddedCropRect(SignBox(900f, 950f, 1100f, 1100f), 1000, 1000, 0f)!!.toList()) // clipped at the edge
        assertNull(paddedCropRect(SignBox(10f, 10f, 14f, 14f), 1000, 1000)) // too small to show
        assertNull(paddedCropRect(SignBox(2000f, 2000f, 2100f, 2100f), 1000, 1000)) // outside the frame
    }

    @Test fun readingsSlowerThanOneSecondStillAgreeAndStayVisibleForThreeSeconds() {
        val tracker = TemporalDecisionTracker()
        val decision = ScannerDecision(DecisionKind.CONFIRM_DIRECTION, "R3", "Route 3")
        val session = tracker.beginSession("trip")
        tracker.selectTarget("target")
        assertFalse(tracker.observe(session, "trip", "target", 1_000, decision))
        assertTrue(tracker.observe(session, "trip", "target", 2_400, decision)) // 1.4 s apart: a normal detect+OCR cycle
        assertEquals(decision, tracker.current(5_400))
        assertNull(tracker.current(5_401))
    }

    @Test fun oldSessionTargetAndJourneyResultsAreRejectedAndFreshnessExpiresWithoutFrames() {
        val tracker = TemporalDecisionTracker(ScannerSettings(agreementWindowMs = 1_000, freshnessMs = 1_000))
        val decision = ScannerDecision(DecisionKind.MATCH, "R3", "Route 3", "r3-to-wvsu", "Jaro to WVSU", DirectionSource.SIGN)
        val oldSession = tracker.beginSession("trip-A")
        tracker.selectTarget("target-1")
        assertFalse(tracker.observe(oldSession, "trip-A", "target-1", 10, decision))
        assertTrue(tracker.observe(oldSession, "trip-A", "target-1", 20, decision))
        assertEquals(decision, tracker.current(20))

        val newSession = tracker.updateContext("trip-B")
        tracker.selectTarget("target-1")
        assertFalse(tracker.acceptsCallback(oldSession, "trip-A", "target-1"))
        assertFalse(tracker.observe(oldSession, "trip-A", "target-1", 30, decision))
        assertFalse(tracker.observe(newSession, "trip-B", "target-1", 30, decision))
        assertTrue(tracker.observe(newSession, "trip-B", "target-1", 40, decision))
        assertNull(tracker.current(1_041))
    }

    @Test fun stableEvidenceRefreshesFromLatestFrameAndRequiresNewAgreementAfterExpiry() {
        val tracker = TemporalDecisionTracker(ScannerSettings(agreementWindowMs = 1_000, freshnessMs = 1_000))
        val decision = ScannerDecision(DecisionKind.MATCH, "R3", "Route 3", "r3-to-wvsu", "Jaro to WVSU", DirectionSource.SIGN)
        val session = tracker.beginSession("trip")
        tracker.selectTarget("target")
        assertFalse(tracker.observe(session, "trip", "target", 10, decision))
        assertTrue(tracker.observe(session, "trip", "target", 20, decision))
        assertTrue(tracker.observe(session, "trip", "target", 900, decision))
        assertEquals(decision, tracker.current(1_900))
        assertNull(tracker.current(1_901))
        assertFalse(tracker.observe(session, "trip", "target", 2_001, decision))
        assertTrue(tracker.observe(session, "trip", "target", 2_050, decision))
    }
}
