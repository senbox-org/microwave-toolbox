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
package eu.esa.sar.iogdal.support;

import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** The JAXA GeoTIFF summary, LUT and product ID, without a product. */
public class TestJaxaGeoTiff {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void calibrationFactorIsMinusTenLogOfTheLut() throws IOException {
        // as JAXA's PALSAR-2 L1.5 LUT: a leading 0, then 10^8.3 for every range pixel
        assertEquals(-83.0, JaxaGeoTiff.calibrationFactorDb(
                List.of(" 0.000000000000000E+00", " 1.995262314968883E+08", " 1.995262314968883E+08"), "LUT"), 1e-6);
    }

    @Test
    public void calibrationFactorComesFromTheLutBesideTheImage() throws IOException {
        final File image = folder.newFile("IMG-HV-ALOS2004060740-140620-UBDL1.5GUA.tif");
        Files.write(new File(folder.getRoot(), "LUT-HV-ALOS2004060740-140620-UBDL1.5GUA.txt").toPath(),
                List.of(" 0.0", " 1.0E+08"));
        assertEquals(-80.0, JaxaGeoTiff.calibrationFactorDb(image), 1e-9);
        assertNull(JaxaGeoTiff.calibrationFactorDb(folder.newFile("IMG-HH-ALOS2004060740-140620-UBDL1.5GUA.tif")));
    }

    @Test(expected = IOException.class)
    public void anEmptyLutRaises() throws IOException {
        JaxaGeoTiff.calibrationFactorDb(List.of(" 0.0"), "LUT");
    }

    @Test
    public void lookSideAndPassFromTheProductId() {
        assertEquals("left", JaxaGeoTiff.lookSide("UBDL1.5GUA"));
        assertEquals("ASCENDING", JaxaGeoTiff.pass("UBDL1.5GUA"));
        assertEquals("right", JaxaGeoTiff.lookSide("HBQR1.1__D"));
        assertEquals("DESCENDING", JaxaGeoTiff.pass("HBQR1.1__D"));
        assertNull(JaxaGeoTiff.lookSide("UBD"));
        assertNull(JaxaGeoTiff.pass(null));
    }

    @Test
    public void polarizationFromTheImageName() {
        assertEquals("HV", JaxaGeoTiff.polarization("IMG-HV-ALOS2004060740-140620-UBDL1.5GUA.tif"));
    }

    /** LUTs that disagree, or that cannot be read, leave the product uncalibratable; they failed the open. */
    @Test
    public void unusableLutsLeaveTheFactorUnset() throws IOException {
        final File hh = folder.newFile("IMG-HH-ALOS2004060740-140620-UBDL1.5GUA.tif");
        final File hv = folder.newFile("IMG-HV-ALOS2004060740-140620-UBDL1.5GUA.tif");
        Files.write(new File(folder.getRoot(), "LUT-HH-ALOS2004060740-140620-UBDL1.5GUA.txt").toPath(),
                List.of(" 0.0", " 1.0E+08"));
        Files.write(new File(folder.getRoot(), "LUT-HV-ALOS2004060740-140620-UBDL1.5GUA.txt").toPath(),
                List.of(" 0.0", " 1.0E+09"));
        final org.esa.snap.core.datamodel.MetadataElement absRoot =
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.addAbstractedMetadataHeader(
                        new org.esa.snap.core.datamodel.MetadataElement("root"));
        eu.esa.sar.iogdal.alos2.Alos2GeoTiffProductReader.setCalibrationFactor(absRoot, List.of(hh, hv), java.util.Map.of());
        assertEquals(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.NO_METADATA, absRoot.getAttributeDouble(
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.calibration_factor), 0);

        eu.esa.sar.iogdal.alos2.Alos2GeoTiffProductReader.setCalibrationFactor(absRoot, List.of(hh), java.util.Map.of());
        assertEquals(-80.0, absRoot.getAttributeDouble(
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.calibration_factor), 1e-9);
    }

    /** ALOS-4 L2.1 comes without a LUT and states the factor in its summary. A LUT, when there is one, wins. */
    @Test
    public void calibrationFactorComesFromTheSummaryWithoutALut() throws IOException {
        final File hh = folder.newFile("IMG-HH-ALOS40182900250502UWDPRD0107-2.1GU-.tif");
        assertEquals(-83.0, factor(hh, "-83.000"), 1e-9);
        assertEquals("not a number", AbstractMetadata.NO_METADATA, factor(hh, "n/a"), 0);
        assertEquals("blank", AbstractMetadata.NO_METADATA, factor(hh, ""), 0);

        Files.write(new File(folder.getRoot(), "LUT-HH-ALOS40182900250502UWDPRD0107-2.1GU-.txt").toPath(),
                List.of("1.0E+08"));
        assertEquals("the LUT wins", -80.0, factor(hh, "-83.000"), 1e-9);
    }

    private static double factor(final File image, final String summaryFactor) {
        final org.esa.snap.core.datamodel.MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(
                new org.esa.snap.core.datamodel.MetadataElement("root"));
        eu.esa.sar.iogdal.alos2.Alos2GeoTiffProductReader.setCalibrationFactor(absRoot, List.of(image),
                java.util.Map.of("Pdi_CalibrationFactor", summaryFactor));
        return absRoot.getAttributeDouble(AbstractMetadata.calibration_factor);
    }

    @Test
    public void gcpsMustBeGeographic() throws Exception {
        org.junit.Assert.assertTrue(GDALTileImages.isGeographic(""));
        org.junit.Assert.assertTrue(GDALTileImages.isGeographic(
                org.geotools.referencing.CRS.decode("EPSG:4326").toWKT()));
        org.junit.Assert.assertFalse(GDALTileImages.isGeographic(
                org.geotools.referencing.CRS.decode("EPSG:32633").toWKT()));
    }
}
