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

import eu.esa.sar.iogdal.sicd.SicdNitfFile;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.util.io.SnapFileFilter;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.io.File;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Reader plug-in for Umbra SICD NITF files, read natively (both I and Q).
 */
public class UmbraSICDNativeReaderPlugIn implements ProductReaderPlugIn {

    private static final String[] FORMAT_NAMES = {"Umbra SICD"};
    private static final String[] EXTENSIONS = {".nitf"};
    private static final String DESCRIPTION = "Umbra SICD (native NITF reader)";
    private static final Class[] INPUT_TYPES = {Path.class, File.class, String.class};

    @Override
    public DecodeQualification getDecodeQualification(Object input) {
        final Path path = ReaderUtils.getPathFromInput(input);
        if (path == null) {
            return DecodeQualification.UNABLE;
        }
        return isUmbraSicd(path.toFile()) ? DecodeQualification.INTENDED : DecodeQualification.UNABLE;
    }

    /** NITF named *.nitf whose first image segment is SICD and whose source/title names Umbra. */
    static boolean isUmbraSicd(File file) {
        if (!file.isFile() || !file.getName().toLowerCase(Locale.ROOT).endsWith(".nitf")) {
            return false;
        }
        final String[] sniff = SicdNitfFile.sniff(file);
        if (sniff == null || !sniff[1].startsWith("SICD")) {
            return false;
        }
        final String source = (sniff[0] + " " + sniff[2]).toLowerCase(Locale.ROOT);
        return source.contains("umbra");
    }

    @Override
    public Class[] getInputTypes() {
        return INPUT_TYPES;
    }

    @Override
    public ProductReader createReaderInstance() {
        return new UmbraSICDNativeProductReader(this);
    }

    @Override
    public String[] getFormatNames() {
        return FORMAT_NAMES;
    }

    @Override
    public String[] getDefaultFileExtensions() {
        return EXTENSIONS;
    }

    @Override
    public String getDescription(Locale locale) {
        return DESCRIPTION;
    }

    @Override
    public SnapFileFilter getProductFileFilter() {
        return new SnapFileFilter(FORMAT_NAMES[0], EXTENSIONS, DESCRIPTION);
    }
}
