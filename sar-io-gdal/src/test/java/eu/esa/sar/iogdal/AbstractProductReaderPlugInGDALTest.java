/*
 * Copyright (C) 2023 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal;


import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.commons.io.SARProductReaderPlugIn;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.SnapFileFilter;
import org.junit.Test;

import java.io.File;
import java.nio.file.Path;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public abstract class AbstractProductReaderPlugInGDALTest {

    protected SARProductReaderPlugIn plugin;

    /** inputs isValidDecodeQualification checked, and skipped for want of data, in the running test */
    private int checkedInputs, missingInputs;

    @org.junit.Before
    public void resetInputCounts() {
        checkedInputs = 0;
        missingInputs = 0;
    }

    /** A test whose every input was missing checked nothing: it is reported skipped, not passed. */
    @org.junit.After
    public void skipIfNothingWasChecked() {
        org.junit.Assume.assumeTrue("none of the " + missingInputs + " inputs is available",
                missingInputs == 0 || checkedInputs > 0);
    }

    protected AbstractProductReaderPlugInGDALTest(final SARProductReaderPlugIn plugin) {
        this.plugin = plugin;
    }

    @Test
    public void testGetInputTypes()  {
        // override if particular reader supports other types
        assertArrayEquals(new Class[]{Path.class, File.class, String.class}, plugin.getInputTypes());
    }

    @Test
    public void testCreateReaderInstance() {
        ProductReader productReader = plugin.createReaderInstance();
        assertNotNull(productReader);
    }

    @Test
    public void testDecodeQualificationRoot() {
        isInValidDecodeQualification(new File("/"));
        isInValidDecodeQualification(new File("c:\\"));
        isInValidDecodeQualification(new File("z:\\"));
    }

    protected void isValidDecodeQualification(final File file) {
        if(!TestData.checkAvailable(file)) {
            SystemUtils.LOG.warning(plugin +": isValidDecodeQualification file " + file + " not found");
            missingInputs++;
            return;
        }
        checkedInputs++;
        DecodeQualification decodeQualification = plugin.getDecodeQualification(file);
        assertEquals(file.getPath() + " DecodeQualification="+decodeQualification,
                DecodeQualification.INTENDED, decodeQualification);
    }

    protected void isInValidDecodeQualification(final File file) {
        DecodeQualification decodeQualification = plugin.getDecodeQualification(file);
        assertEquals(file.getPath() + " DecodeQualification="+decodeQualification,
                DecodeQualification.UNABLE, decodeQualification);
    }

    @Test
    public void testAvailableProductIOReader() {
        for(String formatName : plugin.getFormatNames()) {
            ProductReader productReader = ProductIO.getProductReader(formatName);
            assertNotNull("ProductReader not found for " +formatName, productReader);
        }
    }

    @Test
    public void testGetDescription() {
        final String desc = plugin.getDescription(null);
        assertNotNull("ReaderPlugIn description invalid", desc);
        assertFalse("ReaderPlugIn description invalid", desc.isEmpty());
    }

    @Test
    public void testGetProductFileFilter() {
        SnapFileFilter fileFilter = plugin.getProductFileFilter();
        assertNotNull(fileFilter);

        for(String fileName : getValidPrimaryMetadataFileNames()) {
            File file = new File(fileName);
            assertTrue("FileFilter fails to accept "+ fileName, fileFilter.accept(file));
        }
    }

    @Test
    public void testIsValidProductName() {
        for(String str : getValidPrimaryMetadataFileNames()) {
            assertTrue(str +" not interpreted as a valid metadata file name", plugin.isPrimaryMetadataFileName(str));
        }

        for(String str : getInvalidPrimaryMetadataFileNames()) {
            assertFalse(str+" mistakenly interpreted as a valid metadata file name", plugin.isPrimaryMetadataFileName(str));
        }
    }

    protected abstract String[] getValidPrimaryMetadataFileNames();

    protected abstract String[] getInvalidPrimaryMetadataFileNames();
}
