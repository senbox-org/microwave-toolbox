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
package eu.esa.microwave.dat.graphics;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TestGraphicShape {

    /** From the x extent, an arrow pointing left or up had a 5-pixel head. */
    @Test
    public void theHeadSizeDoesNotDependOnTheDirection() {
        final int right = GraphicShape.headSize(0, 0, 500, 0);
        assertEquals(50, right);
        assertEquals(right, GraphicShape.headSize(500, 0, 0, 0));
        assertEquals(right, GraphicShape.headSize(0, 500, 0, 0));
        assertEquals(5, GraphicShape.headSize(0, 0, 10, 0));
    }
}
