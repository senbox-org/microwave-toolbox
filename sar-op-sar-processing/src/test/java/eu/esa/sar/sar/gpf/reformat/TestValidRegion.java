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
package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TestValidRegion {

    @Test
    @STTM("SNAP-4345")
    public void wholeImageTrimmedKeepsTheInnerWindow() {
        final ValidRegion r = ValidRegion.whole(100, 80).trimmed(10, 20, 5, 15);
        assertTrue(r.contains(10, 5));
        assertTrue(r.contains(79, 64));
        assertFalse(r.contains(9, 40));
        assertFalse(r.contains(80, 40));
        assertFalse(r.contains(50, 4));
        assertFalse(r.contains(50, 65));
        assertFalse("outside the image", r.contains(-3, 40));
        assertFalse("not a number", r.contains(Double.NaN, 40));
    }

    @Test
    @STTM("SNAP-4345")
    public void shearedPolygonIsFollowedRowByRow() {
        final int w = 4000, h = 3000;
        final ValidRegion r = ValidRegion.polygon(TestFadedEdges.shearedPolygon(w, h), w, h);
        // left boundary x = 300 + 0.3 (y - 100)
        assertTrue(r.contains(301, 100));
        assertFalse(r.contains(298, 100));
        assertTrue(r.contains(300 + 0.3 * 2000 + 2, 2100));
        assertFalse("inside the bounding box, outside the polygon", r.contains(300 + 0.3 * 2000 - 3, 2100));
        assertFalse(r.contains(1000, 99));
        // a trim at the left moves the boundary in along x on every row
        final ValidRegion t = r.trimmed(200, 0, 0, 0);
        assertFalse(t.contains(300 + 0.3 * 2000 + 190, 2100));
        assertTrue(t.contains(300 + 0.3 * 2000 + 210, 2100));
        assertTrue("the other edges stay", t.contains(w - 102, 100));
    }

    @Test
    @STTM("SNAP-4345")
    public void outlinePointsLieOnTheTrimmedBoundary() {
        final int w = 4000, h = 3000;
        final ValidRegion t = ValidRegion.polygon(TestFadedEdges.shearedPolygon(w, h), w, h).trimmed(200, 50, 30, 40);
        final List<double[]> outline = t.outline(32);
        assertTrue(outline.size() > 100);
        double minX = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (double[] p : outline) {
            assertTrue(p[0] + "," + p[1], t.contains(p[0], p[1]));
            // one step further out along x or y leaves the region
            assertTrue("on the boundary " + p[0] + "," + p[1], !t.contains(p[0] - 1, p[1]) || !t.contains(p[0] + 1, p[1])
                    || !t.contains(p[0], p[1] - 1) || !t.contains(p[0], p[1] + 1));
            minX = Math.min(minX, p[0]);
            maxY = Math.max(maxY, p[1]);
        }
        // the first kept row (top trim 30) starts 0.3 * 30 px further right
        assertEquals(300 + 0.3 * 30 + 200, minX, 1.5);
        assertEquals(h - 101 - 40, maxY, 1);
    }

    @Test
    @STTM("SNAP-4345")
    public void trimmedAwayRegionIsEmpty() {
        assertTrue(ValidRegion.whole(100, 80).trimmed(60, 60, 0, 0).isEmpty());
        assertFalse(ValidRegion.whole(100, 80).trimmed(40, 40, 0, 0).isEmpty());
    }
}
