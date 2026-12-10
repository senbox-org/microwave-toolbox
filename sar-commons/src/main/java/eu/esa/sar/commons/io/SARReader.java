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

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.runtime.RuntimeContext;
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.dataio.ProductSubsetBuilder;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.datamodel.quicklooks.Quicklook;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Common functions for readers
 */
public abstract class SARReader extends AbstractProductReader {

    private static String[] elemsToKeep = {"Abstracted_Metadata", "MAIN_PROCESSING_PARAMS_ADS", "DSD", "SPH", "lutSigma"};

    protected SARReader(ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    protected abstract Product readProductNodesImpl() throws IOException;

    /**
     * Honours the subset definition for every SAR reader (review X1). SNAP's base class hands the definition to
     * {@link #readProductNodesImpl()} and expects the reader to apply it; SAR readers build the full scene. So the full
     * product is read without a subset and the subset is cut from it with {@link ProductSubsetBuilder}: region (pixel or
     * geometry), sub-sampling, band selection and polygon, with SNAP's update of the abstracted metadata (line count,
     * first line time, slant range to first pixel, SRGR origin, corner coordinates). Disposing the subset disposes the
     * full product and closes this reader.
     * <p>
     * A definition that only asks to ignore metadata is passed through as before: SAR operators need the abstracted
     * metadata. Readers that apply the definition themselves (or delegate to a reader that does) override
     * {@link #appliesSubsetDef()}.
     */
    @Override
    public Product readProductNodes(final Object input, final ProductSubsetDef subsetDef) throws IOException {
        if (subsetDef == null || appliesSubsetDef() || !selectsPartOfProduct(subsetDef)) {
            return openOrClose(input, subsetDef);
        }
        final Product full = openOrClose(input, null);
        Product result = full;
        try {
            // Two stages: snap-engine's AbstractProductReader.readBandRasterData validates a source-coordinate region
            // against the (smaller) sub-sampled product and throws, so region and sub-sampling cannot be combined in
            // one ProductSubsetBuilder. Stage 1 cuts region / polygon / bands at full resolution, stage 2 sub-samples.
            // Each stage owns the one below it, so disposing the result disposes everything.
            final boolean subSampled = subsetDef.getSubSamplingX() > 1 || subsetDef.getSubSamplingY() > 1;
            final ProductSubsetDef cut = copyWithoutSubSampling(subsetDef, full);
            // the incidence grid says which side near range is on; a band selection used to drop it in stage 1, so
            // stage 2 (snap-engine's and ours) took near range to be on the left. Keep it through the stages.
            final boolean dropIncidence = keepIncidenceGrid(cut, full);
            if (selectsPartOfProduct(cut)) {
                result = ProductSubsetBuilder.createProductSubset(result, true, cut, full.getName(), full.getDescription());
            }
            if (subSampled) {
                final ProductSubsetDef step = new ProductSubsetDef();
                step.setSubSampling(subsetDef.getSubSamplingX(), subsetDef.getSubSamplingY());
                final Product beforeStep = result;
                result = ProductSubsetBuilder.createProductSubset(result, true, step, full.getName(), full.getDescription());
                updateSubSampledMetadata(beforeStep, result, subsetDef.getSubSamplingX(), subsetDef.getSubSamplingY(),
                        isNearRangeOnLeft(full));
            }
            if (dropIncidence) {
                final TiePointGrid incidence = result.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE);
                if (incidence != null) {
                    result.removeTiePointGrid(incidence);
                }
            }
            result.setFileLocation(full.getFileLocation());
            return result;
        } catch (IOException | RuntimeException | Error e) {
            result.dispose(); // disposes the stages below it, down to the full product
            throw e;
        }
    }

    /**
     * A reader whose open fails is closed before the error propagates: nobody else can close it (no product is
     * returned), and most readers caught the error and rethrew it with their product directory and its files still
     * open (review X6: Windows file locks). Readers' close() must therefore tolerate a partly built state; a close
     * error is attached to the open error, never thrown in its place.
     */
    private Product openOrClose(final Object input, final ProductSubsetDef subsetDef) throws IOException {
        try {
            return super.readProductNodes(input, subsetDef);
        } catch (IOException | RuntimeException | Error e) {
            try {
                close();
            } catch (Exception closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    /**
     * snap-engine's ProductSubsetBuilder updates the abstracted metadata for a region but not for sub-sampling: the
     * line time interval, pixel spacings and last line time keep their full-resolution values, and with near range on
     * the right the slant range to the first pixel is not moved to the sub-sampled near-range column.
     */
    static void updateSubSampledMetadata(final Product source, final Product target, final int stepX, final int stepY,
                                         final boolean nearRangeOnLeft) {
        final MetadataElement srcAbs = source.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final MetadataElement trgAbs = target.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        if (srcAbs == null || trgAbs == null) {
            return;
        }
        scale(trgAbs, srcAbs, AbstractMetadata.line_time_interval, stepY);
        scale(trgAbs, srcAbs, AbstractMetadata.azimuth_spacing, stepY);
        scale(trgAbs, srcAbs, AbstractMetadata.range_spacing, stepX);

        final ProductData.UTC first = trgAbs.getAttributeUTC(AbstractMetadata.first_line_time, null);
        final ProductData.UTC srcFirst = srcAbs.getAttributeUTC(AbstractMetadata.first_line_time, null);
        final ProductData.UTC srcLast = srcAbs.getAttributeUTC(AbstractMetadata.last_line_time, null);
        final double lti = trgAbs.getAttributeDouble(AbstractMetadata.line_time_interval, 0);
        if (first != null && srcFirst != null && srcLast != null && lti > 0) {
            // time may run backwards down the image (RADARSAT-1 "DECREASE": first_line_time is the latest line)
            final double direction = srcLast.getMJD() < srcFirst.getMJD() ? -1.0 : 1.0;
            final double lastMjd = first.getMJD()
                    + direction * (target.getSceneRasterHeight() - 1) * lti / Constants.secondsInDay;
            AbstractMetadata.setAttribute(trgAbs, AbstractMetadata.last_line_time, new ProductData.UTC(lastMjd));
        }

        if (stepX > 1 && !nearRangeOnLeft && srcAbs.getAttributeInt(AbstractMetadata.srgr_flag, 0) == 0
                && trgAbs.containsAttribute(AbstractMetadata.slant_range_to_first_pixel)) {
            // near range = the target's last column = source column (w - 1) * step, short of the source's last one
            final int skipped = source.getSceneRasterWidth() - 1 - (target.getSceneRasterWidth() - 1) * stepX;
            final double near = srcAbs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel)
                    + skipped * srcAbs.getAttributeDouble(AbstractMetadata.range_spacing, 0);
            AbstractMetadata.setAttribute(trgAbs, AbstractMetadata.slant_range_to_first_pixel, near);
        }
    }

    private static void scale(final MetadataElement trg, final MetadataElement src, final String name, final int step) {
        if (step > 1 && trg.containsAttribute(name) && src.containsAttribute(name)) {
            AbstractMetadata.setAttribute(trg, name, src.getAttributeDouble(name) * step);
        }
    }

    /**
     * Adds the incidence grid to a band selection that left it out; true when it was added and must be removed from
     * the result.
     */
    private static boolean keepIncidenceGrid(final ProductSubsetDef cut, final Product full) {
        final String[] nodes = cut.getNodeNames();
        if (nodes == null || full.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE) == null
                || cut.isNodeAccepted(OperatorUtils.TPG_INCIDENT_ANGLE)) {
            return false;
        }
        cut.addNodeName(OperatorUtils.TPG_INCIDENT_ANGLE);
        return true;
    }

    private static boolean isNearRangeOnLeft(final Product product) {
        final TiePointGrid incidence = product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE);
        if (incidence == null) {
            return true;
        }
        return incidence.getPixelDouble(0, 0) <= incidence.getPixelDouble(product.getSceneRasterWidth() - 1, 0);
    }

    private static ProductSubsetDef copyWithoutSubSampling(final ProductSubsetDef def, final Product full)
            throws IOException {
        final ProductSubsetDef cut = new ProductSubsetDef();
        cut.setSubsetRegion(pixelRegion(def.getSubsetRegion(), full));
        cut.setSubsetPolygon(def.getSubsetPolygon());
        cut.setRegionMap(def.getRegionMap());
        if (def.getNodeNames() != null) {
            cut.setNodeNames(def.getNodeNames());
        }
        cut.setIgnoreMetadata(def.isIgnoreMetadata());
        return cut;
    }

    /**
     * A geometry region as the pixel region it covers on the full product. ProductSubsetDef.getRegion(), which
     * ProductSubsetBuilder cuts with, knows pixel regions only: a geometry region came back as the whole scene.
     */
    static org.esa.snap.core.subset.AbstractSubsetRegion pixelRegion(
            final org.esa.snap.core.subset.AbstractSubsetRegion region, final Product full) throws IOException {
        if (region == null || region instanceof org.esa.snap.core.subset.PixelSubsetRegion) {
            return region;
        }
        final java.awt.Rectangle pixels;
        try {
            pixels = region.computeProductPixelRegion(full.getSceneGeoCoding(), full.getSceneRasterWidth(),
                    full.getSceneRasterHeight(), false); // border pixels included
        } catch (RuntimeException e) {
            throw new IOException("Unable to subset " + full.getName() + " by geometry: " + e.getMessage(), e);
        }
        if (pixels == null || pixels.isEmpty()) {
            throw new IOException("The subset geometry does not intersect " + full.getName());
        }
        return new org.esa.snap.core.subset.PixelSubsetRegion(pixels, 0);
    }

    /** True when the reader applies {@link #getSubsetDef()} itself, e.g. by passing it to a delegate reader. */
    protected boolean appliesSubsetDef() {
        return false;
    }

    private static boolean selectsPartOfProduct(final ProductSubsetDef def) {
        return def.getSubsetRegion() != null || def.getSubsetPolygon() != null || def.getNodeNames() != null
                || def.getSubSamplingX() > 1 || def.getSubSamplingY() > 1;
    }

    protected abstract void readBandRasterDataImpl(int sourceOffsetX,
                                                   int sourceOffsetY,
                                                   int sourceWidth,
                                                   int sourceHeight,
                                                   int sourceStepX,
                                                   int sourceStepY,
                                                   Band destBand,
                                                   int destOffsetX,
                                                   int destOffsetY,
                                                   int destWidth,
                                                   int destHeight,
                                                   ProductData destBuffer,
                                                   ProgressMonitor pm) throws IOException;

    protected static void setQuicklookBandName(final Product product) {

        final Band[] bands = product.getBands();
        for (Band band : bands) {
            String unit = band.getUnit();
            if (unit != null && (unit.contains("intensity") || unit.contains("amplitude"))) {
                product.setQuicklookBandName(band.getName());
                return;
            }
        }
        // if not intensity bands found find first amplitude
        for (Band band : bands) {
            String unit = band.getUnit();
            if (unit != null && (unit.contains("amplitude"))) {
                product.setQuicklookBandName(band.getName());
                return;
            }
        }
    }

    protected void addQuicklook(final Product product, final String name, final File qlFile) {
        if(qlFile != null) {
            product.getQuicklookGroup().add(new Quicklook(product, name, qlFile));
        }
    }

    protected static void addPauliQuicklooks(final Product product) {
        final InputProductValidator validator = new InputProductValidator(product);
        if(validator.isFullPolSLC()) {
            final Band[] pauliBands = pauliVirtualBands(product);
            product.getQuicklookGroup().add(new Quicklook(product, "Pauli", pauliBands));
        }
    }

    protected static Band[] pauliVirtualBands(final Product product) {

        final VirtualBand r = new VirtualBand("pauli_r",
                ProductData.TYPE_FLOAT32,
                product.getSceneRasterWidth(),
                product.getSceneRasterHeight(),
                "((i_HH-i_VV)*(i_HH-i_VV)+(q_HH-q_VV)*(q_HH-q_VV))/2");

        final VirtualBand g = new VirtualBand("pauli_g",
                ProductData.TYPE_FLOAT32,
                product.getSceneRasterWidth(),
                product.getSceneRasterHeight(),
                "((i_HV+i_VH)*(i_HV+i_VH)+(q_HV+q_VH)*(q_HV+q_VH))/2");

        final VirtualBand b = new VirtualBand("pauli_b",
                ProductData.TYPE_FLOAT32,
                product.getSceneRasterWidth(),
                product.getSceneRasterHeight(),
                "((i_HH+i_VV)*(i_HH+i_VV)+(q_HH+q_VV)*(q_HH+q_VV))/2");

        return new Band[] {r, g, b};
    }

    public static Band createVirtualIntensityBand(final Product product, final Band band, final String countStr) {
        final String bandName = band.getName();
        final double nodatavalue = band.getNoDataValue();
        final String expression = bandName +" == " + nodatavalue +" ? " + nodatavalue +" : " + bandName + " * " + bandName;

        final VirtualBand virtBand = new VirtualBand("Intensity" + countStr,
                ProductData.TYPE_FLOAT32,
                band.getRasterWidth(),
                band.getRasterHeight(),
                expression);
        virtBand.setUnit(Unit.INTENSITY);
        virtBand.setDescription("Intensity from complex data");
        virtBand.setNoDataValueUsed(true);
        virtBand.setNoDataValue(nodatavalue);

        if (band.getGeoCoding() != product.getSceneGeoCoding()) {
            virtBand.setGeoCoding(band.getGeoCoding());
        }

        product.addBand(virtBand);
        return virtBand;
    }

    public static String findPolarizationInBandName(final String bandName) {

        final String id = bandName.toUpperCase();
        if (id.contains("HH") || id.contains("H/H") || id.contains("H-H"))
            return "HH";
        else if (id.contains("VV") || id.contains("V/V") || id.contains("V-V"))
            return "VV";
        else if (id.contains("HV") || id.contains("H/V") || id.contains("H-V"))
            return "HV";
        else if (id.contains("VH") || id.contains("V/H") || id.contains("V-H"))
            return "VH";

        return null;
    }

    protected void addCommonSARMetadata(final Product product) {
        if(product.getSceneGeoCoding() == null) {
            return;
        }
        GeoPos geoPos = product.getSceneGeoCoding().getGeoPos(
                new PixelPos(product.getSceneRasterWidth() / 2, product.getSceneRasterHeight() / 2), null);

        GeoPos geoPos2 = product.getSceneGeoCoding().getGeoPos(
                new PixelPos(product.getSceneRasterWidth() / 2, (product.getSceneRasterHeight() / 2) + 100), null);
        GeoUtils.DistanceHeading heading = GeoUtils.vincenty_inverse(geoPos, geoPos2);

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        AbstractMetadata.setAttribute(absRoot, "centre_lat", geoPos.getLat());
        AbstractMetadata.setAttribute(absRoot, "centre_lon", geoPos.getLon());
        AbstractMetadata.setAttribute(absRoot, "centre_heading", heading.heading1);
        AbstractMetadata.setAttribute(absRoot, "centre_heading2", heading.heading2);
    }

    public static void discardUnusedMetadata(final Product product) {
        final String dicardUnusedMetadata = RuntimeContext.getModuleContext().getRuntimeConfig().
                getContextProperty("discard.unused.metadata");
        if (dicardUnusedMetadata.equalsIgnoreCase("true")) {
            removeUnusedMetadata(AbstractMetadata.getOriginalProductMetadata(product));
        }
    }

    private static void removeUnusedMetadata(final MetadataElement root) {
        final MetadataElement[] elems = root.getElements();
        for (MetadataElement elem : elems) {
            final String name = elem.getName();
            boolean keep = false;
            for (String toKeep : elemsToKeep) {
                if (name.equals(toKeep)) {
                    keep = true;
                    break;
                }
            }
            if (!keep) {
                root.removeElement(elem);
                elem.dispose();
            }
        }
    }

    public void handleReaderException(final Throwable e) throws IOException {

        String message = this.toString() + ":\n";
        message = message.replace("[input", "\n[input");
        if (e.getMessage() != null)
            message += e.getMessage();
        else
            message += e.toString();

        SystemUtils.LOG.severe(message);
        throw new IOException(message, e);
    }

    public static boolean checkIfCrossMeridian(final float[] longitudeList) {

        Arrays.sort(longitudeList);
        return (longitudeList[longitudeList.length-1] - longitudeList[0] > 270.0f);
    }

    /**
     * Returns a <code>Path</code> if the given input is a <code>String</code> or <code>File</code>,
     * otherwise it returns null;
     *
     * @param input an input object of unknown type
     * @return a <code>Path</code> or <code>null</code> it the input can not be resolved to a <code>Path</code>.
     */
    public static Path getPathFromInput(final Object input) throws IOException {
        Path path = ReaderUtils.getPathFromInput(input);
        if(path == null) {
            throw new IOException("Unable to get Path from " + input);
        }
        return path;
    }
}
