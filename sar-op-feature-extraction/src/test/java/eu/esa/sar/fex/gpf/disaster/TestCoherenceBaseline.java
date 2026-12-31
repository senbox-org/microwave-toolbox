/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package eu.esa.sar.fex.gpf.disaster;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link CoherenceBaseline} band discovery/pairing/co-event
 * selection logic.
 */
public class TestCoherenceBaseline {

    private static Band addCohBand(final Product product, final String name) {
        final Band band = new Band(name, ProductData.TYPE_FLOAT32, 2, 2);
        band.setUnit(Unit.COHERENCE);
        product.addBand(band);
        band.setData(ProductData.createInstance(new float[]{0.5f, 0.5f, 0.5f, 0.5f}));
        return band;
    }

    @Test
    public void testFindCoherenceBandsOrdersReferenceBeforeSecondary() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        // Dates in the band name are deliberately out of chronological order.
        addCohBand(product, "coh_IW1_VV_10Mar2023_01Jan2023");

        final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(product, "");
        assertEquals(1, pairs.size());
        assertEquals("01Jan2023", pairs.get(0).referenceDate);
        assertEquals("10Mar2023", pairs.get(0).secondaryDate);
        assertTrue(pairs.get(0).referenceEpochMillis < pairs.get(0).secondaryEpochMillis);
    }

    @Test
    public void testFindCoherenceBandsIgnoresNonCoherenceBands() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_01Feb2023");
        final Band amp = new Band("Sigma0_VV_01Jan2023", ProductData.TYPE_FLOAT32, 2, 2);
        amp.setUnit(Unit.INTENSITY_DB);
        product.addBand(amp);

        final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(product, "");
        assertEquals(1, pairs.size());
    }

    @Test
    public void testSelectCoEventPicksMostRecentSecondaryWhenNoEventDateGiven() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_01Feb2023"); // pre-event baseline
        addCohBand(product, "coh_IW1_VV_01Jan2023_15Mar2023"); // co-event (most recent secondary date)

        final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(product, "");
        final CoherenceBaseline.Selection selection = CoherenceBaseline.selectCoEvent(pairs, null);

        assertEquals("15Mar2023", selection.coEvent.secondaryDate);
        assertEquals(1, selection.preEvent.size());
        assertEquals("01Feb2023", selection.preEvent.get(0).secondaryDate);
    }

    @Test
    public void testSelectCoEventWithExplicitEventDate() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_01Feb2023"); // pre-event baseline
        addCohBand(product, "coh_IW1_VV_01Feb2023_15Mar2023"); // co-event

        final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(product, "");
        final CoherenceBaseline.Selection selection = CoherenceBaseline.selectCoEvent(pairs, "2023-03-01");

        assertEquals("15Mar2023", selection.coEvent.secondaryDate);
    }

    @Test
    public void testSelectCoEventThrowsWhenAmbiguous() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_15Mar2023");
        addCohBand(product, "coh_IW1_VV_01Feb2023_20Mar2023"); // also after eventDate -> ambiguous

        final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(product, "");
        try {
            CoherenceBaseline.selectCoEvent(pairs, "2023-03-01");
            fail("Expected IllegalArgumentException for an ambiguous co-event match");
        } catch (IllegalArgumentException e) {
            // expected
        }
    }

    @Test
    public void testSelectCoEventThrowsWithFewerThanTwoPairs() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_01Feb2023");

        final List<CoherenceBaseline.CoherencePair> pairs = CoherenceBaseline.findCoherenceBands(product, "");
        try {
            CoherenceBaseline.selectCoEvent(pairs, null);
            fail("Expected IllegalArgumentException with only 1 coherence pair");
        } catch (IllegalArgumentException e) {
            // expected
        }
    }

    /** A normal time series continues after the event: later pairs belong neither to the event nor to the baseline. */
    @Test
    public void testPairsAfterTheEventAreIgnored() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_01Feb2023");
        addCohBand(product, "coh_IW1_VV_01Feb2023_15Mar2023"); // spans the event
        addCohBand(product, "coh_IW1_VV_15Mar2023_20Apr2023");

        final CoherenceBaseline.Selection selection = CoherenceBaseline.selectCoEvent(
                CoherenceBaseline.findCoherenceBands(product, ""), "2023-03-01");
        assertEquals("01Feb2023", selection.coEvent.referenceDate);
        assertEquals("15Mar2023", selection.coEvent.secondaryDate);
        assertEquals(1, selection.preEvent.size());
        assertEquals("01Feb2023", selection.preEvent.get(0).secondaryDate);
    }

    @Test
    public void testPairEntirelyAfterTheEventIsNotTheCoEventPair() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_01Feb2023");
        addCohBand(product, "coh_IW1_VV_15Mar2023_20Apr2023");
        try {
            CoherenceBaseline.selectCoEvent(CoherenceBaseline.findCoherenceBands(product, ""), "2023-03-01");
            fail("Expected IllegalArgumentException: no pair spans the event");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("spans"));
        }
    }

    @Test
    public void testAcquisitionOnTheEventDateIsAfterTheEvent() {
        final Product product = TestUtils.createProduct("GRD", 2, 2);
        addCohBand(product, "coh_IW1_VV_01Jan2023_01Feb2023");
        addCohBand(product, "coh_IW1_VV_01Feb2023_01Mar2023");
        addCohBand(product, "coh_IW1_VV_01Mar2023_01Apr2023");
        assertEquals("01Mar2023", CoherenceBaseline.selectCoEvent(
                CoherenceBaseline.findCoherenceBands(product, ""), "2023-03-01").coEvent.secondaryDate);
    }

    private static void assertRejected(final String eventDate, final String... names) {
        final Product product = TestUtils.createProduct("GRD", 4, 4);
        for (final String name : names) {
            addCohBand(product, name);
        }
        try {
            CoherenceBaseline.selectCoEvent(CoherenceBaseline.findCoherenceBands(product, ""), eventDate);
            fail(eventDate + " " + String.join(", ", names));
        } catch (IllegalArgumentException e) {
            // expected
        }
    }

    @Test
    public void testPairsEndingOnTheSameDateAreRejected() {
        assertRejected(null, "coh_VV_01Jan2023_15Mar2023", "coh_VV_01Feb2023_15Mar2023");
    }

    @Test
    public void testBaselineOfAnotherPolarizationIsRejected() {
        assertRejected(null, "coh_VH_01Jan2023_01Feb2023", "coh_VV_01Feb2023_15Mar2023");
        assertRejected("2023-03-01", "coh_VH_01Jan2023_01Feb2023", "coh_VV_01Feb2023_15Mar2023");
    }

    @Test
    public void testInvalidEventDatesAreRejected() {
        for (final String date : new String[]{"2023-02-30", "2023-03-01T10:00", "31Feb2023", "01/03/2023", "1Mar2023x"}) {
            assertRejected(date, "coh_VV_01Jan2023_01Feb2023", "coh_VV_01Feb2023_15Mar2023");
        }
    }

    /** Such a name has no usable polarization, which must not stop the search. */
    @Test
    public void testBandWithTwoPolarizationsIsNoError() {
        final Product product = TestUtils.createProduct("GRD", 4, 4);
        addCohBand(product, "coh_HH_VV");
        addCohBand(product, "coh_VV_01Jan2023_01Feb2023");
        assertEquals(1, CoherenceBaseline.findCoherenceBands(product, "VV").size());
    }
}
