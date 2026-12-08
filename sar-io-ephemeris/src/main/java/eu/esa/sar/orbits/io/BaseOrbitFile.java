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
package eu.esa.sar.orbits.io;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.runtime.internal.IOHelper;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.dataop.downloadable.FtpDownloader;
import org.esa.snap.engine_utilities.datamodel.Orbits;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * Base class for Orbit files
 */
public abstract class BaseOrbitFile implements OrbitFile {
    protected final MetadataElement absRoot;
    protected Path orbitFile = null;

    protected FtpDownloader ftp = null;
    protected Map<String, Long> fileSizeMap = null;

    protected BaseOrbitFile(final MetadataElement absRoot) {
        this.absRoot = absRoot;
    }

    public abstract Path retrieveOrbitFile(final String orbitType) throws Exception;

    public abstract Orbits.OrbitVector getOrbitData(final double utc) throws Exception;

    public Path getOrbitFile() {
        return orbitFile;
    }

    protected static void getRemoteFiles(final FtpDownloader ftp, final Map<String, Long> fileSizeMap,
                                         final String remotePath, final Path localPath, final ProgressMonitor pm) {
        final Set<String> remoteFileNames = fileSizeMap.keySet();
        pm.beginTask("Downloading Orbit files from " + remotePath, remoteFileNames.size());
        for (String fileName : remoteFileNames) {
            if (pm.isCanceled()) break;

            final long fileSize = fileSizeMap.get(fileName);
            final Path localFile = localPath.resolve(fileName);
            if (Files.exists(localFile) && IOHelper.size(localFile) == fileSize)
                continue;
            try {
                int attempts = 0;
                while (attempts < 3) {
                    final FtpDownloader.FTPError result = ftp.retrieveFile(remotePath + '/' + fileName, localFile, fileSize);
                    if (result == FtpDownloader.FTPError.OK) {
                        break;
                    } else {
                        attempts++;
                        Files.delete(localFile);
                    }
                }
            } catch (Exception e) {
                IOHelper.delete(localFile);
                System.out.println(e.getMessage());
            }

            pm.worked(1);
        }
        pm.done();
    }

    protected boolean getRemoteFile(String remoteFTP, String remotePath, Path localFile) {
        try {
            if (ftp == null) {
                ftp = new FtpDownloader(remoteFTP);
                fileSizeMap = FtpDownloader.readRemoteFileList(ftp, remoteFTP, remotePath);
            }

            final String remoteFileName = localFile.getFileName().toString();
            final Long fileSize = fileSizeMap.get(remoteFileName);

            final FtpDownloader.FTPError result = ftp.retrieveFile(remotePath + remoteFileName, localFile, fileSize);
            if (result == FtpDownloader.FTPError.OK) {
                return true;
            } else {
                Files.delete(localFile);
            }

            return false;
        } catch (Exception e) {
            System.out.println(e.getMessage());
        }
        return false;
    }
}
