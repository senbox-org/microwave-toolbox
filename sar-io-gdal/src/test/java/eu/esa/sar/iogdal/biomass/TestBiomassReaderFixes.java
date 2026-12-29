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
package eu.esa.sar.iogdal.biomass;

import org.esa.snap.core.datamodel.ProductData;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The BIOMASS reader's parts that need no product. */
public class TestBiomassReaderFixes {

    /** Spec 5.1: 255 for uint8 masks. The test type <= TYPE_INT32 gave them -9999 and signed integers 255. */
    @Test
    public void l2NoDataByType() {
        assertEquals(255, BiomassL2ProductDirectory.defaultNoDataValue(ProductData.TYPE_UINT8), 0);
        assertEquals(-9999, BiomassL2ProductDirectory.defaultNoDataValue(ProductData.TYPE_FLOAT32), 0);
        assertEquals(-9999, BiomassL2ProductDirectory.defaultNoDataValue(ProductData.TYPE_INT16), 0);
    }

    /** "annotation" was found under "annotation_primary/", so an STA product never read its primary annotation. */
    @Test
    public void aFolderIsNotThePrefixOfAnother() {
        assertTrue(BiomassProductDirectory.isAtOrUnder("p/annotation/a.xml", "p/annotation"));
        assertTrue(BiomassProductDirectory.isAtOrUnder("p/annotation/a.xml", "p/annotation/"));
        assertTrue(BiomassProductDirectory.isAtOrUnder("p/annotation", "p/annotation"));
        assertFalse(BiomassProductDirectory.isAtOrUnder("p/annotation_primary/a.xml", "p/annotation"));
    }

    @Test
    public void lutAxesAreMatchedByNameNotPrefix() {
        assertTrue(LutRegistration.isAxisNamed("slantRangeTime", "slantRangeTime"));
        assertTrue(LutRegistration.isAxisNamed("slantRangeTime_2", "slantRangeTime"));
        assertTrue(LutRegistration.isAxisNamed("slantRangeTime2", "slantRangeTime"));
        assertFalse(LutRegistration.isAxisNamed("slantRangeTimeOffset", "slantRangeTime"));
    }

    /** A NaN node spread into the pixels around it; it now gives way to its valid neighbours. */
    @Test
    public void bilinearSkipsNaNNodes() {
        final float[] lut = {1, 3, Float.NaN, 5};
        assertEquals(2.0, LutRegistration.bilinear(lut, 2, 2, 0.5, 0), 1e-12);
        final double v = LutRegistration.bilinear(lut, 2, 2, 0.5, 0.5);
        assertFalse(Double.isNaN(v));
        assertEquals((0.25 * 1 + 0.25 * 3 + 0.25 * 5) / 0.75, v, 1e-12);
        assertEquals(1.0, LutRegistration.bilinear(lut, 2, 2, 0, 0), 1e-12);
    }

    /** NaN and the variable's own fill become the reader's no-data, so fillNoDataNodes masks them too. */
    @Test
    public void unpackMasksNaNAndFillAndAppliesScale() {
        final ucar.nc2.Variable v = variable(new ucar.nc2.Attribute("_FillValue", -1f),
                new ucar.nc2.Attribute("scale_factor", 2f), new ucar.nc2.Attribute("add_offset", 1f));
        assertArrayEquals(new float[]{-9999, -9999, -9999, 7},
                BiomassProductDirectory.unpack(v, new float[]{Float.NaN, -1, -9999, 3}, -9999), 0);
    }

    private static ucar.nc2.Variable variable(final ucar.nc2.Attribute... attributes) {
        final ucar.nc2.NetcdfFile file = new ucar.nc2.NetcdfFile() { };
        final ucar.nc2.Variable v = new ucar.nc2.Variable(file, null, null, "sigmaNought");
        v.setDataType(ucar.ma2.DataType.FLOAT);
        for (ucar.nc2.Attribute a : attributes) {
            v.addAttribute(a);
        }
        return v;
    }

    /**
     * A netCDF-4 LUT file keeps each LUT with its axes in a group: they were looked up in the root group only, and
     * the LUTs spread evenly over the image. Two groups with the same axis names each find their own.
     */
    @Test
    public void axesAreFoundInTheLutsOwnGroup() throws Exception {
        final ucar.nc2.Group.Builder root = ucar.nc2.Group.builder(null).setName("");
        root.addVariable(axis("slantRangeTime", 1, 2));   // a root axis of the same name must not win
        root.addDimension(new ucar.nc2.Dimension("slantRangeTime", 2));
        for (String name : new String[]{"geometry", "radiometry"}) {
            final ucar.nc2.Group.Builder group = ucar.nc2.Group.builder(root).setName(name);
            group.addDimension(new ucar.nc2.Dimension("relativeAzimuthTime", 3));
            group.addDimension(new ucar.nc2.Dimension("slantRangeTime", 2));
            group.addVariable(axis("relativeAzimuthTime", 10, 20, 30));
            group.addVariable(axis("slantRangeTime", name.length(), name.length() + 1));
            group.addVariable(ucar.nc2.Variable.builder().setName("height").setDataType(ucar.ma2.DataType.FLOAT)
                    .setDimensionsByName("relativeAzimuthTime slantRangeTime"));
            group.addVariable(ucar.nc2.Variable.builder().setName("coefficients").setDataType(ucar.ma2.DataType.FLOAT)
                    .setDimensionsByName("relativeAzimuthTime"));
            root.addGroup(group);
        }
        final ucar.nc2.NetcdfFile file = ucar.nc2.NetcdfFile.builder().setRootGroup(root).build();

        for (String name : new String[]{"geometry", "radiometry"}) {
            final ucar.nc2.Variable height = file.findGroup(name).findVariable("height");
            assertTrue(LutRegistration.isOnLutAxes(height));
            final ucar.nc2.Variable range = LutRegistration.findAxisVariable(height, "slantRangeTime", file);
            assertEquals(name + '/' + "slantRangeTime", range.getFullName());
            assertEquals(name.length(), range.read().getDouble(0), 0);
        }
    }

    /** Only a LUT on the time and range axes must be placed: any other 2-D variable failed the open. */
    @Test
    public void onlyTimeRangeVariablesAreLuts() {
        final ucar.nc2.Group.Builder root = ucar.nc2.Group.builder(null).setName("");
        root.addDimension(new ucar.nc2.Dimension("relativeAzimuthTime", 3));
        root.addDimension(new ucar.nc2.Dimension("slantRangeTime_2", 2));
        root.addDimension(new ucar.nc2.Dimension("coefficient", 4));
        root.addVariable(ucar.nc2.Variable.builder().setName("lut").setDataType(ucar.ma2.DataType.FLOAT)
                .setDimensionsByName("relativeAzimuthTime slantRangeTime_2"));
        root.addVariable(ucar.nc2.Variable.builder().setName("poly").setDataType(ucar.ma2.DataType.FLOAT)
                .setDimensionsByName("relativeAzimuthTime coefficient"));
        final ucar.nc2.NetcdfFile file = ucar.nc2.NetcdfFile.builder().setRootGroup(root).build();
        assertTrue(LutRegistration.isOnLutAxes(file.findVariable("lut")));
        assertFalse(LutRegistration.isOnLutAxes(file.findVariable("poly")));
        assertFalse(LutRegistration.isAxisNamed("slantRangeTime_", "slantRangeTime"));
    }

    private static ucar.nc2.Variable.Builder<?> axis(final String name, final double... values) {
        return ucar.nc2.Variable.builder().setName(name).setDataType(ucar.ma2.DataType.DOUBLE)
                .setDimensionsByName(name)
                .setCachedData(ucar.ma2.Array.factory(ucar.ma2.DataType.DOUBLE, new int[]{values.length}, values), false);
    }
}
