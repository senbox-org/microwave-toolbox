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
package eu.esa.sar.iogdal.iceye;

import org.esa.snap.core.datamodel.ProductData;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** The AML / CPX metadata walk and timing, without a product. */
public class TestIceyeAMLCPXMetadata {

    private static final String SEP = IceyeConstants.SEP;

    /** A missing key on the way spun for ever. */
    @Test(timeout = 5000)
    public void aMissingIntermediateKeyIsNull() throws Exception {
        final JSONObject json = (JSONObject) new JSONParser().parse("{\"a\":{\"b\":{\"c\":28}},\"x\":3}");
        assertEquals(28L, IceyeAMLCPXProductReader.getFromJSON(json, "a" + SEP + "b" + SEP + "c"));
        assertNull(IceyeAMLCPXProductReader.getFromJSON(json, "a" + SEP + "missing" + SEP + "c"));
        assertNull("not an object on the way", IceyeAMLCPXProductReader.getFromJSON(json, "x" + SEP + "c"));
        // json-simple's Long for an integer literal is a number too
        assertEquals(28.0, IceyeAMLCPXProductReader.toDouble(
                IceyeAMLCPXProductReader.getFromJSON(json, "a" + SEP + "b" + SEP + "c")), 0);
    }

    @Test
    public void lineTimeIntervalFromTheFirstAndLastLines() {
        final ProductData.UTC first = new ProductData.UTC(7000.0);
        final ProductData.UTC last = new ProductData.UTC(7000.0 + 9.0 / 86400);
        assertEquals(1.0, IceyeAMLCPXProductReader.lineTimeInterval(first, last, 10, 5000.0), 1e-6);   // MJD near 7000 d: ~1e-9 s
        assertEquals("1 / PRF without the times", 2e-4,
                IceyeAMLCPXProductReader.lineTimeInterval(null, last, 10, 5000.0), 1e-12);
    }

    @Test
    public void polarizationIsAnArrayOrAString() throws Exception {
        assertEquals("VV", IceyeAMLCPXProductReader.polarization(new JSONParser().parse("[\"VV\"]")));
        assertEquals("a plain string was a ClassCastException", "HH", IceyeAMLCPXProductReader.polarization("HH"));
        try {
            IceyeAMLCPXProductReader.polarization(null);
            org.junit.Assert.fail("no polarization was accepted");
        } catch (IllegalArgumentException expected) {
            // raised
        }
    }

    @Test
    public void centroidFitNeedsTwoEstimates() {
        final double[] model = IceyeOpenDataMetadata.fitCentroid(new double[]{-1, 0, 1}, new double[]{10, 20, 30});
        assertEquals(20.0, model[0], 1e-9);
        assertEquals(10.0, model[1], 1e-9);
        assertNull(IceyeOpenDataMetadata.fitCentroid(new double[]{0}, new double[]{5}));
    }
}
