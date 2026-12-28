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
import eu.esa.sar.iogdal.sicd.SyntheticSicdNitf;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class TestUmbraSICDNativeReaderPlugIn {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final UmbraSICDNativeReaderPlugIn nativePlugin = new UmbraSICDNativeReaderPlugIn();
    private final UmbraSICDReaderPlugIn gdalPlugin = new UmbraSICDReaderPlugIn();

    private File nitf(String name, String iid1, String isorce, String ftitle) throws IOException {
        File f = new File(tmp.getRoot(), name);
        SyntheticSicdNitf.write(f, iid1, isorce, ftitle, new int[]{6}, 10, "RE32F_IM32F", "NC",
                TestUmbraSICDNativeProductReaderSynthetic.sicdXml(6, 10));
        return f;
    }

    @Test
    @STTM("SNAP-4345")
    public void umbraSicdIsIntendedByNative() throws Exception {
        File f = nitf("x_UMBRA-05_SICD.nitf", "SICD000", "Umbra-05", "SICD: test_Umbra-05");
        assertEquals(DecodeQualification.INTENDED, nativePlugin.getDecodeQualification(f));
    }

    @Test
    @STTM("SNAP-4345")
    public void nonUmbraSicdIsUnable() throws Exception {
        File f = nitf("x_UMBRA-05_SICD.nitf", "SICD000", "Capella-7", "SICD: test_Capella-7");
        assertEquals(DecodeQualification.UNABLE, nativePlugin.getDecodeQualification(f));
    }

    @Test
    @STTM("SNAP-4345")
    public void cphdIsUnableForBothPlugins() throws Exception {
        File f = new File(tmp.getRoot(), "x_UMBRA-05_CPHD.cphd");
        Files.write(f.toPath(), "CPHD/1.0.1\nXML_BLOCK_SIZE := 15336\n".getBytes(StandardCharsets.US_ASCII));
        assertEquals(DecodeQualification.UNABLE, nativePlugin.getDecodeQualification(f));
        assertEquals(DecodeQualification.UNABLE, gdalPlugin.getDecodeQualification(f));
    }

    @Test
    @STTM("SNAP-4345")
    public void sicdIsUnableForGdalPlugin() throws Exception {
        File f = nitf("x_UMBRA-05_SICD.nitf", "SICD000", "Umbra-05", "SICD: test_Umbra-05");
        assertEquals(DecodeQualification.UNABLE, gdalPlugin.getDecodeQualification(f));
    }

    @Test
    @STTM("SNAP-4345")
    public void siddStaysWithGdalPlugin() throws Exception {
        File f = nitf("x_UMBRA-05_SIDD.nitf", "SIDD000", "Umbra-05", "SIDD: test_Umbra-05");
        assertEquals(DecodeQualification.UNABLE, nativePlugin.getDecodeQualification(f));
        assertEquals(DecodeQualification.INTENDED, gdalPlugin.getDecodeQualification(f));
    }

    @Test
    @STTM("SNAP-4345")
    public void productIoPicksNativeReader() throws Exception {
        File f = nitf("x_UMBRA-05_SICD.nitf", "SICD000", "Umbra-05", "SICD: test_Umbra-05");
        assertTrue(ProductIO.getProductReaderForInput(f) instanceof UmbraSICDNativeProductReader);
    }
}
