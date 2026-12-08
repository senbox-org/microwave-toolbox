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
package eu.esa.sar.io.polsarpro;

import com.bc.ceres.core.runtime.internal.IOHelper;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.dataio.envi.EnviProductReaderPlugIn;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Locale;

public class PolsarProProductReaderPlugIn extends EnviProductReaderPlugIn {

    public static final String FORMAT_NAME = "PolSARPro";

    @Override
    public ProductReader createReaderInstance() {
        return new PolsarProProductReader(this);
    }

    @Override
    public String[] getFormatNames() {
        return new String[]{FORMAT_NAME};
    }

    @Override
    public String getDescription(Locale locale) {
        return "PolSARPro";
    }

    @Override
    public DecodeQualification getDecodeQualification(Object input) {
        if (input instanceof Path selectedFile) {
            final String fname = selectedFile.getFileName().toString().toLowerCase();
            if (fname.equals("config.txt") || fname.endsWith("bin.hdr")) {
                final Path folder = selectedFile.getParent();
                final Collection<Path> files = IOHelper.listFiles(folder);
                if (files != null) {
                    boolean hasConfigFile = false;
                    boolean hasHeaderFile = false;
                    for (Path file : files) {
                        final String name = file.getFileName().toString().toLowerCase();
                        if (name.equals("config.txt")) {
                            hasConfigFile = true;
                        } else if (name.endsWith("bin.hdr")) {
                            hasHeaderFile = true;
                        }
                    }
                    if(hasConfigFile && hasHeaderFile) {
                        return DecodeQualification.INTENDED;
                    }
                }
            }
        }

        return DecodeQualification.UNABLE;
    }
}
