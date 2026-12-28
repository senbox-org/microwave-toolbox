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
package eu.esa.sar.io.conformance;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.io.ceos.alos.AlosPalsarProductReaderPlugIn;
import eu.esa.sar.io.ceos.basic.BasicCeosProductReaderPlugIn;
import eu.esa.sar.io.ceos.jers.JERSProductReaderPlugIn;
import eu.esa.sar.io.ceos.risat.RisatCeosProductReaderPlugIn;
import eu.esa.sar.io.gaofen3.Gaofen3ProductReaderPlugIn;
import eu.esa.sar.io.gtopo30.GTOPO30ReaderPlugIn;
import org.esa.snap.core.dataio.DecodeQualification;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;

/**
 * Plugin qualification by content, not by name alone (review X4). Data-free: each case builds the
 * tempting input that used to be claimed, and the real-shaped input that must still be claimed.
 */
public class TestPluginQualification {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File zip(final String name, final String... entries) throws IOException {
        final File f = new File(tmp.getRoot(), name);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(f))) {
            for (String e : entries) {
                out.putNextEntry(new ZipEntry(e));
                out.write(new byte[]{1, 2, 3});
                out.closeEntry();
            }
        }
        return f;
    }

    private File file(final File dir, final String name, final byte[] content) throws IOException {
        final File f = new File(dir, name);
        Files.write(f.toPath(), content);
        return f;
    }

    /** First 360 bytes of a CEOS volume descriptor record (record 1, codes 192/192/18/18, length 360, "A "). */
    private static byte[] volumeDescriptor() {
        final ByteBuffer b = ByteBuffer.allocate(360);
        b.putInt(1).put((byte) 192).put((byte) 192).put((byte) 18).put((byte) 18).putInt(360).put((byte) 'A').put((byte) ' ');
        return b.array();
    }

    @Test
    @STTM("SNAP-4412")
    public void alos1ZipNeedsAnAlos1Volume() throws Exception {
        final AlosPalsarProductReaderPlugIn plugIn = new AlosPalsarProductReaderPlugIn();
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(
                zip("ALOS40182900250502UWDPRD0107_1.1__-.zip", "p/VOL-ALOS40182900250502UWDPRD0107-1.1__-")));
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(
                zip("ALPSRS267172700-L1.5.zip", "ALPSRS267172700-L1.5/VOL-ALPSRS267172700-W1.5_UD")));
    }

    @Test
    @STTM("SNAP-4412")
    public void jersZipNeedsAJersVolume() throws Exception {
        final JERSProductReaderPlugIn plugIn = new JERSProductReaderPlugIn();
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(zip("J1_photos.zip", "a.jpg")));
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(
                zip("J1SAR19980331R17807346401164_21PNG416.zip", "J1SAR19980331R17807346401164_21PNG416.01")));
    }

    @Test
    @STTM("SNAP-4412")
    public void readersThatNeedAFolderDeclineZips() throws Exception {
        // both claimed their zips and then failed to open them
        final Gaofen3ProductReaderPlugIn gaofen3 = new Gaofen3ProductReaderPlugIn();
        assertEquals(DecodeQualification.UNABLE, gaofen3.getDecodeQualification(zip("GF3_notes.zip", "readme.txt")));
        assertEquals(DecodeQualification.UNABLE, gaofen3.getDecodeQualification(
                zip("GF3_SAY_FSI_001.zip", "GF3_SAY_FSI_001/GF3_SAY_FSI_001.meta.xml")));
        final String capella = "CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127";
        assertEquals(DecodeQualification.UNABLE, new eu.esa.sar.io.capella.CapellaProductReaderPlugIn()
                .getDecodeQualification(zip(capella + ".zip", capella + ".json", capella + ".tif")));
    }

    @Test
    @STTM("SNAP-4412")
    public void risat1ZipIsNotAnEos04Zip() throws Exception {
        final eu.esa.sar.io.risat1.Risat1ProductReaderPlugIn plugIn = new eu.esa.sar.io.risat1.Risat1ProductReaderPlugIn();
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(bandMetaZip("risat1.zip", "SatID=RISAT-1")));
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(bandMetaZip("legacy.zip", "Sensor=SAR")));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(bandMetaZip("eos04.zip", "SatID=EOS-04")));
    }

    private File bandMetaZip(final String name, final String line) throws IOException {
        final File f = new File(tmp.newFolder(), name);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(f))) {
            out.putNextEntry(new ZipEntry("product/BAND_META.txt"));
            out.write((line + "\n").getBytes());
            out.closeEntry();
        }
        return f;
    }

    @Test
    @STTM("SNAP-4412")
    public void genericCeosReadersNeedAVolumeDescriptor() throws Exception {
        // a CEOS product folder holds volume, leader, data and null files (folders of <= 3 entries are descended into)
        final File notCeos = tmp.newFolder("notCeos");
        final File fake = file(notCeos, "VDF_DAT.001", "just text, not a CEOS volume".getBytes());
        final File ceos = tmp.newFolder("ceos");
        final File vdf = file(ceos, "VDF_DAT.001", volumeDescriptor());
        for (File dir : new File[]{notCeos, ceos}) {
            file(dir, "LEA_01.001", new byte[720]);
            file(dir, "DAT_01.001", new byte[720]);
            file(dir, "NUL_DAT.001", new byte[360]);
        }

        for (org.esa.snap.core.dataio.ProductReaderPlugIn plugIn :
                new org.esa.snap.core.dataio.ProductReaderPlugIn[]{new BasicCeosProductReaderPlugIn(), new RisatCeosProductReaderPlugIn()}) {
            final String who = plugIn.getClass().getSimpleName();
            assertEquals(who + " on a non-CEOS file", DecodeQualification.UNABLE, plugIn.getDecodeQualification(fake));
            assertEquals(who + " on a CEOS volume", DecodeQualification.SUITABLE, plugIn.getDecodeQualification(vdf));
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void gtopo30NeedsItsHeaderAndLeavesGammaDems() throws Exception {
        final GTOPO30ReaderPlugIn plugIn = new GTOPO30ReaderPlugIn();
        final File gamma = tmp.newFolder("gamma");
        final File gammaDem = file(gamma, "site.dem", new byte[8]);
        file(gamma, "site.dem.par", "title: site".getBytes());
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(gammaDem));

        final File noHeader = file(tmp.newFolder("bare"), "W020N40.DEM", new byte[8]);
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(noHeader));

        final File tiles = tmp.newFolder("gtopo30");
        final File tile = file(tiles, "W020N40.DEM", new byte[8]);
        file(tiles, "W020N40.HDR", "BYTEORDER M".getBytes());
        assertEquals(DecodeQualification.SUITABLE, plugIn.getDecodeQualification(tile));

        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(file(tiles, "academ", new byte[1])));
    }
}
