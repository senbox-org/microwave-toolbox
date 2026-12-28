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
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.polsar.PolBandUtils;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.gpf.common.WriteOp;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** A complex product is exported as PolSARpro's S2: one complex float file per channel, not i_HH.bin, q_HH.bin. */
public class TestPolsarProS2Export {

    private static final int W = 7, H = 5;
    private static final String[] QUAD = {"HH", "HV", "VH", "VV"};

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static short sample(final int channel, final boolean imaginary, final int x, final int y) {
        return (short) ((channel + 1) * 1000 + 10 * y + x + (imaginary ? 500 : 0));
    }

    private static Product product(final String... pols) {
        final Product product = new Product("quad", "SLC", W, H);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        final String[] keys = {AbstractMetadata.mds1_tx_rx_polar, AbstractMetadata.mds2_tx_rx_polar,
                AbstractMetadata.mds3_tx_rx_polar, AbstractMetadata.mds4_tx_rx_polar};
        for (int c = 0; c < pols.length; c++) {
            AbstractMetadata.setAttribute(abs, keys[c], pols[c]);
            final Band i = addBand(product, "i_" + pols[c], Unit.REAL, c, false);
            final Band q = addBand(product, "q_" + pols[c], Unit.IMAGINARY, c, true);
            ReaderUtils.createVirtualIntensityBand(product, i, q, '_' + pols[c]);
        }
        return product;
    }

    private static Band addBand(final Product product, final String name, final String unit, final int channel,
                                final boolean imaginary) {
        final short[] data = new short[W * H];
        for (int k = 0; k < data.length; k++) {
            data[k] = sample(channel, imaginary, k % W, k / W);
        }
        final Band band = product.addBand(name, ProductData.TYPE_INT16);
        band.setUnit(unit);
        band.setRasterData(ProductData.createInstance(data));
        return band;
    }

    /** The way the Write operator and Export write. */
    private File write(final Product product) {
        final File file = new File(tmp.getRoot(), "out.bin");
        final WriteOp writeOp = new WriteOp(product, file, "PolSARPro");
        writeOp.writeProduct(ProgressMonitor.NULL);
        writeOp.dispose();
        return new File(tmp.getRoot(), "out/S2");
    }

    private static void assertChannel(final File folder, final String file, final int channel) throws IOException {
        final byte[] bytes = Files.readAllBytes(new File(folder, file).toPath());
        assertEquals(file, W * H * 8, bytes.length);
        final ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int k = 0; k < W * H; k++) {
            assertEquals(file + " real " + k, sample(channel, false, k % W, k / W), buffer.getFloat(), 0f);
            assertEquals(file + " imaginary " + k, sample(channel, true, k % W, k / W), buffer.getFloat(), 0f);
        }
    }

    /** PolSARpro's indices are receive, transmit; HV here is transmit H, receive V: s21. */
    @Test
    @STTM("SNAP-4412")
    public void quadPolIsWrittenAsFourComplexFiles() throws Exception {
        final File folder = write(product(QUAD));
        assertChannel(folder, "s11.bin", 0);
        assertChannel(folder, "s21.bin", 1);
        assertChannel(folder, "s12.bin", 2);
        assertChannel(folder, "s22.bin", 3);

        final String[] files = folder.list();
        assertNotNull(files);
        Arrays.sort(files);
        assertArrayEquals(new String[]{"config.txt", "metadata.xml", "s11.bin", "s11.bin.hdr", "s12.bin", "s12.bin.hdr",
                "s21.bin", "s21.bin.hdr", "s22.bin", "s22.bin.hdr"}, files);
        final String header = Files.readString(new File(folder, "s12.bin.hdr").toPath());
        assertTrue(header, header.contains("data type = 6"));
        assertTrue(header, header.contains("band names = { s12.bin }"));
        assertTrue(Files.readString(new File(folder, "config.txt").toPath()).contains("full"));
    }

    @Test
    @STTM("SNAP-4412")
    public void readsBackWithTheNamesTheOperatorsLookFor() throws Exception {
        final File folder = write(product(QUAD));
        final Product read = new PolsarProProductReaderPlugIn().createReaderInstance()
                .readProductNodes(new File(folder, "s11.bin.hdr"), null);
        try {
            assertEquals(PolBandUtils.MATRIX.FULL, PolBandUtils.getSourceProductType(read));
            for (int c = 0; c < QUAD.length; c++) {
                for (boolean imaginary : new boolean[]{false, true}) {
                    final Band band = read.getBand((imaginary ? "q_" : "i_") + QUAD[c]);
                    assertNotNull(QUAD[c], band);
                    final float[] line = new float[W];
                    band.readPixels(0, 3, W, 1, line);
                    for (int x = 0; x < W; x++) {
                        assertEquals(band.getName(), sample(c, imaginary, x, 3), line[x], 0f);
                    }
                }
            }
            assertNotNull(read.getBand("Intensity_HV"));
        } finally {
            read.dispose();
        }
    }

    /** PolSARpro's own files have no metadata.xml. */
    @Test
    @STTM("SNAP-4412")
    public void foreignS2GetsItsPolarisations() throws Exception {
        final File folder = write(product("VV", "VH"));
        Files.delete(new File(folder, "metadata.xml").toPath());
        final Product read = new PolsarProProductReaderPlugIn().createReaderInstance()
                .readProductNodes(new File(folder, "s22.bin.hdr"), null);
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(read);
            assertEquals("VH", abs.getAttributeString(AbstractMetadata.mds1_tx_rx_polar));
            assertEquals("VV", abs.getAttributeString(AbstractMetadata.mds2_tx_rx_polar));
            assertEquals("COMPLEX", abs.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
        } finally {
            read.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void dualPolWritesItsTwoChannels() throws Exception {
        final File folder = write(product("HH", "HV"));
        assertChannel(folder, "s11.bin", 0);
        assertChannel(folder, "s21.bin", 1);
        assertFalse(new File(folder, "s12.bin").exists());
        assertFalse(new File(folder, "s22.bin").exists());
        assertTrue(Files.readString(new File(folder, "config.txt").toPath()).contains("pp1"));
    }

    /** Some readers' i and q are virtual (from amplitude and phase): skipped, their channel would be all zero. */
    @Test
    @STTM("SNAP-4412")
    public void virtualComplexBandsAreWritten() throws Exception {
        final Product product = product("HH");
        AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(product),
                AbstractMetadata.mds2_tx_rx_polar, "VV");
        for (String part : new String[]{"i", "q"}) {
            final VirtualBand band = new VirtualBand(part + "_VV", ProductData.TYPE_FLOAT32, W, H, part + "_HH + 1000");
            band.setUnit(part.equals("i") ? Unit.REAL : Unit.IMAGINARY);
            product.addBand(band);
        }
        final File folder = write(product);
        assertChannel(folder, "s11.bin", 0);
        assertChannel(folder, "s22.bin", 1);
    }

    @Test
    @STTM("SNAP-4412")
    public void scalingIsAppliedToTheSamplesAndNotRepeatedInTheHeader() throws Exception {
        final Product product = product("HH", "VV");
        product.getBand("i_HH").setScalingFactor(0.5);
        final File folder = write(product);
        final ByteBuffer buffer = ByteBuffer.wrap(Files.readAllBytes(new File(folder, "s11.bin").toPath()))
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(500f, buffer.getFloat(), 0f);
        assertEquals(1500f, buffer.getFloat(), 0f);
        assertFalse(Files.readString(new File(folder, "s11.bin.hdr").toPath()).contains("gain"));
    }

    private void assertRefused(final Product product, final String message) {
        try {
            write(product);
            fail("exported");
        } catch (Exception e) {
            final StringBuilder messages = new StringBuilder(); // the Write operator wraps it
            for (Throwable t = e; t != null; t = t.getCause()) {
                messages.append(t.getMessage()).append('\n');
            }
            assertTrue(messages.toString(), messages.toString().contains(message));
        }
        assertFalse("created files", new File(tmp.getRoot(), "out").exists());
    }

    @Test
    @STTM("SNAP-4412")
    public void singlePolIsRefused() {
        assertRefused(product("HH"), "quad- or dual-polarisation");
    }

    @Test
    @STTM("SNAP-4412")
    public void missingImaginaryBandIsRefused() {
        final Product product = product("HH", "VV");
        product.removeBand(product.getBand("Intensity_VV"));
        product.removeBand(product.getBand("q_VV"));
        assertRefused(product, "a real and an imaginary band");
    }

    @Test
    @STTM("SNAP-4412")
    public void twoBandsOfOnePolarisationAreRefused() {
        final Product product = product("HH", "VV");
        addBand(product, "i_HH_slv1", Unit.REAL, 0, false);
        assertRefused(product, "split the stack");
    }

    /** PolSARpro's own C2 folder has no metadata.xml: config.txt alone says which pair it is. */
    @Test
    @STTM("SNAP-4412")
    public void aC2FolderOfPolSARproIsExportedAgain() throws Exception {
        for (String type : new String[]{"pp1", "pp2", "pp3"}) {
            final File folder = tmp.newFolder(type, "C2");
            for (String name : new String[]{"C11", "C12_real", "C12_imag", "C22"}) {
                Files.write(new File(folder, name + ".bin").toPath(), new byte[4 * W * H]);
                Files.write(new File(folder, name + ".bin.hdr").toPath(), Arrays.asList("ENVI", "description = {" + name + "}",
                        "samples = " + W, "lines = " + H, "bands = 1", "header offset = 0", "file type = ENVI Standard",
                        "data type = 4", "interleave = bsq", "sensor type = Unknown", "byte order = 0",
                        "band names = {", name + " }"));
            }
            Files.write(new File(folder, "config.txt").toPath(), Arrays.asList("Nrow", "" + H, "---------", "Ncol", "" + W,
                    "---------", "PolarCase", "monostatic", "---------", "PolarType", type));
            final Product read = new PolsarProProductReaderPlugIn().createReaderInstance().readProductNodes(
                    new File(folder, "C11.bin.hdr"), null);
            try {
                assertEquals(type, PolsarProProductWriter.getPolarType(read));
            } finally {
                read.dispose();
            }
        }
    }
}
