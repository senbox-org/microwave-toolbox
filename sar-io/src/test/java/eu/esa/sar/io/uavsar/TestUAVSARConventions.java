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
package eu.esa.sar.io.uavsar;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** UAVSAR conventions (review 3f). Data-free. */
public class TestUAVSARConventions {

    @Test
    @STTM("SNAP-4412")
    public void mlcBandsAreScaledToSnapC3Basis() {
        // SNAP C3 basis k = [HH, sqrt(2)·HV, VV]; UAVSAR MLC files hold lexicographic products
        final UAVSARReader.ProductTypes mlc = UAVSARReader.ProductTypes.MLC;
        assertEquals(1.0, UAVSARReader.c3BasisFactor(mlc, "C11"), 0);
        assertEquals(2.0, UAVSARReader.c3BasisFactor(mlc, "C22"), 0);
        assertEquals(1.0, UAVSARReader.c3BasisFactor(mlc, "C33"), 0);
        assertEquals(Math.sqrt(2), UAVSARReader.c3BasisFactor(mlc, "C12_real"), 0);
        assertEquals(Math.sqrt(2), UAVSARReader.c3BasisFactor(mlc, "C12_imag"), 0);
        assertEquals(Math.sqrt(2), UAVSARReader.c3BasisFactor(mlc, "C23_real"), 0);
        assertEquals(Math.sqrt(2), UAVSARReader.c3BasisFactor(mlc, "C23_imag"), 0);
        assertEquals(1.0, UAVSARReader.c3BasisFactor(mlc, "C13_real"), 0);
        assertEquals(1.0, UAVSARReader.c3BasisFactor(UAVSARReader.ProductTypes.SLC, "C22"), 0);
        // GRD holds the same cross products, ground projected: same basis change (was left unscaled)
        final UAVSARReader.ProductTypes grd = UAVSARReader.ProductTypes.GRD;
        assertEquals(2.0, UAVSARReader.c3BasisFactor(grd, "C22"), 0);
        assertEquals(Math.sqrt(2), UAVSARReader.c3BasisFactor(grd, "C12_imag"), 0);
        assertEquals(Math.sqrt(2), UAVSARReader.c3BasisFactor(grd, "C23_real"), 0);
        assertEquals(1.0, UAVSARReader.c3BasisFactor(grd, "C13_real"), 0);
    }

    @Test
    @STTM("SNAP-4412")
    public void acquisitionTimeIsReadOnA24HourClock() {
        // readAnnotation joins the value tokens without spaces: "27-Jan-2010 12:31:05 UTC" -> "27-Jan-201012:31:05UTC";
        // with the 12-hour "hh" pattern 12:31 was read as 00:31
        final MetadataElement ann = new MetadataElement("Annotation");
        ann.setAttributeString("DateofAcquisition", "27-Jan-201012:31:05UTC");
        final MetadataElement root = new MetadataElement("root");
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(root);
        UAVSARReader.setAttribUTC(abs, ann, AbstractMetadata.first_line_time, "DateofAcquisition", UAVSARReader.ACQUISITION_DATE_PATTERN);
        final ProductData.UTC utc = abs.getAttributeUTC(AbstractMetadata.first_line_time);
        assertEquals("27-JAN-2010 12:31:05.000000", utc.format());
    }
}
