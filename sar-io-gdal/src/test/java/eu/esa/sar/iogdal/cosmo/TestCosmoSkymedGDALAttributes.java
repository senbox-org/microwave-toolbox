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
package eu.esa.sar.iogdal.cosmo;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Missing or malformed attributes do not abort the open (review 3f). Data-free. */
public class TestCosmoSkymedGDALAttributes {

    @Test
    @STTM("SNAP-4412")
    public void presentMissingAndMalformedAttributes() {
        final MetadataElement elem = new MetadataElement("attribs");
        elem.setAttributeString("Orbit Number", " 1234 ");
        elem.setAttributeString("PRF", "3000.5");
        elem.setAttributeString("Broken", "n/a");

        assertEquals(1234, CosmoSkymedGDALProductDirectory.getInt(elem, "Orbit Number"));
        assertEquals(3000.5, CosmoSkymedGDALProductDirectory.getDouble(elem, "PRF"), 0);
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.getInt(elem, "Track Number"));
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.getDouble(elem, "Broken"), 0);
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.getDouble(null, "PRF"), 0);
    }

    @Test
    @STTM("SNAP-4412")
    public void noMetadataSurvivesUnitConversion() {
        assertEquals(AbstractMetadata.NO_METADATA, CosmoSkymedGDALProductDirectory.perMillion(AbstractMetadata.NO_METADATA), 0);
        assertEquals(3.0, CosmoSkymedGDALProductDirectory.perMillion(3e6), 0);
    }

    @Test
    @STTM("SNAP-4412")
    public void requiredAttributeRaises() throws Exception {
        final MetadataElement elem = new MetadataElement("attribs");
        elem.setAttributeString("Rescaling Factor", "2.5");
        assertEquals(2.5, CosmoSkymedGDALProductDirectory.getRequiredDouble(elem, "Rescaling Factor"), 0);
        try {
            CosmoSkymedGDALProductDirectory.getRequiredDouble(elem, "Radar Frequency");
            org.junit.Assert.fail("missing required attribute must raise");
        } catch (java.io.IOException expected) {
            org.junit.Assert.assertTrue(expected.getMessage().contains("Radar Frequency"));
        }
    }

    /** One product's image: every tif in the folder used to become a band of the product. */
    @Test
    public void onlyTheProductsOwnImage() {
        final String header = "CSG_SSAR1_DGM_B_0101_STR_012_HH_RD.attribs.xml";
        org.junit.Assert.assertTrue(CosmoSkymedGDALProductDirectory.isImageOf(
                "csg_ssar1_dgm_b_0101_str_012_hh_rd.img.tif", header));
        org.junit.Assert.assertTrue(CosmoSkymedGDALProductDirectory.isImageOf(
                "CSG_SSAR1_DGM_B_0101_STR_012_HH_RD.IMG.tiff", header));
        org.junit.Assert.assertFalse(CosmoSkymedGDALProductDirectory.isImageOf(
                "CSG_SSAR1_DGM_B_0101_STR_012_HV_RD.IMG.tif", header));
        org.junit.Assert.assertFalse(CosmoSkymedGDALProductDirectory.isImageOf(
                "CSG_SSAR1_DGM_B_0101_STR_012_HH_RD.QLK.tif", header));
    }

    @Test
    public void zeroDopplerTimesAreAfterTheReference() {
        final org.esa.snap.core.datamodel.ProductData.UTC reference =
                new org.esa.snap.core.datamodel.ProductData.UTC(7000.0);
        final MetadataElement img = new MetadataElement("IMG");
        org.junit.Assert.assertNull(CosmoSkymedGDALProductDirectory.ZeroDopplerTimes.of(reference, img));
        img.setAttributeString("Zero Doppler Azimuth First Time", "86.4");
        img.setAttributeString("Zero Doppler Azimuth Last Time", "172.8");
        final CosmoSkymedGDALProductDirectory.ZeroDopplerTimes times =
                CosmoSkymedGDALProductDirectory.ZeroDopplerTimes.of(reference, img);
        assertEquals(7000.001, times.first().getMJD(), 1e-9);
        assertEquals(7000.002, times.last().getMJD(), 1e-9);
        org.junit.Assert.assertNull(CosmoSkymedGDALProductDirectory.ZeroDopplerTimes.of(null, img));
    }

    /** The header's Line Time Interval is rounded to 6 decimals: used only when nothing better is known. */
    @Test
    public void roundedLineTimeIntervalYieldsToTheZeroDopplerTimes() {
        org.junit.Assert.assertFalse(CosmoSkymedGDALProductDirectory.keepsAnnotatedLineTimeInterval(1.8e-4, true, "DGM_B"));
        org.junit.Assert.assertTrue(CosmoSkymedGDALProductDirectory.keepsAnnotatedLineTimeInterval(1.8e-4, false, "DGM_B"));
        org.junit.Assert.assertTrue("map rows are not lines in time",
                CosmoSkymedGDALProductDirectory.keepsAnnotatedLineTimeInterval(1.8e-4, true, "GEC_B"));
        org.junit.Assert.assertFalse(CosmoSkymedGDALProductDirectory.keepsAnnotatedLineTimeInterval(
                AbstractMetadata.NO_METADATA, false, "GEC_B"));
        org.junit.Assert.assertFalse(CosmoSkymedGDALProductDirectory.keepsAnnotatedLineTimeInterval(0, false, "DGM_B"));
    }

    /** As the HDF5 reader: the ground projection reference range added to c0, ci divided by spacing^i. */
    @Test
    public void srgrFromTheGroundToSlantPolynomial() {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(new MetadataElement("root"));
        final MetadataElement rootElem = new MetadataElement("_ROOT_");
        CosmoSkymedGDALProductDirectory.addSRGRCoefficients(absRoot, rootElem, AbstractMetadata.NO_METADATA_UTC, 2.5);
        assertEquals("nothing without the attributes", 0,
                absRoot.getElement(AbstractMetadata.srgr_coefficients).getNumElements());

        rootElem.setAttributeString("Ground to Slant Polynomial", "10 0.5 0.25");
        rootElem.setAttributeString("Reference Slant Range", "1");   // the calibration reference: not this
        CosmoSkymedGDALProductDirectory.addSRGRCoefficients(absRoot, rootElem, AbstractMetadata.NO_METADATA_UTC, 2.5);
        assertEquals("not from the calibration reference range", 0,
                absRoot.getElement(AbstractMetadata.srgr_coefficients).getNumElements());
        rootElem.setAttributeString("Ground Projection Polynomial Reference Range", "800000");
        CosmoSkymedGDALProductDirectory.addSRGRCoefficients(absRoot, rootElem, AbstractMetadata.NO_METADATA_UTC, 2.5);
        final AbstractMetadata.SRGRCoefficientList[] srgr = AbstractMetadata.getSRGRCoefficients(absRoot);
        assertEquals(1, srgr.length);
        org.junit.Assert.assertArrayEquals(new double[]{800010, 0.5 / 2.5, 0.25 / 6.25}, srgr[0].coefficients, 1e-12);
    }

    /** First-generation products have no IMG: S01's image holds the image attributes, as in the HDF5 reader. */
    @Test
    public void firstGenerationImageAttributesAreOnS01() {
        final org.esa.snap.core.datamodel.MetadataElement hdf5 = new org.esa.snap.core.datamodel.MetadataElement("HDF5Attributes");
        final org.esa.snap.core.datamodel.MetadataElement s01 = new org.esa.snap.core.datamodel.MetadataElement("S01");
        final org.esa.snap.core.datamodel.MetadataElement sbi = new org.esa.snap.core.datamodel.MetadataElement("SBI");
        s01.addElement(sbi);
        hdf5.addElement(s01);
        org.junit.Assert.assertSame(sbi, CosmoSkymedGDALProductDirectory.imageAttributes(hdf5, s01));
        final org.esa.snap.core.datamodel.MetadataElement img = new org.esa.snap.core.datamodel.MetadataElement("IMG");
        hdf5.addElement(img);
        org.junit.Assert.assertSame("second generation", img, CosmoSkymedGDALProductDirectory.imageAttributes(hdf5, s01));
        org.junit.Assert.assertNull(CosmoSkymedGDALProductDirectory.imageAttributes(
                new org.esa.snap.core.datamodel.MetadataElement("HDF5Attributes"), null));
    }
}
