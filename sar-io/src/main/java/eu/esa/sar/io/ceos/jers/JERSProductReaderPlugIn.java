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
package eu.esa.sar.io.ceos.jers;

import eu.esa.sar.io.ceos.CEOSProductReaderPlugIn;
import org.esa.snap.engine_utilities.util.ZipUtils;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;

import java.nio.file.Path;

/**
 * The ReaderPlugIn for JERS products.
 */
public class JERSProductReaderPlugIn extends CEOSProductReaderPlugIn {

    public JERSProductReaderPlugIn() {
        constants = new JERSConstants();
    }

    /**
     * Creates an instance of the actual product reader class. This method should never return <code>null</code>.
     *
     * @return a new reader instance, never <code>null</code>
     */
    @Override
    public ProductReader createReaderInstance() {
        return new JERSProductReader(this);
    }

    @Override
    protected DecodeQualification checkProductQualification(final Path path) {
        final String name = path.getFileName().toString().toUpperCase();
        if (name.endsWith(".ZIP")) {
            // a JERS zip holds a JERS volume file (J1*.01, VDF*, VOL*); the name alone claimed any J1*.zip (review X4)
            if (name.startsWith("J1") && (ZipUtils.findInZip(path.toFile(), "", ".01")
                    || ZipUtils.findInZip(path.toFile(), "", "", "vdf") != null
                    || ZipUtils.findInZip(path.toFile(), "", "", "vol") != null)) {
                return DecodeQualification.INTENDED;
            }
            return DecodeQualification.UNABLE;
        }
        if (isVolumeFile(name)) {
            final JERSProductReader reader = new JERSProductReader(this);
            return checkAndClose(reader, () -> reader.checkProductQualification(path));
        }
        if(name.startsWith("J1") && name.endsWith(".01")) {
            final JERSProductReader reader = new JERSProductReader(this);
            return checkAndClose(reader, () -> reader.checkProductQualification(path));
        }
        return DecodeQualification.UNABLE;
    }
}
