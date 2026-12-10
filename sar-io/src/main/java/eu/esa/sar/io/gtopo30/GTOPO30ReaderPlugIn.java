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
package eu.esa.sar.io.gtopo30;

import eu.esa.sar.io.netcdf.NetCDFReaderPlugIn;
import org.esa.snap.core.dataio.DecodeQualification;

/**
 * The ReaderPlugIn for GTOPO30 tiles.
 */
public class GTOPO30ReaderPlugIn extends NetCDFReaderPlugIn {

    private final static String[] GTOPO30_FORMAT_NAMES = {"GTOPO30"};
    private final static String[] GTOPO30_FORMAT_FILE_EXTENSIONS = {".dem"};
    private final static String GTOPO30_PLUGIN_DESCRIPTION = "GTOPO30 DEM Tiles";

    public GTOPO30ReaderPlugIn() {
        FORMAT_NAMES = GTOPO30_FORMAT_NAMES;
        FORMAT_FILE_EXTENSIONS = GTOPO30_FORMAT_FILE_EXTENSIONS;
        PLUGIN_DESCRIPTION = GTOPO30_PLUGIN_DESCRIPTION;
    }

    protected DecodeQualification isIntended(final String extension) {
        return DecodeQualification.SUITABLE;
    }

    /**
     * A GTOPO30 tile is {@code <tile>.DEM} with its {@code <tile>.HDR} beside it. "dem" without the dot, and no header
     * check, claimed every GAMMA {@code *.dem} (which has a {@code .dem.par}) (review X4).
     */
    @Override
    public DecodeQualification getDecodeQualification(final Object input) {
        final java.nio.file.Path path = org.esa.snap.engine_utilities.gpf.ReaderUtils.getPathFromInput(input);
        if (path == null || path.getFileName() == null || path.getParent() == null) {
            return DecodeQualification.UNABLE;
        }
        final String name = path.getFileName().toString();
        if (!name.toLowerCase().endsWith(".dem")) {
            return DecodeQualification.UNABLE;
        }
        final String base = name.substring(0, name.length() - 4);
        final java.nio.file.Path dir = path.getParent();
        final boolean hasHeader = java.nio.file.Files.exists(dir.resolve(base + ".hdr"))
                || java.nio.file.Files.exists(dir.resolve(base + ".HDR"));
        final boolean isGamma = java.nio.file.Files.exists(dir.resolve(name + ".par"));
        return hasHeader && !isGamma ? DecodeQualification.SUITABLE : DecodeQualification.UNABLE;
    }
}
