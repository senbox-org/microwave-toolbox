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
package eu.esa.sar.io.sentinel1;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ucar.ma2.ArrayFloat;
import ucar.ma2.DataType;
import ucar.nc2.NetcdfFileWriter;
import ucar.nc2.Variable;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Rank-3 ETAD variables carry one layer per swath. The swath was parsed back from the band name and only IW2/IW3
 * were recognised, so EW2-EW5 read EW1; a missing acquisition mode was an NPE (review 3e). Data-free: a synthetic
 * NetCDF whose layer s holds the value s + 1.
 */
public class TestSentinel1ETADSwathIndex {

    private static final int H = 4, W = 5, SWATHS = 5;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File writeNetCDF() throws Exception {
        final File file = new File(tmp.getRoot(), "s1a-ew-eta-001.nc");
        final NetcdfFileWriter writer = NetcdfFileWriter.createNew(NetcdfFileWriter.Version.netcdf3, file.getPath());
        writer.addDimension(null, "y", H);
        writer.addDimension(null, "x", W);
        writer.addDimension(null, "swath", SWATHS);
        final Variable var = writer.addVariable(null, "tropo", DataType.FLOAT, "y x swath");
        writer.create();
        final ArrayFloat.D3 values = new ArrayFloat.D3(H, W, SWATHS);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                for (int s = 0; s < SWATHS; s++) {
                    values.set(y, x, s, s + 1);
                }
            }
        }
        writer.write(var, values);
        writer.close();
        return file;
    }

    private Product readBands(final String mode) throws Exception {
        final Sentinel1ETADNetCDFReader reader = new Sentinel1ETADNetCDFReader();
        reader.addImageFile(writeNetCDF(), "s1a-ew-eta-001.nc");
        final Product product = new Product("etad", "ETA", W, H);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        if (mode != null) {
            AbstractMetadata.getAbstractedMetadata(product).setAttributeString(AbstractMetadata.ACQUISITION_MODE, mode);
        }
        reader.addNetCDFBands(product);

        for (int s = 1; s <= SWATHS; s++) {
            Band band = null;
            for (Band b : product.getBands()) {
                if (b.getName().matches("(EW|IW|-|)" + s + "_.*tropo")) {
                    band = b;
                }
            }
            assertNotNull("band for swath " + s + " in " + java.util.Arrays.toString(product.getBandNames()), band);
            final ProductData buffer = ProductData.createInstance(ProductData.TYPE_FLOAT32, W * H);
            reader.readData(0, 0, W, H, 1, 1, band, 0, 0, W, H, buffer);
            for (int i = 0; i < W * H; i++) {
                assertEquals(band.getName(), s, buffer.getElemFloatAt(i), 0f);
            }
        }
        reader.close();
        return product;
    }

    @Test
    @STTM("SNAP-4412")
    public void everyEwSwathReadsItsOwnLayer() throws Exception {
        readBands("EW");
    }

    @Test
    @STTM("SNAP-4412")
    public void iwSwathsStillRead() throws Exception {
        readBands("IW");
    }

    @Test
    @STTM("SNAP-4412")
    public void missingModeDoesNotThrow() throws Exception {
        readBands(null);
    }
}
