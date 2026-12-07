/*
 * Copyright (C) 2021 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.commons.io;

import com.bc.ceres.core.runtime.internal.IOHelper;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;

public interface SARProductReaderPlugIn extends ProductReaderPlugIn {

    String[] getProductMetadataFileExtensions();

    String[] getProductMetadataFilePrefixes();

    default Path findMetadataFile(final Path folder) {
        if (Files.isDirectory(folder)) {
            final Collection<Path> fileList = IOHelper.listFiles(folder);
            if (fileList != null) {
                // root directory first
                for (Path f : fileList) {
                    if (isPrimaryMetadataFileName(f.getFileName().toString())) {
                        return f;
                    }
                }
                for (Path f : fileList) {
                    if (Files.isDirectory(f)) {
                        final Collection<Path> fileList2 = IOHelper.listFiles(f);
                        if (fileList2 != null) {
                            for (Path f2 : fileList2) {
                                if (isPrimaryMetadataFileName(f2.getFileName().toString())) {
                                    return f2;
                                }
                            }
                        }
                    }
                }
            }
        } else {
            try {
                final String name = folder.getFileName() == null ? "" : folder.getFileName().toString();
                if (isPrimaryMetadataFileName(name)) {
                    return folder;
                } else {
                    final Path file = folder.toRealPath();
                    final String fileName = FileUtils.getFilenameWithoutExtension(file.getFileName());
                    for(String ext : getProductMetadataFileExtensions()) {
                        final Path metadataFile = file.getParent().resolve(fileName+ext);
                        if (Files.exists(metadataFile) && isPrimaryMetadataFileName(metadataFile.getFileName().toString())) {
                            return metadataFile;
                        }
                    }
                }
            } catch (IOException e) {
                SystemUtils.LOG.severe("Unable to findMetadataFile " + e.getMessage());
            }
        }
        return null;
    }

    default boolean isPrimaryMetadataFileName(final String metadataFileName) {
        final String filename = metadataFileName.toUpperCase();
        for(String ext : getProductMetadataFileExtensions()) {
            if (filename.endsWith(ext.toUpperCase())) {
                final String[] prefixes = getProductMetadataFilePrefixes();
                if (prefixes == null || prefixes.length == 0) {
                    return true;
                }
                for (String prefix : prefixes) {
                    if (filename.startsWith(prefix.toUpperCase())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
