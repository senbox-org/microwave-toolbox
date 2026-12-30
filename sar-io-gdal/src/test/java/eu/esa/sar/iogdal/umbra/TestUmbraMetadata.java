/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.iogdal.umbra;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Unit tests of the Umbra JSON schema mapping, on real delivery metadata kept as test resources.
 */
public class TestUmbraMetadata {

    static JSONObject load(String resource) throws Exception {
        try (Reader r = new InputStreamReader(TestUmbraMetadata.class.getResourceAsStream(resource), StandardCharsets.UTF_8)) {
            return (JSONObject) new JSONParser().parse(r);
        }
    }

    private static void assertTime(String expected, ProductData.UTC actual) {
        assertNotNull(actual);
        assertEquals(expected, actual.format());
    }

    @Test
    @STTM("SNAP-4345")
    public void parseTimeKeepsMicrosecondsAndAcceptsEveryUmbraVariant() {
        assertTime("01-APR-2023 02:38:32.735236", UmbraMetadata.parseTime("2023-04-01T02:38:32.735236+00:00"));
        assertTime("14-JAN-2025 10:33:27.000000", UmbraMetadata.parseTime("2025-01-14T10:33:27+00:00"));
        assertTime("14-JAN-2025 10:33:27.000000", UmbraMetadata.parseTime("2025-01-14T10:33:27Z"));
        assertTime("14-JAN-2025 10:33:32.200000", UmbraMetadata.parseTime("2025-01-14T10:33:32.200000Z"));
        assertTime("08-AUG-2023 23:44:12.000000", UmbraMetadata.parseTime("2023-08-08T23:44:12"));
        assertTime("28-SEP-2024 14:56:06.199999", UmbraMetadata.parseTime("2024-09-28 14:56:06.199999+00:00"));
        assertTime("28-SEP-2024 12:56:06.500000", UmbraMetadata.parseTime("2024-09-28T14:56:06.5+02:00"));
        assertNull(UmbraMetadata.parseTime(null));
    }

    @Test
    @STTM("SNAP-4345")
    public void camelCaseV100() throws Exception {
        UmbraMetadata m = UmbraMetadata.parse(load("v1.0.0_2023-04-01-02-38-30_UMBRA-05_METADATA.json"), null);
        assertEquals(10138, (int) m.numRows);
        assertEquals(10137, (int) m.numCols);
        assertTime("01-APR-2023 02:38:32.735236", m.startTime);
        assertTime("01-APR-2023 02:38:34.969248", m.endTime);
        assertEquals("VV", m.polarization);
        assertEquals(9799.999341834335, m.radarFrequencyMHz, 1e-9);
        assertEquals("left", m.lookDirection);
        assertEquals(20.59532532912381, m.incidenceAngleDeg, 1e-12);
        assertEquals(8.9736682707277, m.sceneCentreLatLon[0], 1e-12);
        assertEquals(-79.58138191548136, m.sceneCentreLatLon[1], 1e-12);
        assertEquals(UmbraMetadata.ASCENDING, m.pass);
        assertEquals("SPOTLIGHT", m.acquisitionMode);
    }

    @Test
    @STTM("SNAP-4345")
    public void passComesFromTheOrbitNotTheInvertedSatelliteTrackLabel() throws Exception {
        // labelled DESCENDING, but the SICD of this collect (and the ARP polynomial in this JSON) is ascending
        UmbraMetadata m = UmbraMetadata.parse(load("v1.0.0_2023-05-08-02-50-44_UMBRA-05_METADATA.json"), null);
        assertEquals(UmbraMetadata.ASCENDING, m.pass);
        assertEquals("right", m.lookDirection);
        assertTime("08-MAY-2023 02:50:46.644756", m.startTime);
    }

    @Test
    @STTM("SNAP-4345")
    public void camelCaseV200WholeSecondStart() throws Exception {
        UmbraMetadata m = UmbraMetadata.parse(load("v2.0.0_2025-01-14-10-33-26_UMBRA-09_METADATA.json"), null);
        assertTime("14-JAN-2025 10:33:27.000000", m.startTime);
        assertTime("14-JAN-2025 10:33:37.298360", m.endTime);
        assertEquals(22859, (int) m.numRows);
        assertEquals(UmbraMetadata.DESCENDING, m.pass);
        assertEquals("VV", m.polarization);
    }

    @Test
    @STTM("SNAP-4345")
    public void snakeCaseV120() throws Exception {
        UmbraMetadata m = UmbraMetadata.parse(load("v1.2.0_2023-08-08-23-44-11_UMBRA-06_METADATA.json"), null);
        assertEquals(40367, (int) m.numRows);
        assertEquals(40365, (int) m.numCols);
        assertTime("08-AUG-2023 23:44:12.000000", m.startTime);
        assertNull(m.endTime);
        assertEquals("left", m.lookDirection);
        assertEquals(UmbraMetadata.DESCENDING, m.pass); // the London SICD orbit is descending
        assertEquals(90 - Math.toDegrees(0.5685771186765807), m.incidenceAngleDeg, 1e-9);
        assertEquals(51.5, m.sceneCentreLatLon[0], 0.05);
        assertEquals(-0.13, m.sceneCentreLatLon[1], 0.05);
        assertEquals(1.0278782610487411, m.rangeLooks, 0);
        assertNull("1.2.0 has no polarization", m.polarization);
    }

    @Test
    @STTM("SNAP-4345")
    public void snakeCaseMM350() throws Exception {
        UmbraMetadata m = UmbraMetadata.parse(load("v3.50.0_2024-09-28-14-55-52_UMBRA-06_MM.json"), null);
        assertEquals(16001, (int) m.numRows);
        assertEquals(16001, (int) m.numCols);
        assertTime("28-SEP-2024 14:55:53.000000", m.startTime);
        assertTime("28-SEP-2024 14:56:06.199999", m.endTime);
        assertEquals("left", m.lookDirection);
        assertEquals("SPOTLIGHT", m.acquisitionMode);
        assertEquals(35.44, m.sceneCentreLatLon[0], 0.05);
        assertEquals(-82.18, m.sceneCentreLatLon[1], 0.05);
        assertNotNull(m.pass);
    }

    @Test
    @STTM("SNAP-4345")
    public void stacOnly() throws Exception {
        UmbraMetadata m = UmbraMetadata.parse(null, load("stac_2025-01-14-10-33-26_UMBRA-09.stac.v2.json"));
        assertTime("14-JAN-2025 10:33:27.000000", m.startTime);
        assertTime("14-JAN-2025 10:33:37.400000", m.endTime);
        assertEquals("VV", m.polarization);
        assertEquals(9764.325536965515, m.radarFrequencyMHz, 1e-9);
        assertEquals("right", m.lookDirection);
        assertEquals(UmbraMetadata.DESCENDING, m.pass);
        assertEquals(43.83380454191405, m.incidenceAngleDeg, 1e-12);
        assertEquals(51.26, m.sceneCentreLatLon[0], 0.02);
        assertEquals(4.35, m.sceneCentreLatLon[1], 0.02);
    }

    @Test
    @STTM("SNAP-4345")
    public void stacFillsWhatThePrimaryLacks() throws Exception {
        UmbraMetadata m = UmbraMetadata.parse(load("v1.2.0_2023-08-08-23-44-11_UMBRA-06_METADATA.json"),
                load("stac_2025-01-14-10-33-26_UMBRA-09.stac.v2.json"));
        assertTime("08-AUG-2023 23:44:12.000000", m.startTime); // primary wins
        assertEquals("VV", m.polarization);                     // filled from STAC
        assertEquals(UmbraMetadata.DESCENDING, m.pass);
    }

    @Test
    @STTM("SNAP-4345")
    public void passDerivations() {
        // z = 1000 + 7450 t : moving north
        assertEquals(UmbraMetadata.ASCENDING, UmbraMetadata.passFromArp(new double[]{1000, 7450, -1}, 1.0));
        assertEquals(UmbraMetadata.DESCENDING, UmbraMetadata.passFromArp(new double[]{1000, -7450, 1}, 1.0));
        // platform ground point due west of a right-looking scene -> heading north
        assertEquals(UmbraMetadata.ASCENDING, UmbraMetadata.passFromGeometry(Math.toRadians(-90), "R"));
        assertEquals(UmbraMetadata.DESCENDING, UmbraMetadata.passFromGeometry(Math.toRadians(-90), "L"));
        assertEquals(UmbraMetadata.ASCENDING, UmbraMetadata.passFromGeometry(Math.toRadians(90), "L"));
    }

    /** An empty string in the JSON failed the whole product: MetadataElement.setAttributeString refuses one. */
    @Test
    public void emptyJsonStringsBecomeMetadata() throws Exception {
        final MetadataElement elem = UmbraProductDirectory.toElement("ProductMetadata", (JSONObject) new JSONParser().parse(
                "{\"title\": \"\", \"names\": [\"\", \"b\"], \"sku\": \"SIDD\"}"));
        assertEquals("-", elem.getAttributeString("title"));
        assertEquals("-", elem.getElement("names").getAttributeString("names1"));
        assertEquals("b", elem.getElement("names").getAttributeString("names2"));
        assertEquals("SIDD", elem.getAttributeString("sku"));
    }
}
