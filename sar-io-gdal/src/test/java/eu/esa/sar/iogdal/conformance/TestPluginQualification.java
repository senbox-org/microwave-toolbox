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
package eu.esa.sar.iogdal.conformance;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.iogdal.eos4.EOS4CogProductReaderPlugIn;
import eu.esa.sar.iogdal.iceye.IceyeCOGReaderPlugIn;
import org.esa.snap.core.dataio.DecodeQualification;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;

/** Plugin qualification by content, not by name alone (review X4). Data-free. */
public class TestPluginQualification {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file(final File dir, final String name) throws IOException {
        final File f = new File(dir, name);
        Files.write(f.toPath(), new byte[]{1});
        return f;
    }

    private File bandMetaZip(final String name, final String satId) throws IOException {
        final File f = new File(tmp.getRoot(), name);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(f))) {
            out.putNextEntry(new ZipEntry("product/BAND_META.txt"));
            out.write(("SatID=" + satId + "\nSensor=SAR\n").getBytes(StandardCharsets.US_ASCII));
            out.closeEntry();
        }
        return f;
    }

    @Test
    @STTM("SNAP-4412")
    public void iceyeCogSidecarNeedsItsTif() throws Exception {
        final IceyeCOGReaderPlugIn plugIn = new IceyeCOGReaderPlugIn();
        final File h5Delivery = tmp.newFolder("h5");
        file(h5Delivery, "ICEYE_SLC_SLH_30180_20200603T035624.h5");
        assertEquals(DecodeQualification.UNABLE,
                plugIn.getDecodeQualification(file(h5Delivery, "ICEYE_SLC_SLH_30180_20200603T035624.xml")));

        final File cog = tmp.newFolder("cog");
        file(cog, "ICEYE_GRD_SM_12345.tif");
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(file(cog, "ICEYE_GRD_SM_12345.json")));
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(new File(cog, "ICEYE_GRD_SM_12345.tif")));
    }

    @Test
    @STTM("SNAP-4412")
    public void eos04ZipIsDeclined() throws Exception {
        // the reader needs the unzipped folder: it claimed the zip and then failed to open it
        final EOS4CogProductReaderPlugIn plugIn = new EOS4CogProductReaderPlugIn();
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(bandMetaZip("risat1.zip", "RISAT-1")));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(bandMetaZip("eos04.zip", "EOS-04")));
    }

    /** Any file beside a BAND_META.txt was claimed: another product's header in the same folder, a report, ... */
    @Test
    public void eos04OnlyItsHeaderFolderOrImagery() throws Exception {
        final EOS4CogProductReaderPlugIn plugIn = new EOS4CogProductReaderPlugIn();
        final File product = tmp.newFolder("eos04");
        Files.write(new File(product, "BAND_META.txt").toPath(),
                "SatID=EOS-04\nSensor=SAR\n".getBytes(StandardCharsets.US_ASCII));
        final File scene = new File(product, "scene_HH");
        org.junit.Assert.assertTrue(scene.mkdir());
        final File imagery = file(scene, "imagery_HH.tif");

        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(new File(product, "BAND_META.txt")));
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(product));
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(imagery));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(file(product, "S1A_manifest.safe")));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(file(product, "other.tif")));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(file(scene, "browse_HH.tif")));
    }
}
