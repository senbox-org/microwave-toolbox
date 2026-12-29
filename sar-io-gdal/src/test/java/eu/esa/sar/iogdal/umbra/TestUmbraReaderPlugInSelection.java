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
import org.esa.snap.core.dataio.DecodeQualification;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Which Umbra file / folder / zip the Umbra GeoTIFF reader claims and which metadata and image it picks,
 * on synthetic deliveries laid out like the real ones.
 */
public class TestUmbraReaderPlugInSelection {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final UmbraReaderPlugIn plugin = new UmbraReaderPlugIn();

    private static final String C = "2025-01-14-10-33-26_UMBRA-09";

    private File delivery(String... names) throws IOException {
        final File dir = tmp.newFolder();
        for (String n : names) {
            Files.write(new File(dir, n).toPath(), new byte[]{1});
        }
        return dir;
    }

    private File zip(String... names) throws IOException {
        final File z = tmp.newFile("delivery.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(z))) {
            for (String n : names) {
                out.putNextEntry(new ZipEntry(n));
                out.write(1);
                out.closeEntry();
            }
        }
        return z;
    }

    /** A renamed SICD without "_": the sidecar lookup threw StringIndexOutOfBounds and the open failed. */
    @Test
    public void sicdSidecarOfARenamedFileIsAbsent() throws IOException {
        assertNull(UmbraSICDReaderPlugIn.findMetadataFile(tmp.newFile("scene.nitf")));
        final File dir = delivery(C + "_SICD.nitf", C + "_METADATA.json");
        assertEquals(new File(dir, C + "_METADATA.json"),
                UmbraSICDReaderPlugIn.findMetadataFile(new File(dir, C + "_SICD.nitf")));
    }

    @Test
    @STTM("SNAP-4345")
    public void fullDeliveryFolder() throws IOException {
        final File dir = delivery(C + "_METADATA.json", C + ".stac.v2.json", C + "_GEC.tif", C + "_GEC.tif.ovr",
                C + "_CSI.tif", C + "_SICD.nitf", C + "_SIDD.nitf", C + "_CSI-SIDD.nitf", C + "_CPHD.cphd");
        final File metadata = new File(dir, C + "_METADATA.json");

        assertEquals(metadata, UmbraReaderPlugIn.findMetadataFile(dir));
        assertEquals(metadata, UmbraReaderPlugIn.findMetadataFile(metadata));
        assertEquals(metadata, UmbraReaderPlugIn.findMetadataFile(new File(dir, C + "_GEC.tif")));
        assertEquals(metadata, UmbraReaderPlugIn.findMetadataFile(new File(dir, C + "_CSI.tif")));
        // selecting the STAC item opens the delivery through its METADATA.json
        assertEquals(metadata, UmbraReaderPlugIn.findMetadataFile(new File(dir, C + ".stac.v2.json")));
        assertEquals(new File(dir, C + ".stac.v2.json"), UmbraReaderPlugIn.findStacSibling(metadata));

        for (String n : new String[]{C + "_METADATA.json", C + ".stac.v2.json", C + "_GEC.tif", C + "_CSI.tif"}) {
            assertEquals(n, DecodeQualification.INTENDED, plugin.getDecodeQualification(new File(dir, n)));
        }
        assertEquals(DecodeQualification.INTENDED, plugin.getDecodeQualification(dir));
        for (String n : new String[]{C + "_CPHD.cphd", C + "_SICD.nitf", C + "_SIDD.nitf", C + "_CSI-SIDD.nitf", C + "_GEC.tif.ovr"}) {
            assertEquals(n, DecodeQualification.UNABLE, plugin.getDecodeQualification(new File(dir, n)));
        }

        final List<String> names = Arrays.asList(dir.list());
        assertEquals(C + "_GEC.tif", UmbraReaderPlugIn.selectImage(names, C));
        assertEquals(C + "_METADATA.json", UmbraReaderPlugIn.selectMetadata(names, C));
    }

    @Test
    @STTM("SNAP-4345")
    public void mmDeliveryIsRecognised() throws IOException {
        final String c = "2024-09-28-14-55-52_UMBRA-06";
        final File dir = delivery(c + "_MM.json", c + "_MM.tif");
        assertEquals(new File(dir, c + "_MM.json"), UmbraReaderPlugIn.findMetadataFile(dir));
        assertEquals(new File(dir, c + "_MM.json"), UmbraReaderPlugIn.findMetadataFile(new File(dir, c + "_MM.tif")));
        assertEquals(DecodeQualification.INTENDED, plugin.getDecodeQualification(new File(dir, c + "_MM.tif")));
        assertEquals(DecodeQualification.INTENDED, plugin.getDecodeQualification(new File(dir, c + "_MM.json")));
        assertEquals(c + "_MM.tif", UmbraReaderPlugIn.selectImage(Arrays.asList(dir.list()), c));
    }

    @Test
    @STTM("SNAP-4345")
    public void smallSubsetGecIsSelected() {
        final String c = "2023-04-01-02-38-30_UMBRA-05";
        assertEquals(c + "_GEC_sm.tif", UmbraReaderPlugIn.selectImage(
                Arrays.asList(c + "_METADATA.json", c + "_GEC_sm.tif"), c));
        // an un-suffixed detected GeoTIFF beats the CSI
        assertEquals("2023-08-29-15-55-08_UMBRA-05.tif", UmbraReaderPlugIn.selectImage(
                Arrays.asList("x_UMBRA-05_CSI.tif", "2023-08-29-15-55-08_UMBRA-05.tif"), null));
    }

    @Test
    @STTM("SNAP-4345")
    public void tifWithoutMetadataIsNotClaimed() throws IOException {
        final File dir = delivery(C + "_GEC.tif");
        assertNull(UmbraReaderPlugIn.findMetadataFile(new File(dir, C + "_GEC.tif")));
        assertEquals(DecodeQualification.UNABLE, plugin.getDecodeQualification(new File(dir, C + "_GEC.tif")));
    }

    @Test
    @STTM("SNAP-4345")
    public void stacOnlyZipWithMacJunk() throws IOException {
        final String c = "2025-12-23-19-18-37_UMBRA-09";
        final File z = zip(c + "_MM (1).tif", "__MACOSX/._" + c + "_MM (1).tif", c + ".stac.v2 (1).json",
                "__MACOSX/._" + c + ".stac.v2 (1).json", c + "_SICD_MM (1).nitf");
        assertEquals(DecodeQualification.INTENDED, plugin.getDecodeQualification(z));
        final List<String> entries = UmbraReaderPlugIn.listZip(z);
        assertEquals(c + ".stac.v2 (1).json", UmbraReaderPlugIn.selectMetadata(entries, null));
        assertEquals(c + ".stac.v2 (1).json", UmbraReaderPlugIn.selectStac(entries, null));
        assertEquals(c + "_MM (1).tif", UmbraReaderPlugIn.selectImage(entries, null));
    }

    @Test
    @STTM("SNAP-4345")
    public void zipWithoutMetadataIsSuitableOnlySoItCanBeRefusedWithAMessage() throws IOException {
        final String c = "2024-07-13-02-31-25_UMBRA-04";
        final File z = zip(c + "_SICD_MM.nitf", c + "_MM.tif", c + "_SIDD_MM.nitf");
        assertEquals(DecodeQualification.SUITABLE, plugin.getDecodeQualification(z));
    }

    @Test
    @STTM("SNAP-4345")
    public void zipWithoutUmbraContentIsUnable() throws IOException {
        assertEquals(DecodeQualification.UNABLE, plugin.getDecodeQualification(zip("readme.txt", "x.cphd")));
    }

    @Test
    @STTM("SNAP-4345")
    public void collectPrefix() {
        assertEquals(C, UmbraReaderPlugIn.collectPrefix(C + "_CSI-SIDD.nitf"));
        assertEquals(C, UmbraReaderPlugIn.collectPrefix(C + ".stac.v2.json"));
        assertEquals("2023-08-04-23-21-35_UMBRA-05", UmbraReaderPlugIn.collectPrefix("2023-08-04-23-21-35_UMBRA-05.json"));
        assertNull(UmbraReaderPlugIn.collectPrefix("readme.txt"));
    }

    /** The METADATA.json of a SICD-only delivery was INTENDED here, and the open failed for want of a GeoTIFF. */
    @Test
    public void sicdOnlyDeliveryIsOnlySuitable() throws IOException {
        final File dir = delivery(C + "_METADATA.json", C + "_SICD.nitf");
        assertEquals(DecodeQualification.SUITABLE, plugin.getDecodeQualification(new File(dir, C + "_METADATA.json")));
        assertEquals(DecodeQualification.SUITABLE, plugin.getDecodeQualification(dir));
        final File gec = delivery(C + "_METADATA.json", C + "_GEC.tif");
        assertEquals(DecodeQualification.INTENDED, plugin.getDecodeQualification(new File(gec, C + "_METADATA.json")));
    }
}
