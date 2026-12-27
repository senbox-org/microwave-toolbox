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
package eu.esa.sar.io.ceos;

import com.bc.ceres.annotation.STTM;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.stream.FileImageInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

/** A leader or trailer that fails to parse releases its stream (the parsers close it on success only). Data-free. */
public class TestCEOSFileParseOrClose {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4412")
    public void streamIsClosedWhenParsingFails() throws Exception {
        final File led = tmp.newFile("LED-TRUNCATED");
        Files.write(led.toPath(), new byte[]{1, 2, 3});
        final FileImageInputStream stream = new FileImageInputStream(led);
        try {
            CEOSProductDirectory.parseOrClose(stream, s -> {
                s.readLong(); // runs past the end, as a truncated record does
                return "never";
            });
            fail("a parse failure must propagate");
        } catch (EOFException expected) {
            // the original failure, not a wrapper
        }
        try {
            stream.read();
            fail("stream still open after the failed parse");
        } catch (IOException expected) {
            // closed
        }
        Files.delete(led.toPath()); // on Windows an open handle blocks the delete
        assertFalse(led.exists());
    }

    @Test
    @STTM("SNAP-4412")
    public void successReturnsTheParsedFile() throws Exception {
        final File led = tmp.newFile("LED-OK");
        Files.write(led.toPath(), new byte[]{0, 0, 0, 7});
        try (FileImageInputStream stream = new FileImageInputStream(led)) {
            assertEquals(Integer.valueOf(7), CEOSProductDirectory.parseOrClose(stream, s -> s.readInt()));
        }
    }

    /** Files QGIS, GDAL or a viewer leave beside the CEOS files share their names: they are not images. */
    @Test
    @STTM("SNAP-4412")
    public void sidecarFilesAreNotImages() throws Exception {
        final File dir = tmp.newFolder("product");
        for (String name : new String[]{"DAT_01.001", "DAT_01.001.aux.xml", "DAT_01.001.ovr", "DAT_01.hdr", "IMG-HH.jpg",
                "IMG-HH-ALPSRP123456789-H1.1__A", "LEA_01.001", "NUL_DAT.001", "VDF_DAT.001", "scene.SARD"}) {
            Files.write(new File(dir, name).toPath(), new byte[]{1, 2, 3});
        }
        final CEOSProductDirectory directory = new CEOSProductDirectory() {
            {
                productDir = com.bc.ceres.core.VirtualDir.create(dir);
            }

            @Override
            protected void readProductDirectory() {
            }

            @Override
            public org.esa.snap.core.datamodel.Product createProduct() {
                return null;
            }

            @Override
            public CEOSImageFile getImageFile(final org.esa.snap.core.datamodel.Band band) {
                return null;
            }

            @Override
            public void close() {
            }
        };
        final java.util.Set<String> names = new java.util.TreeSet<>();
        for (CEOSProductDirectory.CeosFile f : directory.getCEOSFile(new String[]{"DAT", "IM", "SARD"})) {
            names.add(f.fileName);
            f.imgInputStream.close();
        }
        assertEquals("[DAT_01.001, IMG-HH-ALPSRP123456789-H1.1__A, scene.SARD]", names.toString());
    }
}
