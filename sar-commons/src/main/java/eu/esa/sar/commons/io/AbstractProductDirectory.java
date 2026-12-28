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
package eu.esa.sar.commons.io;

import com.bc.ceres.core.VirtualDir;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.util.Guardian;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.util.ZipUtils;

import java.awt.*;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
import java.util.*;
import java.util.List;
import java.util.zip.ZipFile;

/**
 * This class represents a product directory.
 */
public abstract class AbstractProductDirectory {

    protected VirtualDir productDir = null;
    protected String baseName;
    protected File baseDir;
    protected String rootFolder = null;
    protected final File productInputFile;

    private boolean isSLC = false;
    private boolean isMapProjected;

    protected transient final Map<String, ImageIOFile> bandImageFileMap = new TreeMap<>();
    protected transient final Map<Band, ImageIOFile.BandInfo> bandMap = new HashMap<>(3);

    protected AbstractProductDirectory(final File inputFile) {
        Guardian.assertNotNull("inputFile", inputFile);
        this.productInputFile = inputFile;

        createProductDir(inputFile);
    }

    protected void createProductDir(final File inputFile) {
        if (ZipUtils.isZip(inputFile)) {
            baseDir = FileUtils.getCachedFile(inputFile);
            productDir = ProductUtils.getProductVirtualDir(baseDir);
            baseName = baseDir.getName();
            if(baseName.endsWith(".zip")) {
                baseName = baseName.substring(0, baseName.lastIndexOf(".zip"));
            }
        } else {
            if(inputFile.isDirectory()) {
                baseDir = inputFile;
            } else {
                baseDir = inputFile.getParentFile();
            }
            productDir = ProductUtils.getProductVirtualDir(baseDir);
            baseName = baseDir.getName();
        }
    }

    public final String getRootFolder() {
        if (rootFolder == null)
            rootFolder = findRootFolder();
        return rootFolder;
    }

    protected String findRootFolder() {
        String rootFolder = "";
        try {
            if (productDir != null && productDir.isCompressed()) {
                rootFolder = ZipUtils.getRootFolder(baseDir, getHeaderFileName());
            }
        } catch (IOException e) {
            SystemUtils.LOG.severe("Unable to get root path from zip file " + e.getMessage());
        }
        return rootFolder;
    }

    protected static MetadataElement getElem(MetadataElement elem, String... names) {
        for(String name : names) {
            if(elem.containsElement(name)) {
                return elem.getElement(name);
            }
        }
        return null;
    }

    protected static double getDouble(MetadataElement elem, String... names) {
        for(String name : names) {
            if(elem.containsAttribute(name)) {
                return elem.getAttributeDouble(name);
            }
        }
        throw new IllegalArgumentException("Metadata attribute '" + Arrays.toString(names) + "' not found");
    }

    protected static int getInt(MetadataElement elem, String... names) {
        for(String name : names) {
            if(elem.containsAttribute(name)) {
                return elem.getAttributeInt(name);
            }
        }
        throw new IllegalArgumentException("Metadata attribute '" + Arrays.toString(names) + "' not found");
    }

    protected static String getString(MetadataElement elem, String... names) {
        for(String name : names) {
            if(elem.containsAttribute(name)) {
                return elem.getAttributeString(name);
            }
        }
        throw new IllegalArgumentException("Metadata attribute '" + Arrays.toString(names) + "' not found");
    }

    protected VirtualDir getProductDir() {
        return productDir;
    }

    protected String getRelativePathToImageFolder() {
        return getRootFolder();
    }

    public abstract void readProductDirectory() throws IOException;

    protected String getHeaderFileName() {
        return productInputFile.getName();
    }

    protected abstract void addImageFile(final String imgPath, final MetadataElement newRoot) throws IOException;

    public boolean isSLC() {
        return isSLC;
    }

    protected void setSLC(boolean flag) {
        isSLC = flag;
    }

    public boolean isMapProjected() {
        return isMapProjected;
    }

    protected boolean isCompressed() {
        return productDir.isCompressed();
    }

    protected final void findImages(final String parentPath, final MetadataElement newRoot) throws IOException {
        String[] listing;
        try {
            listing = getProductDir().list(parentPath);
        } catch (FileNotFoundException e) {
            listing = null;
        }
        if (listing != null) {
            final List<String> sortedList = Arrays.asList(listing);
            Collections.sort(sortedList);

            for (String fileName : sortedList) {
                addImageFile(parentPath + fileName, newRoot);
            }
        }
    }

    protected String getBandFileNameFromImage(final String imgPath) {
        if(imgPath.contains("/"))
            return imgPath.substring(imgPath.lastIndexOf('/') + 1).toLowerCase();
        return imgPath;
    }

    protected Dimension getBandDimensions(final MetadataElement newRoot, final String bandMetadataName) {
        final MetadataElement absRoot = newRoot.getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final MetadataElement bandMetadata = absRoot.getElement(bandMetadataName);
        final int width, height;
        if(bandMetadata != null) {
            width = bandMetadata.getAttributeInt(AbstractMetadata.num_samples_per_line);
            height = bandMetadata.getAttributeInt(AbstractMetadata.num_output_lines);
        } else {
            width = absRoot.getAttributeInt(AbstractMetadata.num_samples_per_line);
            height = absRoot.getAttributeInt(AbstractMetadata.num_output_lines);
        }
        return new Dimension(width, height);
    }

    protected void findImages(final MetadataElement newRoot) throws IOException {
        final String parentPath = getRelativePathToImageFolder();
        findImages(parentPath, newRoot);
    }

    public ImageIOFile.BandInfo getBandInfo(final Band destBand) {
        ImageIOFile.BandInfo bandInfo = bandMap.get(destBand);
        if(bandInfo == null) {
            for(Band srcBand : bandMap.keySet()) {
                if(srcBand.getName().equals(destBand.getName())) {
                    bandInfo = bandMap.get(srcBand);
                }
            }
        }
        return bandInfo;
    }

    public void close() throws IOException {
        // close every band and the product dir even if one of them fails, then report the first failure
        IOException failure = null;
        for (ImageIOFile img : bandImageFileMap.values()) {
            try {
                img.close();
            } catch (IOException | RuntimeException e) {
                failure = addFailure(failure, e);
            }
        }
        try {
            if (productDir != null) {
                productDir.close();
            }
        } catch (RuntimeException e) {
            failure = addFailure(failure, e);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static IOException addFailure(final IOException failure, final Exception e) {
        if (failure == null) {
            return e instanceof IOException ? (IOException) e : new IOException(e);
        }
        failure.addSuppressed(e);
        return failure;
    }

    protected abstract void addBands(final Product product) throws IOException;

    protected abstract void addGeoCoding(final Product product);

    protected abstract void addTiePointGrids(final Product product) throws IOException;

    protected abstract void addAbstractedMetadataHeader(final MetadataElement root) throws IOException;

    protected abstract String getProductName();

    protected abstract String getProductType();

    protected String getProductDescription() {
        return "";
    }

    protected abstract MetadataElement addMetaData() throws IOException;

    public String[] listFiles(final String path) throws IOException {
        try {
            final String[] listing = productDir.list(path);
            final List<String> sortedList = Arrays.asList(listing);
            Collections.sort(sortedList);

            final List<String> files = new ArrayList<>(listing.length);
            for (String listEntry : sortedList) {
                String entryPath = listEntry;
                if(!path.isEmpty()) {
                    entryPath = path +"/"+ listEntry;
                }
                if (!isDirectory(entryPath)) {
                    files.add(listEntry);
                }
            }
            return files.toArray(new String[0]);
        } catch (FileNotFoundException e) {
            return new String[]{};
        } catch (Exception e) {
            throw new IOException("Product is corrupt or incomplete\n"+e.getMessage());
        }
    }

    public String[] findFilesContaining(final String path, final String searchString) {
        final List<String> list = new ArrayList<>();
        try {
            final String[] files = listFiles(path);
            for (String file : files) {
                if (file.contains(searchString)) {
                    list.add(file);
                }
            }
        } catch (IOException e) {
            SystemUtils.LOG.severe("Error listing files in " + path);
        }
        return list.toArray(new String[0]);
    }

    boolean isDirectory(final String path) throws IOException {
        if (productDir.isCompressed()) {
            if (path.contains(".")) {
                int sepIndex = path.lastIndexOf('/');
                int dotIndex = path.lastIndexOf('.');
                return dotIndex < sepIndex;
            } else {
                try (ZipFile productZip = new ZipFile(baseDir, ZipFile.OPEN_READ)) {
                    return productZip.stream()
                            .anyMatch(ze -> ze.isDirectory() && ze.getName().equals(path));
                }
            }
        } else {
            return productDir.getFile(path).isDirectory();
        }
    }

    public File getFile(final String path) throws IOException {
        return getProductDir().getFile(path);
    }

    public boolean exists(final String path) {
        return getProductDir().exists(path);
    }

    public InputStream getInputStream(final String path) throws IOException {
        InputStream inStream = getProductDir().getInputStream(path);
        if(inStream == null) {
            throw new IOException("Product is corrupt or incomplete: unreadable "+path);
        }
        return inStream;
    }

    /**
     * Opens an image file of the product for an {@link ImageIOFile}. For an unpacked product this is a random-access
     * {@link FileImageInputStream}: its length is known, so {@link TiffDataExtent} can refuse a truncated TIFF at open
     * (review N5), and a TIFF whose IFD sits at the end of the file is not pulled through a cache to reach it. Inside a
     * zip the entry is wrapped in a memory or file cache stream, as before.
     *
     * An empty image file is refused: it used to return null and the band was dropped, so a download that stopped at
     * zero bytes opened as a product with fewer polarisations (adversarial review).
     */
    protected ImageInputStream openImageStream(final String imgPath, final Dimension bandDimensions) throws IOException {
        if (!isCompressed()) {
            final File file = getFile(imgPath);
            if (file == null || !file.isFile()) {
                throw new IOException("Product is corrupt or incomplete: unreadable " + imgPath);
            }
            if (file.length() == 0) {
                throw new IOException("Product is corrupt or incomplete: " + imgPath + " is empty");
            }
            return new FileImageInputStream(file);
        }
        final InputStream inStream = getInputStream(imgPath);
        if (inStream.available() <= 0) {
            inStream.close();
            throw new IOException("Product is corrupt or incomplete: " + imgPath + " is empty");
        }
        final ImageInputStream imgStream = ImageIOFile.createImageInputStream(inStream, bandDimensions);
        if (imgStream == null) {
            inStream.close();
            throw new IOException("Unable to open " + imgPath);
        }
        return checkImageExtent(imgStream, imgPath);
    }

    /**
     * Length of an image file of the product: the file in a folder, the uncompressed entry size in a zip; -1 if
     * unknown. For {@link TiffDataExtent} on cache streams, which report no length.
     */
    protected long imageFileLength(final String imgPath) {
        try {
            if (!isCompressed()) {
                final File file = getFile(imgPath);
                return file != null && file.isFile() ? file.length() : -1;
            }
            final File base = getProductDir().getBaseFile();
            if (base != null && base.isFile()) {
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(base)) {
                    final java.util.zip.ZipEntry entry = zip.getEntry(imgPath);
                    return entry != null ? entry.getSize() : -1;
                }
            }
        } catch (IOException e) {
            SystemUtils.LOG.fine("No length for " + imgPath + ": " + e.getMessage());
        }
        return -1;
    }

    /**
     * Refuses a truncated TIFF behind a cache stream (zip entry or input stream), which cannot give its length;
     * closes the stream on refusal.
     */
    protected ImageInputStream checkImageExtent(final ImageInputStream stream, final String imgPath)
            throws IOException {
        if (stream == null) {
            return null;
        }
        try {
            TiffDataExtent.check(stream, imgPath, imageFileLength(imgPath));
            return stream;
        } catch (IOException | RuntimeException e) {
            closeOnFailure(stream, e);
            throw e;
        }
    }

    /** Closes a stream opened for an image file whose setup failed before an ImageIOFile took it over. */
    protected static void closeOnFailure(final ImageInputStream stream, final Throwable failure) {
        try {
            stream.close();
        } catch (IOException | RuntimeException closeError) {
            failure.addSuppressed(closeError); // includes "closed": ImageIOFile already closed it
        }
    }

    protected File getBaseDir() {
        return baseDir;
    }

    protected String getBaseName() {
        return baseName;
    }

    public Product createProduct() throws Exception {

        final MetadataElement newRoot = addMetaData();
        findImages(newRoot);

        Dimension dim = getProductDimensions(newRoot);

        final Product product = new Product(getProductName(), getProductType(), dim.width, dim.height);
        updateProduct(product, newRoot);

        addBands(product);

        isMapProjected = InputProductValidator.isMapProjected(product);

        addGeoCoding(product);
        addTiePointGrids(product);
        setLatLongMetadata(product);

        ReaderUtils.addMetadataIncidenceAngles(product);
        ReaderUtils.addMetadataProductSize(product);

        return product;
    }

    protected Dimension getProductDimensions(final MetadataElement newRoot) {
        final MetadataElement absRoot = newRoot.getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final int sceneWidth = absRoot.getAttributeInt(AbstractMetadata.num_samples_per_line);
        final int sceneHeight = absRoot.getAttributeInt(AbstractMetadata.num_output_lines);
        return new Dimension(sceneWidth, sceneHeight);
    }

    public static void updateProduct(final Product product, final MetadataElement newRoot) {
        if(newRoot != null) {
            final MetadataElement root = product.getMetadataRoot();
            for (MetadataElement elem : newRoot.getElements()) {
                root.addElement(elem);
            }
        }

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);

        product.setStartTime(absRoot.getAttributeUTC(AbstractMetadata.first_line_time));
        product.setEndTime(absRoot.getAttributeUTC(AbstractMetadata.last_line_time));

        product.setProductType(absRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
        product.setDescription(absRoot.getAttributeString(AbstractMetadata.SPH_DESCRIPTOR));
    }

    protected static void setLatLongMetadata(final Product product) {

        final GeoCoding geoCoding = product.getSceneGeoCoding();
        if(geoCoding != null) {
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);

            final GeoPos geoPos = new GeoPos();
            final int w = product.getSceneRasterWidth();
            final int h = product.getSceneRasterHeight();

            geoCoding.getGeoPos(new PixelPos(0, 0), geoPos);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_near_lat, geoPos.lat);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_near_long, geoPos.lon);
            geoCoding.getGeoPos(new PixelPos(w, 0), geoPos);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_far_lat, geoPos.lat);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_far_long, geoPos.lon);

            geoCoding.getGeoPos(new PixelPos(0, h), geoPos);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_near_lat, geoPos.lat);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_near_long, geoPos.lon);
            geoCoding.getGeoPos(new PixelPos(w, h), geoPos);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_far_lat, geoPos.lat);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_far_long, geoPos.lon);
        }
    }
}
