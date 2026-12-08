/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.orbits.io.envisat;

import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.dataio.envisat.EnvisatProductReaderPlugIn;
import org.esa.snap.engine_utilities.gpf.TestProcessor;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assume.assumeTrue;

/**
 * Test Product Reader.
 *
 * @author lveci
 */
public class TestEnvisatReader {

    static {
        TestUtils.initTestEnvironment();
    }

    private EnvisatProductReaderPlugIn readerPlugin;
    private ProductReader reader;

    private String[] productTypeExemptions = {"WVW", "WVI", "WVS", "WSS"};

    public TestEnvisatReader() {
        readerPlugin = new EnvisatProductReaderPlugIn();
        reader = readerPlugin.createReaderInstance();
    }

    private final static String inputASAR = TestData.inputSAR + "ASAR/";
    private final static Path[] rootPathsASAR = SARTests.loadFilePath(inputASAR);

    @Before
    public void setUp() {
        // If any of the file does not exist: the test will be ignored
        for(Path file : rootPathsASAR) {
            assumeTrue(file + " not found", Files.exists(file));
        }
    }

    /**
     * Open all files in a folder recursively
     *
     * @throws Exception anything
     */
    @Test
    public void testOpenAll() throws Exception {
        TestProcessor testProcessor = SARTests.createTestProcessor();
        testProcessor.recurseReadFolder(this, rootPathsASAR, readerPlugin, reader, productTypeExemptions, null);
    }
}
