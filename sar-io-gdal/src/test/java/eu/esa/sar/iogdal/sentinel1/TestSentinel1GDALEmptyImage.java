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
package eu.esa.sar.iogdal.sentinel1;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** A measurement file of 0 bytes (interrupted download) raises; its bands went missing without a word. Data-free. */
public class TestSentinel1GDALEmptyImage {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4412")
    public void emptyMeasurementRaises() throws Exception {
        final File safe = tmp.newFolder("S1A_TEST.SAFE");
        final File measurement = new File(safe, "measurement");
        assertTrue(measurement.mkdir() && new File(measurement, "s1a-iw-grd-vv.tiff").createNewFile());
        final File manifest = new File(safe, "manifest.safe");
        assertTrue(manifest.createNewFile());
        final Sentinel1GDALProductDirectory directory = new Sentinel1GDALProductDirectory(manifest) {
            {
                productDir = com.bc.ceres.core.VirtualDir.create(safe);
            }
        };
        try {
            directory.addImageFile("measurement/s1a-iw-grd-vv.tiff", new MetadataElement("root"));
            fail("an empty measurement file was skipped");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("is empty"));
        }
    }
}
