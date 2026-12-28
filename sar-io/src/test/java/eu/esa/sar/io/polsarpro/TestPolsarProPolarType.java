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
package eu.esa.sar.io.polsarpro;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** config.txt PolarType must be a PolSARpro value: full, pp1 (HH,HV), pp2 (VH,VV), pp3 (HH,VV) — not "dual". */
public class TestPolsarProPolarType {

    private static Product product(final String[] bands, final String... pols) {
        final Product p = new Product("p", "SLC", 2, 2);
        for (String b : bands) {
            p.addBand(b, ProductData.TYPE_FLOAT32);
        }
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        final String[] keys = {AbstractMetadata.mds1_tx_rx_polar, AbstractMetadata.mds2_tx_rx_polar,
                AbstractMetadata.mds3_tx_rx_polar, AbstractMetadata.mds4_tx_rx_polar};
        for (int i = 0; i < pols.length; i++) {
            AbstractMetadata.setAttribute(abs, keys[i], pols[i]);
        }
        return p;
    }

    private static final String[] C2 = {"C11", "C12_real", "C12_imag", "C22"};

    @Test
    @STTM("SNAP-4412")
    public void dualPolS2() throws IOException {
        assertEquals("pp1", PolsarProProductWriter.getPolarType(product(new String[]{"i_HH", "q_HH", "i_HV", "q_HV"}, "HH", "HV")));
        assertEquals("pp2", PolsarProProductWriter.getPolarType(product(new String[]{"i_VH", "q_VH", "i_VV", "q_VV"}, "VH", "VV")));
        assertEquals("pp3", PolsarProProductWriter.getPolarType(product(new String[]{"i_HH", "q_HH", "i_VV", "q_VV"}, "HH", "VV")));
    }

    @Test
    @STTM("SNAP-4412")
    public void c2TakesThePairFromTheMetadata() throws IOException {
        assertEquals("pp1", PolsarProProductWriter.getPolarType(product(C2, "HH", "HV")));
        assertEquals("pp2", PolsarProProductWriter.getPolarType(product(C2, "VV", "VH")));
        assertEquals("pp3", PolsarProProductWriter.getPolarType(product(C2, "HH", "VV")));
    }

    @Test
    @STTM("SNAP-4412")
    public void fullPol() throws IOException {
        assertEquals("full", PolsarProProductWriter.getPolarType(
                product(new String[]{"C11", "C22", "C33"}, "HH", "HV", "VH", "VV")));
    }

    @Test
    @STTM("SNAP-4412")
    public void c2WithoutAPairIsRefused() {
        try {
            PolsarProProductWriter.getPolarType(product(C2, "RH", "RV"));
            fail("wrote a config whose PolarType PolSARpro cannot read");
        } catch (IOException expected) {
            // compact polarimetry
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void matrixWithoutPolarisationMetadataIsFull() throws IOException {
        // PolSARpro's own C3 / T3 / C4 / T4 folders, read back, carry no polarisations
        for (int size : new int[]{3, 4}) {
            for (String letter : new String[]{"C", "T"}) {
                final java.util.List<String> bands = new java.util.ArrayList<>();
                for (int i = 1; i <= size; i++) {
                    bands.add(letter + i + i);
                    for (int j = i + 1; j <= size; j++) {
                        bands.add(letter + i + j + "_real");
                        bands.add(letter + i + j + "_imag");
                    }
                }
                assertEquals(letter + size, "full", PolsarProProductWriter.getPolarType(product(bands.toArray(new String[0]))));
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void decompositionTakesThePairFromTheMetadata() throws IOException {
        final String[] bands = {"Entropy", "Anisotropy", "Alpha"};
        assertEquals("pp1", PolsarProProductWriter.getPolarType(product(bands, "HH", "HV")));
        assertEquals("pp2", PolsarProProductWriter.getPolarType(product(bands, "VV", "VH")));
        assertEquals("full", PolsarProProductWriter.getPolarType(product(bands, "HH", "HV", "VH", "VV")));
        assertEquals("full", PolsarProProductWriter.getPolarType(product(bands)));
    }

    @Test
    @STTM("SNAP-4412")
    public void singlePolIsRefused() {
        try {
            PolsarProProductWriter.getPolarType(product(new String[]{"Sigma0_VV"}, "VV"));
            fail("wrote a config for a single-polarisation product");
        } catch (IOException expected) {
            // PolSARpro has no single-pol type
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void t2IsADualPolMatrix() throws IOException {
        final String[] t2 = {"T11", "T12_real", "T12_imag", "T22"};
        assertEquals("pp3", PolsarProProductWriter.getPolarType(product(t2, "HH", "VV")));
        try {
            fail("written as " + PolsarProProductWriter.getPolarType(product(t2)));
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("mds1_tx_rx_polar"));
        }
    }
}
