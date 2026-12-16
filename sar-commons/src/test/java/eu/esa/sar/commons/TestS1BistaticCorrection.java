/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.commons;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.eo.Constants;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Sentinel-1 bistatic azimuth residual, rank*PRI - (tau + tau_mid)/2.
 * <p>
 * The annotation values are those of S1A_IW_SLC__1SSH_20230722T083317_..._05F4C7_7C1C (Surat) and the
 * expected offsets are samples of the matching ETAD product's {@code bistaticCorrectionAz} layer
 * (S1A_IW_ETA__AXSH_20230722T083317_..._4344, ETAD rangeTimeMin 5.35958531268781579E-03 s plus the layer's
 * range axis) - an independent implementation of the same model.
 */
public class TestS1BistaticCorrection {

    // S1A IW SLC 20230722 Surat, per sub-swath annotation
    private static final double FS = 6.434523812571428e+07;
    private static final String[] SW = {"IW1", "IW2", "IW3"};
    private static final double[] SRT = {5.360460397065042e-03, 5.666683523654509e-03, 6.033159749197861e-03};
    private static final int[] NS = {21132, 24982, 24089};
    private static final int[] RANK = {9, 8, 10};
    private static final double[] PRF = {1.717128973878037e+03, 1.451627112193990e+03, 1.685817302492702e+03};
    /** ETAD annotation referenceTauMid of the same data take. */
    private static final double ETAD_TAU_MID = 5.86080045233222657E-03;
    private static final double ETAD_RANGE_TIME_MIN = 5.35958531268781579E-03;

    /** {range axis offset, bistaticCorrectionAz} triples from the ETAD layer, per sub-swath. */
    private static final double[][][] ETAD = {
            {{0.0, -0.00036888594697214025}, {0.00016507295076249837, -0.0004514224223533896},
                    {0.00033014590152499675, -0.0005339588977346385}},
            {{0.0003057508841709331, -0.00025201115791802274}, {0.000501724190248579, -0.0003499978109568454},
                    {0.0006968843290810894, -0.0004475778803731006}},
            {{0.0006724893117270253, -1.4596653116461487e-05}, {0.000861144112598452, -0.00010892405355217467},
                    {0.0010489857462247433, -0.00020284487036532038}}};

    @Test
    @STTM("SNAP-4397")
    public void tauMidIsTheIW2MidSampleAndEqualsEtadReference() {
        final MetadataElement elem = S1BistaticCorrection.createElement(slcOrigRoot(SW.length));
        assertNotNull(elem);
        assertEquals("IW2", elem.getAttributeString(S1BistaticCorrection.REFERENCE_SWATH));
        for (String s : SW) {
            final MetadataElement e = elem.getElement(s);
            assertEquals(s, ETAD_TAU_MID, e.getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-12);
            assertEquals(S1BistaticCorrection.TAU_MID_REFERENCE_SWATH, e.getAttributeString(S1BistaticCorrection.TAU_MID_SOURCE));
        }
        assertEquals(8, elem.getElement("IW2").getAttributeInt(S1BistaticCorrection.RANK));
        assertEquals(PRF[1], elem.getElement("IW2").getAttributeDouble(S1BistaticCorrection.PRF), 0);
        assertEquals(SRT[0], elem.getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_FIRST), 0);
        assertEquals(SRT[0] + (NS[0] - 1) / FS, elem.getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_LAST), 1e-15);
        // valid samples from the bursts (max firstValidSample / min lastValidSample)
        assertEquals(SRT[0] + 100 / FS, elem.getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_FIRST_VALID), 1e-15);
        assertEquals(SRT[0] + (NS[0] - 120) / FS, elem.getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_LAST_VALID), 1e-15);
    }

    /** Each sub-swath on its own (as after TOPSAR-Split) reproduces the ETAD layer to < 1 ns. */
    @Test
    @STTM("SNAP-4397")
    public void offsetMatchesEtadBistaticLayer() {
        for (int s = 0; s < SW.length; s++) {
            final MetadataElement absRoot = absRootWithElement(slcOrigRoot(SW.length));
            S1BistaticCorrection.retainSwath(absRoot, SW[s]);
            final S1BistaticCorrection model = S1BistaticCorrection.fromElement(absRoot.getElement(S1BistaticCorrection.ELEMENT));
            assertArrayEquals(new String[]{SW[s]}, model.getSwathNames());
            for (double[] p : ETAD[s]) {
                assertEquals(SW[s] + " at " + p[0], p[1], model.getAzimuthTimeOffset(ETAD_RANGE_TIME_MIN + p[0]), 1e-9);
            }
        }
    }

    /** Hand computation for one sample: IW2, rank 8, PRF 1451.627112193990 Hz, tau = 5.80 ms. */
    @Test
    @STTM("SNAP-4397")
    public void formulaHandComputed() {
        final S1BistaticCorrection model = S1BistaticCorrection.fromElement(
                S1BistaticCorrection.createElement(slcOrigRoot(SW.length)));
        final double tau = 5.80e-3;
        // 8 / 1451.627112193990 = 5.511057167e-3 s; (5.80e-3 + 5.860800452e-3)/2 = 5.830400226e-3 s
        assertEquals(-3.19343059e-4, model.getAzimuthTimeOffset(tau), 1e-12);
        // units: one-way slant range in, days out
        final double r = tau * Constants.lightSpeed / 2;
        assertEquals(model.getAzimuthTimeOffset(tau) / Constants.secondsInDay, model.getAzimuthTimeOffsetDays(r), 1e-20);
        // the residual falls with range: -1/2 s per s of two-way time (opposite to the former +(tau-tau0)/2)
        assertEquals(-0.5e-6, model.getAzimuthTimeOffset(tau + 1e-6) - model.getAzimuthTimeOffset(tau), 1e-15);
    }

    /** In an overlap the boundary is the mid-point of near swath's last valid and far swath's first valid sample. */
    @Test
    @STTM("SNAP-4397")
    public void swathSelectionAndOverlapRule() {
        final S1BistaticCorrection model = S1BistaticCorrection.fromElement(
                S1BistaticCorrection.createElement(slcOrigRoot(SW.length)));
        assertArrayEquals(SW, model.getSwathNames());
        final double iw1LastValid = SRT[0] + (NS[0] - 120) / FS;
        final double iw2FirstValid = SRT[1] + 100 / FS;
        final double boundary = 0.5 * (iw1LastValid + iw2FirstValid);
        assertTrue("IW1/IW2 overlap", SRT[1] < SRT[0] + (NS[0] - 1) / FS);
        assertEquals(0, model.selectSwath(boundary - 1e-9));
        assertEquals(1, model.selectSwath(boundary + 1e-9));
        assertEquals(0, model.selectSwath(1e-3));            // before all swaths: nearest
        assertEquals(2, model.selectSwath(9e-3));            // after all swaths: nearest
        assertEquals(1, model.selectSwath(ETAD_TAU_MID));
        // the per-sub-swath constant makes the residual jump at the seam
        final double jump = model.getAzimuthTimeOffset(boundary + 1e-12) - model.getAzimuthTimeOffset(boundary - 1e-12);
        assertEquals(RANK[1] / PRF[1] - RANK[0] / PRF[0], jump, 1e-11);
    }

    @Test
    @STTM("SNAP-4397")
    public void grdExtentsFromSwathMergeBoundsAndGrsr() {
        final MetadataElement elem = S1BistaticCorrection.createElement(grdOrigRoot());
        assertNotNull(elem);
        // expected: Python evaluation of the same GRSR polynomial at the swathMerge bounds (Rosamond GRD 20250427)
        final double[][] exp = {
                {0.005334710905816888, 0.005653013904840416},
                {0.005653053589092444, 0.006023530754858636},
                {0.00602357518504341, 0.0064017462907660725}};
        for (int s = 0; s < 3; s++) {
            final MetadataElement e = elem.getElement(SW[s]);
            assertEquals(RANK[s], e.getAttributeInt(S1BistaticCorrection.RANK));
            assertEquals(exp[s][0], e.getAttributeDouble(S1BistaticCorrection.TAU_FIRST), 1e-14);
            assertEquals(exp[s][1], e.getAttributeDouble(S1BistaticCorrection.TAU_LAST), 1e-14);
            assertEquals(0.00583829217197554, e.getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-14);
            assertEquals(S1BistaticCorrection.TAU_MID_REFERENCE_SWATH_GRD, e.getAttributeString(S1BistaticCorrection.TAU_MID_SOURCE));
        }
        final S1BistaticCorrection model = S1BistaticCorrection.fromElement(elem);
        assertEquals(0, model.selectSwath(0.00565303));
        assertEquals(1, model.selectSwath(0.00565306));
        assertEquals(2, model.selectSwath(0.0060236));
    }

    /** Without the reference sub-swath each swath uses its own mid-swath and is flagged approximate. */
    @Test
    @STTM("SNAP-4397")
    public void missingReferenceSwathFallsBackToOwnMid() {
        final MetadataElement orig = slcOrigRoot(1);     // IW1 only, as in an old Split product
        final MetadataElement elem = S1BistaticCorrection.createElement(orig);
        final MetadataElement e = elem.getElement("IW1");
        assertEquals(SRT[0] + (NS[0] - 1) / (2 * FS), e.getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-15);
        assertEquals(S1BistaticCorrection.TAU_MID_OWN_SWATH_APPROX, e.getAttributeString(S1BistaticCorrection.TAU_MID_SOURCE));
        assertTrue(S1BistaticCorrection.fromElement(elem).isTauMidApproximate());
        // the approximation's size for IW1: |tau_mid_IW1 - tau_mid_IW2|/2 = 0.168 ms ~ 1.15 m at 6.84 km/s
        final double err = 0.5 * (ETAD_TAU_MID - e.getAttributeDouble(S1BistaticCorrection.TAU_MID));
        assertEquals(1.15, err * 6843.7, 0.05);
    }

    @Test
    @STTM("SNAP-4397")
    public void stripmapUsesItsOwnMidSwath() {
        final MetadataElement orig = new MetadataElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA);
        final MetadataElement annotation = new MetadataElement("annotation");
        orig.addElement(annotation);
        // S1B S4 20200827 (ETAD SM test data): ETAD referenceTauMid 5.72222915377524829E-03
        annotation.addElement(slcAnnotation("s1b-s4-slc-vv.xml", "S4", 5.559837294462708e-03, 18287,
                9, 1.650168040094962e+03, 5.630208336000000e+07, false));
        final MetadataElement elem = S1BistaticCorrection.createElement(orig);
        final MetadataElement e = elem.getElement("S4");
        assertEquals(5.72222915377524829E-03, e.getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-12);
        assertEquals(S1BistaticCorrection.TAU_MID_OWN_SWATH, e.getAttributeString(S1BistaticCorrection.TAU_MID_SOURCE));
        assertFalse(S1BistaticCorrection.fromElement(elem).isTauMidApproximate());
        // ETAD annotation: mean bistatic azimuth shift -2.68254785245833577E-04 s; at mid-swath the model gives
        final double atMid = S1BistaticCorrection.fromElement(elem).getAzimuthTimeOffset(5.72222915377524829E-03);
        assertEquals(-2.68254785245833577E-04, atMid, 2e-7);
    }

    @Test
    @STTM("SNAP-4397")
    public void mergeReunitesSplitSwaths() {
        final MetadataElement a = absRootWithElement(slcOrigRoot(3));
        final MetadataElement b = absRootWithElement(slcOrigRoot(3));
        S1BistaticCorrection.retainSwath(a, "IW1");
        S1BistaticCorrection.retainSwath(b, "IW2");
        final MetadataElement target = absRootWithElement(slcOrigRoot(3));
        S1BistaticCorrection.retainSwath(target, "IW1");     // what ProductUtils.copyMetadata of source 0 leaves
        S1BistaticCorrection.mergeSwaths(target, a, b);
        final S1BistaticCorrection model = S1BistaticCorrection.fromElement(target.getElement(S1BistaticCorrection.ELEMENT));
        assertArrayEquals(new String[]{"IW1", "IW2"}, model.getSwathNames());
    }

    /**
     * A product from an older SNAP has no element. TOPSAR-Split builds it from all sub-swaths' annotations
     * before pruning them, so the split IW1 keeps IW2's exact mid-swath time.
     */
    @Test
    @STTM("SNAP-4397")
    public void ensureElementBeforePruningKeepsTheReferenceTauMid() {
        final MetadataElement orig = slcOrigRoot(3);
        final double iw2TauMid = S1BistaticCorrection.createElement(orig).getElement("IW2")
                .getAttributeDouble(S1BistaticCorrection.TAU_MID);
        final MetadataElement absRoot = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        S1BistaticCorrection.ensureElement(absRoot, orig);
        S1BistaticCorrection.retainSwath(absRoot, "IW1");
        final MetadataElement iw1 = absRoot.getElement(S1BistaticCorrection.ELEMENT).getElement("IW1");
        assertEquals(iw2TauMid, iw1.getAttributeDouble(S1BistaticCorrection.TAU_MID), 0);
        assertEquals(S1BistaticCorrection.TAU_MID_REFERENCE_SWATH, iw1.getAttributeString(S1BistaticCorrection.TAU_MID_SOURCE));

        // an existing element is left alone
        final MetadataElement kept = absRoot.getElement(S1BistaticCorrection.ELEMENT);
        S1BistaticCorrection.ensureElement(absRoot, slcOrigRoot(3));
        assertSame(kept, absRoot.getElement(S1BistaticCorrection.ELEMENT));
        assertArrayEquals(new String[]{"IW1"}, S1BistaticCorrection.fromElement(kept).getSwathNames());
        // nothing annotated: nothing added
        final MetadataElement bare = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        S1BistaticCorrection.ensureElement(bare, new MetadataElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA));
        assertNull(bare.getElement(S1BistaticCorrection.ELEMENT));
    }

    /**
     * Merge of Split products written by an older SNAP: each source has no element and only its own
     * sub-swath's annotation. The element is rebuilt per source, and IW2's exact mid-swath time replaces
     * IW1's own-swath approximation.
     */
    @Test
    @STTM("SNAP-4397")
    public void mergeRebuildsLegacySourcesWithTheReferenceTauMid() {
        final MetadataElement origIW1 = slcOrigRootOf(0);
        final MetadataElement origIW2 = slcOrigRootOf(1);
        final double iw2Mid = SRT[1] + (NS[1] - 1) / (2 * FS);
        final MetadataElement a = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final MetadataElement b = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final MetadataElement target = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        S1BistaticCorrection.mergeSwaths(target, new MetadataElement[]{a, b}, new MetadataElement[]{origIW1, origIW2});

        final MetadataElement elem = target.getElement(S1BistaticCorrection.ELEMENT);
        final S1BistaticCorrection model = S1BistaticCorrection.fromElement(elem);
        assertArrayEquals(new String[]{"IW1", "IW2"}, model.getSwathNames());
        assertFalse(model.isTauMidApproximate());
        assertEquals("IW2", elem.getAttributeString(S1BistaticCorrection.REFERENCE_SWATH));
        assertEquals(iw2Mid, elem.getElement("IW1").getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-15);
        assertEquals(iw2Mid, elem.getElement("IW2").getAttributeDouble(S1BistaticCorrection.TAU_MID), 1e-15);
        // the sources' metadata is not modified
        assertNull(a.getElement(S1BistaticCorrection.ELEMENT));

        // without the reference sub-swath the approximation stays, and is flagged
        final MetadataElement t2 = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        S1BistaticCorrection.mergeSwaths(t2, new MetadataElement[]{a, b}, new MetadataElement[]{origIW1, slcOrigRootOf(2)});
        assertTrue(S1BistaticCorrection.fromElement(t2.getElement(S1BistaticCorrection.ELEMENT)).isTauMidApproximate());
    }

    @Test
    @STTM("SNAP-4397")
    public void residualGate() {
        assertTrue(S1BistaticCorrection.residualApplies(true, "SENTINEL-1A", false));
        assertFalse("ETAD azimuth correction in the pixels", S1BistaticCorrection.residualApplies(true, "SENTINEL-1B", true));
        assertFalse("no IPF bulk correction", S1BistaticCorrection.residualApplies(false, "SENTINEL-1B", false));
        assertFalse(S1BistaticCorrection.residualApplies(true, "RADARSAT-2", false));
        assertFalse(S1BistaticCorrection.residualApplies(true, null, false));
    }

    @Test
    @STTM("SNAP-4397")
    public void createForGeocodingFallbacks() {
        // element present
        MetadataElement absRoot = s1AbsRoot(slcOrigRoot(3), true);
        assertNotNull(S1BistaticCorrection.createForGeocoding(absRoot, null, "SENTINEL-1A", "test"));
        // not Sentinel-1, or ETAD applied
        assertNull(S1BistaticCorrection.createForGeocoding(absRoot, null, "RS2", "test"));
        absRoot.setAttributeInt(S1BistaticCorrection.ETAD_AZIMUTH_APPLIED, 1);
        assertNull(S1BistaticCorrection.createForGeocoding(absRoot, null, "SENTINEL-1A", "test"));
        // element missing: reconstructed from the original annotations
        final MetadataElement orig = slcOrigRoot(3);
        absRoot = s1AbsRoot(orig, false);
        assertNotNull(S1BistaticCorrection.createForGeocoding(absRoot, orig, "SENTINEL-1A", "test"));
        // nothing at all: no residual
        assertNull(S1BistaticCorrection.createForGeocoding(absRoot, null, "SENTINEL-1A", "test"));
        // old TOPSAR-Merge output: product spans IW1..IW3 but only IW1's annotation survived
        final MetadataElement iw1Only = slcOrigRoot(1);
        final MetadataElement merged = s1AbsRoot(iw1Only, false);
        merged.setAttributeInt(AbstractMetadata.num_samples_per_line, 60000);
        assertNull(S1BistaticCorrection.createForGeocoding(merged, iw1Only, "SENTINEL-1A", "test"));
        // old Split product of IW1: covered, approximate tau_mid
        final MetadataElement split = s1AbsRoot(iw1Only, false);
        split.setAttributeInt(AbstractMetadata.num_samples_per_line, NS[0]);
        final S1BistaticCorrection m = S1BistaticCorrection.createForGeocoding(split, iw1Only, "SENTINEL-1A", "test");
        assertNotNull(m);
        assertTrue(m.isTauMidApproximate());
    }

    // ---------------------------------------------------------------------------------------------

    private static MetadataElement s1AbsRoot(final MetadataElement orig, final boolean withElement) {
        final MetadataElement absRoot = withElement ? absRootWithElement(orig) : new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        absRoot.setAttributeInt(AbstractMetadata.bistatic_correction_applied, 1);
        absRoot.setAttributeInt(AbstractMetadata.srgr_flag, 0);
        absRoot.setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, SRT[0] * Constants.halfLightSpeed);
        absRoot.setAttributeDouble(AbstractMetadata.range_spacing, Constants.halfLightSpeed / FS);
        absRoot.setAttributeInt(AbstractMetadata.num_samples_per_line, 67000);   // IW1 near to IW3 far is 67374 samples
        return absRoot;
    }

    private static MetadataElement absRootWithElement(final MetadataElement orig) {
        final MetadataElement absRoot = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        S1BistaticCorrection.addToAbstractedMetadata(absRoot, orig);
        return absRoot;
    }

    /** Original_Product_Metadata with the first {@code n} sub-swath SLC annotations (VV and VH). */
    private static MetadataElement slcOrigRoot(final int n) {
        final MetadataElement orig = new MetadataElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA);
        final MetadataElement annotation = new MetadataElement("annotation");
        orig.addElement(annotation);
        for (int s = 0; s < n; s++) {
            for (String pol : new String[]{"vv", "vh"}) {
                annotation.addElement(slcAnnotation("s1a-" + SW[s].toLowerCase() + "-slc-" + pol + ".xml",
                        SW[s], SRT[s], NS[s], RANK[s], PRF[s], FS, true));
            }
        }
        return orig;
    }

    /** Original_Product_Metadata with only sub-swath {@code s}'s annotations, as an old Split product keeps. */
    private static MetadataElement slcOrigRootOf(final int s) {
        final MetadataElement orig = new MetadataElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA);
        final MetadataElement annotation = new MetadataElement("annotation");
        orig.addElement(annotation);
        annotation.addElement(slcAnnotation("s1a-" + SW[s].toLowerCase() + "-slc-vv.xml",
                SW[s], SRT[s], NS[s], RANK[s], PRF[s], FS, true));
        return orig;
    }

    private static MetadataElement slcAnnotation(final String file, final String swath, final double srt, final int ns,
                                                 final int rank, final double prf, final double fs, final boolean tops) {
        final MetadataElement product = new MetadataElement("product");
        final MetadataElement ads = add(product, "adsHeader");
        ads.setAttributeString("swath", swath);
        ads.setAttributeString("productType", "SLC");
        final MetadataElement general = add(product, "generalAnnotation");
        add(general, "productInformation").setAttributeString("rangeSamplingRate", Double.toString(fs));
        general.addElement(downlinkList(new String[]{swath}, new int[]{rank}, new double[]{prf}));
        final MetadataElement info = add(add(product, "imageAnnotation"), "imageInformation");
        info.setAttributeString("slantRangeTime", Double.toString(srt));
        info.setAttributeString("numberOfSamples", Integer.toString(ns));
        final MetadataElement burstList = add(add(product, "swathTiming"), "burstList");
        if (tops) {
            for (int b = 0; b < 2; b++) {
                final MetadataElement burst = add(burstList, "burst");
                // first/last valid sample per line, -1 for invalid lines; max first = 100, min last = ns-120
                add(burst, "firstValidSample").setAttributeString("firstValidSample", "-1 " + (90 + b * 10) + " 95 -1");
                add(burst, "lastValidSample").setAttributeString("lastValidSample", "-1 " + (ns - 120) + " " + (ns - 110) + " -1");
            }
        }
        final MetadataElement annot = new MetadataElement(file);
        annot.addElement(product);
        return annot;
    }

    /** Rosamond GRD 20250427 VV: three downlink entries, swathMerge bounds, one GRSR polynomial. */
    private static MetadataElement grdOrigRoot() {
        final MetadataElement product = new MetadataElement("product");
        final MetadataElement ads = add(product, "adsHeader");
        ads.setAttributeString("swath", "IW");
        ads.setAttributeString("productType", "GRD");
        final MetadataElement general = add(product, "generalAnnotation");
        add(general, "productInformation").setAttributeString("rangeSamplingRate", Double.toString(FS));
        general.addElement(downlinkList(SW, RANK, PRF));
        final MetadataElement info = add(add(product, "imageAnnotation"), "imageInformation");
        info.setAttributeString("rangePixelSpacing", "1.000000e+01");
        info.setAttributeString("numberOfSamples", "25571");
        info.setAttributeString("numberOfLines", "16717");
        final MetadataElement ccList = add(add(product, "coordinateConversion"), "coordinateConversionList");
        final MetadataElement cc = add(ccList, "coordinateConversion");
        cc.setAttributeString("gr0", "0.000000000000000e+00");
        add(cc, "grsrCoefficients").setAttributeString("grsrCoefficients",
                "799653.0475871257 0.5111419286094518 5.292164505929035e-07 -3.403623468872639e-13 "
                        + "4.079535717565299e-20 2.018692750935683e-25 -2.470374928706667e-31 "
                        + "1.179231212856882e-37 -2.991425104282902e-45");
        final MetadataElement mergeList = add(add(product, "swathMerging"), "swathMergeList");
        final int[][] bounds = {{0, 8609}, {8610, 17403}, {17404, 25570}};
        for (int s = 0; s < 3; s++) {
            final MetadataElement merge = add(mergeList, "swathMerge");
            merge.setAttributeString("swath", SW[s]);
            final MetadataElement b = add(add(merge, "swathBoundsList"), "swathBounds");
            b.setAttributeString("firstAzimuthLine", "0");
            b.setAttributeString("lastAzimuthLine", "16716");
            b.setAttributeString("firstRangeSample", Integer.toString(bounds[s][0]));
            b.setAttributeString("lastRangeSample", Integer.toString(bounds[s][1]));
        }
        final MetadataElement orig = new MetadataElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA);
        final MetadataElement annotation = add(orig, "annotation");
        add(annotation, "s1a-iw-grd-vv.xml").addElement(product);
        return orig;
    }

    private static MetadataElement downlinkList(final String[] swaths, final int[] ranks, final double[] prfs) {
        final MetadataElement list = new MetadataElement("downlinkInformationList");
        for (int i = 0; i < swaths.length; i++) {
            final MetadataElement dl = add(list, "downlinkInformation");
            dl.setAttributeString("swath", swaths[i]);
            dl.setAttributeString("prf", Double.toString(prfs[i]));
            add(dl, "downlinkValues").setAttributeString("rank", Integer.toString(ranks[i]));
        }
        return list;
    }

    private static MetadataElement add(final MetadataElement parent, final String name) {
        final MetadataElement e = new MetadataElement(name);
        parent.addElement(e);
        return e;
    }
}
