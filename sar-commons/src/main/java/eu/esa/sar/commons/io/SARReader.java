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
import eu.esa.sar.commons.Sentinel1Utils;
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.dataio.ProductSubsetBuilder;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.datamodel.quicklooks.Quicklook;
import org.esa.snap.core.dataop.barithm.BandArithmetic;
import org.esa.snap.core.subset.AbstractSubsetRegion;
import org.esa.snap.core.subset.GeometrySubsetRegion;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.esa.snap.core.subset.SubsetRegionInfo;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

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
     * metadata. A reader that delegates to another SARReader must not hand it {@link #getSubsetDef()}'s region: the
     * outer reader cuts the full product, once.
     */
    @Override
    public Product readProductNodes(final Object input, final ProductSubsetDef subsetDef) throws IOException {
        if (subsetDef == null || !selectsPartOfProduct(subsetDef)) {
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
                if (cut.getRegionMap() != null) {
                    final Band reference = setSceneGeoCodingFromBands(full, result);
                    scaleToSceneBands(full, result, reference);
                    updateNearRange(full, result, cut.getRegion(), isNearRangeOnLeft(full));
                    describeSceneRaster(full, result, cut, reference);
                    replaceSceneGrids(full, result, cut, reference);
                }
            }
            if (subSampled) {
                final ProductSubsetDef step = new ProductSubsetDef();
                step.setSubSampling(subsetDef.getSubSamplingX(), subsetDef.getSubSamplingY());
                final Product beforeStep = result;
                result = ProductSubsetBuilder.createProductSubset(result, true, step, full.getName(), full.getDescription());
                updateSubSampledMetadata(beforeStep, result, subsetDef.getSubSamplingX(), subsetDef.getSubSamplingY(),
                        isNearRangeOnLeft(full));
            }
            keepUnsetMetadata(full, result);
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
     * The near range is on the left when the incidence angle grows to the right, or when there is no incidence grid.
     */
    public static boolean isNearRangeOnLeftOf(final Product product) {
        return isNearRangeOnLeft(product);
    }

    /**
     * snap-engine's ProductSubsetBuilder updates the abstracted metadata for a region but not for sub-sampling: the
     * line time interval, pixel spacings and last line time keep their full-resolution values, and with near range on
     * the right the slant range to the first pixel is not moved to the sub-sampled near-range column.
     */
    public static void updateSubSampledMetadata(final Product source, final Product target, final int stepX,
                                                final int stepY) {
        updateSubSampledMetadata(source, target, stepX, stepY, isNearRangeOnLeft(source));
    }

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
        if (stepY > 1 && isKnown(first) && isKnown(srcFirst) && isKnown(srcLast) && source.getSceneRasterHeight() > 1) {
            // from the times and not the line interval, which may be unset or negative: time may run backwards down
            // the image (RADARSAT-1 "DECREASE": first_line_time is the latest line)
            final double lastMjd = first.getMJD() + (srcLast.getMJD() - srcFirst.getMJD())
                    * (target.getSceneRasterHeight() - 1) * stepY / (source.getSceneRasterHeight() - 1);
            AbstractMetadata.setAttribute(trgAbs, AbstractMetadata.last_line_time, new ProductData.UTC(lastMjd));
        }

        if (stepX > 1 && !nearRangeOnLeft && srcAbs.getAttributeInt(AbstractMetadata.srgr_flag, 0) == 0
                && trgAbs.containsAttribute(AbstractMetadata.slant_range_to_first_pixel)) {
            // near range = the target's last column = source column (w - 1) * step, short of the source's last one
            final int skipped = source.getSceneRasterWidth() - 1 - (target.getSceneRasterWidth() - 1) * stepX;
            final double srcNear = srcAbs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel);
            final double spacing = srcAbs.getAttributeDouble(AbstractMetadata.range_spacing, 0);
            if (isKnown(srcNear) && isKnown(spacing)) {
                AbstractMetadata.setAttribute(trgAbs, AbstractMetadata.slant_range_to_first_pixel,
                        srcNear + skipped * spacing);
            }
        }
    }

    /**
     * snap-engine moves the near range and the line times to the region whether what it needs is set or not: 30
     * columns of an unset spacing put the near range 3000 km off. The near range needs the spacing; the line times
     * need each other only, not the line interval.
     */
    private static void keepUnsetMetadata(final Product full, final Product subset) {
        final MetadataElement srcAbs = full.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final MetadataElement trgAbs = subset.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        if (srcAbs == null || trgAbs == null) {
            return;
        }
        final String near = AbstractMetadata.slant_range_to_first_pixel;
        if (srcAbs.containsAttribute(near) && trgAbs.containsAttribute(near) && !(isKnown(srcAbs.getAttributeDouble(near))
                && isKnown(srcAbs.getAttributeDouble(AbstractMetadata.range_spacing, 0)))) {
            AbstractMetadata.setAttribute(trgAbs, near, srcAbs.getAttributeDouble(near));
        }
        // (of a one-line image it divides by 0 lines)
        final boolean timed = full.getSceneRasterHeight() > 1 && isKnown(srcAbs.getAttributeUTC(AbstractMetadata.first_line_time, null))
                && isKnown(srcAbs.getAttributeUTC(AbstractMetadata.last_line_time, null));
        for (String name : new String[]{AbstractMetadata.first_line_time, AbstractMetadata.last_line_time}) {
            final ProductData.UTC time = srcAbs.getAttributeUTC(name, null);
            if (time != null && trgAbs.containsAttribute(name) && !timed) {
                AbstractMetadata.setAttribute(trgAbs, name, time);
            }
        }
    }

    /** False for the abstracted metadata's "not set" value: scaled by the step it looked like a real one. */
    private static boolean isKnown(final double value) {
        return value != AbstractMetadata.NO_METADATA;
    }

    private static boolean isKnown(final ProductData.UTC time) {
        return time != null && !time.equalElems(AbstractMetadata.NO_METADATA_UTC);
    }

    private static void scale(final MetadataElement trg, final MetadataElement src, final String name, final int step) {
        if (step > 1 && trg.containsAttribute(name) && src.containsAttribute(name)
                && isKnown(src.getAttributeDouble(name))) {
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
        final SceneSubsetDef cut = new SceneSubsetDef();
        cut.setSubsetPolygon(def.getSubsetPolygon());
        cut.setRegionMap(def.getRegionMap());
        if (def.getNodeNames() != null) {
            cut.setNodeNames(def.getNodeNames());
            addReferencedRasters(cut, full);
        }
        cut.setIgnoreMetadata(def.isIgnoreMetadata());
        final AbstractSubsetRegion region = def.getSubsetRegion();
        if (region != null && def.getRegionMap() == null && full.isMultiSize()) {
            setRegionPerRaster(cut, region, full);
        } else if (region != null) {
            cut.setSubsetRegion(new PixelSubsetRegion(pixelRegion(region, full), 0));
        } else if (def.getRegionMap() == null && def.getSubsetPolygon() == null && full.isMultiSize()
                && selectsLayersOfAnotherSize(cut, full)) {
            setWholeRasters(cut, full);
        }
        return cut;
    }

    /**
     * True when bands are selected and none of them is on the scene's grid, but the tallest covers the scene with
     * pixels of another size: it is the scene then, as it is for a region. A swath covers a part of the scene only and
     * leaves it as it is.
     */
    private static boolean selectsLayersOfAnotherSize(final ProductSubsetDef cut, final Product full) {
        Band tallest = null;
        for (Band band : full.getBands()) {
            if (cut.getNodeNames() == null || !cut.isNodeAccepted(band.getName())) {
                continue;
            }
            if (isOnScene(band, full)) {
                return false;
            }
            if (tallest == null || band.getRasterHeight() > tallest.getRasterHeight()) {
                tallest = band;
            }
        }
        return tallest != null && tallest.getGeoCoding() != null && full.getSceneGeoCoding() != null
                && tallest.getGeoCoding() != full.getSceneGeoCoding()
                && !Double.isNaN(scenePixelsPerPixel(tallest, full, true))
                && !Double.isNaN(scenePixelsPerPixel(tallest, full, false));
    }

    /** A region per raster that is all of it: placed through the geocodings it would lose pixels at the edges. */
    private static void setWholeRasters(final SceneSubsetDef cut, final Product full) {
        final HashMap<String, SubsetRegionInfo> regions = new HashMap<>();
        final Map<GeoCoding, Rectangle> own = new IdentityHashMap<>();
        for (Band band : full.getBands()) {
            final Rectangle all = new Rectangle(band.getRasterSize());
            regions.put(band.getName(), new SubsetRegionInfo(all, null));
            if (cut.isNodeAccepted(band.getName()) && (cut.sceneSize == null || all.height > cut.sceneSize.height)) {
                cut.sceneSize = all.getSize();
            }
            if (band.getGeoCoding() != null && !isOnScene(band, full)) {
                own.put(band.getGeoCoding(), all);
            }
        }
        final Rectangle scene = new Rectangle(full.getSceneRasterSize());
        for (TiePointGrid grid : full.getTiePointGrids()) {
            final Rectangle layer = own.get(grid.getGeoCoding());
            regions.put(grid.getName(), new SubsetRegionInfo(layer == null ? scene : layer, null));
        }
        cut.setSubsetRegion(new PixelSubsetRegion(scene, 0));
        cut.setRegionMap(regions);
    }

    /**
     * With a region per raster SNAP takes the tallest one for the scene, tie-point grids included, and cuts it at the
     * full scene's size. A layer finer than the scene (NISAR's unwrapped-phase product has 20 m layers beside its 80 m
     * ones) then became the scene under the metadata of the coarser one, or, alone, lost what exceeded that size; a
     * coarser layer alone lost the scene to the incidence grid.
     */
    private static final class SceneSubsetDef extends ProductSubsetDef {
        private Dimension sceneSize;

        @Override
        public Dimension getSceneRasterSize(final int maxWidth, final int maxHeight, final String bandName) {
            return bandName == null && sceneSize != null ? new Dimension(sceneSize)
                    : super.getSceneRasterSize(maxWidth, maxHeight, bandName);
        }
    }

    /** Selecting a virtual band alone (Intensity) dropped the bands its expression reads (i, q). */
    private static void addReferencedRasters(final ProductSubsetDef cut, final Product full) throws IOException {
        final java.util.Deque<String> pending = new java.util.ArrayDeque<>(Arrays.asList(cut.getNodeNames()));
        while (!pending.isEmpty()) {
            final Band band = full.getBand(pending.pop());
            if (band instanceof VirtualBand) {
                try {
                    for (RasterDataNode ref : BandArithmetic.getRefRasters(((VirtualBand) band).getExpression(), full)) {
                        if (!cut.isNodeAccepted(ref.getName())) {
                            cut.addNodeName(ref.getName());
                            pending.push(ref.getName());
                        }
                    }
                } catch (org.esa.snap.core.jexp.ParseException e) {
                    throw new IOException("Unable to subset band " + band.getName() + ": " + e.getMessage(), e);
                }
            }
        }
    }

    /**
     * The part of the full scene a region covers. A geometry region is turned into pixels here because
     * ProductSubsetDef.getRegion(), which ProductSubsetBuilder cuts with, knows pixel regions only: it came back as the
     * whole scene. A pixel region is cut at the scene edge: beyond it the subset was filled with zeros.
     */
    static Rectangle pixelRegion(final AbstractSubsetRegion region, final Product full) throws IOException {
        final Rectangle scene = new Rectangle(full.getSceneRasterWidth(), full.getSceneRasterHeight());
        final Rectangle pixels;
        if (region instanceof PixelSubsetRegion) {
            pixels = ((PixelSubsetRegion) region).getPixelRegion();
        } else {
            try {
                pixels = region.computeProductPixelRegion(full.getSceneGeoCoding(), scene.width, scene.height,
                        false); // border pixels included
            } catch (RuntimeException e) {
                throw new IOException("Unable to subset " + full.getName() + " by geometry: " + e.getMessage(), e);
            }
        }
        final Rectangle inside = pixels == null ? new Rectangle() : pixels.intersection(scene);
        if (inside.isEmpty()) {
            throw noOverlap(region, full);
        }
        return inside;
    }

    private static IOException noOverlap(final AbstractSubsetRegion region, final Product full) {
        return new IOException(region instanceof PixelSubsetRegion
                ? "The subset region " + ((PixelSubsetRegion) region).getPixelRegion() + " lies outside " + full.getName()
                : "The subset geometry does not intersect " + full.getName());
    }

    /**
     * Bands of different sizes (Sentinel-1 TOPS swaths, OCN components) each have a pixel grid of their own: one scene
     * rectangle cut another place out of every swath. The region is placed on each raster through that raster's
     * geocoding, and rasters it does not touch are left out. A pixel region counts scene pixels, as everywhere in SNAP
     * (PixelSubsetRegion.computeBandPixelRegion), and goes through the scene geocoding.
     */
    private static void setRegionPerRaster(final SceneSubsetDef cut, final AbstractSubsetRegion region,
                                           final Product full) throws IOException {
        final GeoCoding sceneGeoCoding = full.getSceneGeoCoding();
        final Rectangle scenePixels = region instanceof PixelSubsetRegion ? pixelRegion(region, full) : null;
        AbstractSubsetRegion geometry = region;
        if (scenePixels != null) {
            // two pixels at least each way: the outline of a single one has no area
            final Rectangle outline = new Rectangle(
                    Math.max(0, Math.min(scenePixels.x, full.getSceneRasterWidth() - 2)),
                    Math.max(0, Math.min(scenePixels.y, full.getSceneRasterHeight() - 2)),
                    Math.max(2, scenePixels.width), Math.max(2, scenePixels.height));
            geometry = sceneGeoCoding == null ? null : new GeometrySubsetRegion(
                    org.esa.snap.core.util.GeoUtils.computeGeometryUsingPixelRegion(sceneGeoCoding, outline), 0);
        }

        Rectangle sceneRegion = scenePixels;
        if (sceneRegion == null && sceneGeoCoding != null) {
            final int w = full.getSceneRasterWidth(), h = full.getSceneRasterHeight();
            sceneRegion = geometry.computeProductPixelRegion(sceneGeoCoding, w, h, false).intersection(new Rectangle(w, h));
        }

        final HashMap<String, SubsetRegionInfo> regions = new HashMap<>();
        boolean sceneBand = false;
        Dimension tallest = null; // of the selected bands: the scene when none is on the scene's grid
        final List<String> accepted = new ArrayList<>();
        final Map<String, Rectangle> gridRegions = new HashMap<>(); // tie-point grid name prefix of a swath -> region
        for (Band band : full.getBands()) {
            final Rectangle pixels = rasterRegion(band, sceneRegion, geometry, full);
            final GeoCoding geoCoding = band.getGeoCoding();
            if (geoCoding instanceof TiePointGeoCoding && geoCoding != sceneGeoCoding) {
                gridRegions.put(gridPrefix(((TiePointGeoCoding) geoCoding).getLatGrid().getName()), pixels);
            }
            if (!pixels.isEmpty()) {
                regions.put(band.getName(), new SubsetRegionInfo(pixels, cut.getSubsetPolygon() == null ? null
                        : org.esa.snap.core.util.GeoUtils.projectPolygonToGeocoding(cut.getSubsetPolygon(),
                        sceneGeoCoding, geoCoding)));
                if (cut.isNodeAccepted(band.getName())) {
                    accepted.add(band.getName());
                    sceneBand |= isOnScene(band, full);
                    if (tallest == null || pixels.height > tallest.height) {
                        tallest = pixels.getSize();
                    }
                }
            }
        }
        if (accepted.isEmpty()) {
            if (cut.getNodeNames() != null && Arrays.stream(cut.getNodeNames()).noneMatch(full::containsBand)) {
                throw new IOException("None of the selected bands " + Arrays.toString(cut.getNodeNames()) + " is in "
                        + full.getName());
            }
            throw noOverlap(region, full);
        }
        for (TiePointGrid grid : full.getTiePointGrids()) {
            // a swath's grids are sampled at that swath's pixels, although SNAP gives them the scene's size
            final Rectangle swath = gridRegions.get(gridPrefix(grid.getName()));
            final Rectangle pixels = swath != null ? swath : rasterRegion(grid, sceneRegion, geometry, full);
            if (!pixels.isEmpty()) {
                regions.put(grid.getName(), new SubsetRegionInfo(pixels, null));
                if (cut.isNodeAccepted(grid.getName())) {
                    accepted.add(grid.getName());
                }
            }
        }
        // ProductSubsetBuilder cuts with the map, but moves the line times, near range and offsets by the scene region only
        if (sceneRegion != null && !sceneRegion.isEmpty()) {
            cut.setSubsetRegion(new PixelSubsetRegion(sceneRegion, 0));
        }
        cut.sceneSize = sceneBand && sceneRegion != null ? sceneRegion.getSize() : tallest;
        cut.setRegionMap(regions);
        cut.setNodeNames(accepted.toArray(new String[0]));
    }

    /**
     * With a region per raster, ProductSubsetBuilder takes the scene geocoding from the last raster of the scene's
     * size. SNAP gives every tie-point grid that size, so it was another swath's. It belongs to the bands that had the
     * scene's before, or else to a band of the scene's size; the corner coordinates follow from it.
     *
     * @return the band the scene's grid comes from, or null
     */
    private static Band setSceneGeoCodingFromBands(final Product full, final Product subset) throws IOException {
        Band reference = null;
        for (Band band : subset.getBands()) {
            if (band.getGeoCoding() == null || !band.getRasterSize().equals(subset.getSceneRasterSize())) {
                continue;
            }
            final Band source = full.getBand(band.getName());
            final boolean onScene = source != null && source.getGeoCoding() == full.getSceneGeoCoding();
            if (reference == null || onScene) {
                reference = band;
            }
            if (onScene) {
                break;
            }
        }
        if (reference == null) {
            return null;
        }
        final GeoCoding geoCoding = reference.getGeoCoding();
        subset.setSceneGeoCoding(geoCoding);
        setCorners(full, subset, geoCoding);
        return reference;
    }

    /** The corner coordinates of the subset's scene, by its geocoding. */
    private static void setCorners(final Product full, final Product subset, final GeoCoding geoCoding) {
        final MetadataElement abs = subset.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        if (abs == null || geoCoding == null) {
            return;
        }
        final double left = 0.5, right = subset.getSceneRasterWidth() - 0.5, bottom = subset.getSceneRasterHeight() - 0.5;
        final boolean nearOnLeft = isNearRangeOnLeft(full);
        final double near = nearOnLeft ? left : right, far = nearOnLeft ? right : left;
        setCorner(abs, geoCoding, near, 0.5, AbstractMetadata.first_near_lat, AbstractMetadata.first_near_long);
        setCorner(abs, geoCoding, far, 0.5, AbstractMetadata.first_far_lat, AbstractMetadata.first_far_long);
        setCorner(abs, geoCoding, near, bottom, AbstractMetadata.last_near_lat, AbstractMetadata.last_near_long);
        setCorner(abs, geoCoding, far, bottom, AbstractMetadata.last_far_lat, AbstractMetadata.last_far_long);
    }

    /**
     * An operator that keeps whole bands (BandSelect) gives its target the grid of the selected bands for the scene
     * when all of them are on one grid other than the source scene's: NISAR frequency B alone, one Sentinel-1 swath.
     * This describes that scene as a subset read with the same bands would: the corner coordinates, the spacings and
     * line interval, a swath's offsets, line times and near range, the scene's tie-point grids, and the line and
     * sample counts. The target's scene geocoding must already be the reference band's.
     *
     * @param full      the product the bands were selected from
     * @param target    the product of the selected bands
     * @param reference one of the selected bands, in either product
     */
    public static void describeBandGridAsScene(final Product full, final Product target, final Band reference) {
        final Band targetReference = target.getBand(reference.getName());
        if (targetReference == null || full.getBand(reference.getName()) == null) {
            throw new IllegalArgumentException("Band " + reference.getName() + " is not in both products");
        }
        final SceneSubsetDef cut = new SceneSubsetDef();
        setWholeRasters(cut, full);
        setCorners(full, target, target.getSceneGeoCoding());
        scaleToSceneBands(full, target, targetReference);
        describeSceneRaster(full, target, cut, targetReference);
        replaceSceneGrids(full, target, cut, targetReference);
        final MetadataElement abs = target.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        if (abs != null) {
            AbstractMetadata.setAttribute(abs, AbstractMetadata.num_samples_per_line, target.getSceneRasterWidth());
            AbstractMetadata.setAttribute(abs, AbstractMetadata.num_output_lines, target.getSceneRasterHeight());
        }
    }

    /**
     * When none of the selected bands is on the scene's grid, the grid of one of them became the scene's (NISAR
     * frequency B alone, of 25 m pixels beside frequency A's 6 m): the spacings and line interval follow, by the
     * scene pixels one of the layer's spans. Only for a layer of the scene's extent: a Sentinel-1 swath has the
     * scene's spacings already, and the scene's few tie points over three swaths misjudge it by up to 13 %.
     */
    private static void scaleToSceneBands(final Product full, final Product subset, final Band reference) {
        final MetadataElement abs = subset.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final Band source = reference == null ? null : full.getBand(reference.getName());
        final GeoCoding sceneGeoCoding = full.getSceneGeoCoding();
        if (abs == null || source == null || sceneGeoCoding == null || isOnScene(source, full)) {
            return;
        }
        final double x = scenePixelsPerPixel(source, full, true), y = scenePixelsPerPixel(source, full, false);
        if (Double.isNaN(x) || Double.isNaN(y)) {
            return;
        }
        scale(abs, AbstractMetadata.range_spacing, x);
        scale(abs, AbstractMetadata.azimuth_spacing, y);
        scale(abs, AbstractMetadata.line_time_interval, y);
    }

    /**
     * Scene pixels per pixel of a layer along x or y, measured from 5 to 95 % of the layer; NaN when the layer does not
     * cover the scene, that is when these two points are not at 5 and 95 % of the scene too, to 5 %.
     */
    private static double scenePixelsPerPixel(final Band layer, final Product full, final boolean alongX) {
        return toScene(layer, full, alongX)[0];
    }

    /** {scale, origin}: a layer's position p along x or y is the scene's scale * p + origin; NaN as above. */
    private static double[] toScene(final Band layer, final Product full, final boolean alongX) {
        final double[] at = new double[2];
        for (int i = 0; i < 2; i++) {
            final double f = i == 0 ? 0.05 : 0.95;
            final PixelPos pos = new PixelPos((alongX ? f : 0.5) * layer.getRasterWidth(),
                    (alongX ? 0.5 : f) * layer.getRasterHeight());
            final PixelPos scene = full.getSceneGeoCoding().getPixelPos(layer.getGeoCoding().getGeoPos(pos, null), null);
            at[i] = scene == null || !scene.isValid() ? Double.NaN : alongX ? scene.x : scene.y;
            if (!(Math.abs(at[i] / (alongX ? full.getSceneRasterWidth() : full.getSceneRasterHeight()) - f) < 0.05)) {
                return new double[]{Double.NaN, Double.NaN};
            }
        }
        final int size = alongX ? layer.getRasterWidth() : layer.getRasterHeight();
        final double scale = (at[1] - at[0]) / (0.9 * size);
        return new double[]{scale, at[0] - 0.05 * size * scale};
    }

    /**
     * With near range on the right snap-engine counts the columns up to it by the width of the subset's scene, which is
     * not in the full scene's pixels when another layer became the scene.
     */
    private static void updateNearRange(final Product full, final Product subset, final Rectangle region,
                                        final boolean nearRangeOnLeft) {
        final MetadataElement srcAbs = full.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final MetadataElement trgAbs = subset.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final String near = AbstractMetadata.slant_range_to_first_pixel;
        if (nearRangeOnLeft || region == null || srcAbs == null || trgAbs == null || !trgAbs.containsAttribute(near)
                || region.width == subset.getSceneRasterWidth()
                || srcAbs.getAttributeInt(AbstractMetadata.srgr_flag, 0) != 0) {
            return;
        }
        final double srcNear = srcAbs.getAttributeDouble(near);
        final double spacing = srcAbs.getAttributeDouble(AbstractMetadata.range_spacing, 0);
        if (isKnown(srcNear) && isKnown(spacing)) {
            AbstractMetadata.setAttribute(trgAbs, near,
                    srcNear + (full.getSceneRasterWidth() - region.x - region.width) * spacing);
        }
    }

    /**
     * The subset offset, line times and near range describe the raster that is the scene. SNAP derives them from the
     * region in scene pixels; a Sentinel-1 swath has its own first line, near range and calibration vectors, counted
     * in its own pixels. When several swaths are left each keeps its own offset in its band metadata, relative to the
     * scene's so that a later subset, which moves the scene's only, moves it too.
     */
    private static void describeSceneRaster(final Product full, final Product subset, final ProductSubsetDef cut,
                                            final Band reference) {
        final MetadataElement srcAbs = full.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final MetadataElement abs = subset.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        if (srcAbs == null || abs == null || reference == null) {
            return;
        }
        final Band source = full.getBand(reference.getName());
        final Rectangle region = extent(cut, reference.getName());
        if (region != null && !isOnScene(source, full) && abs.containsAttribute(AbstractMetadata.subset_offset_x)
                && abs.containsAttribute(AbstractMetadata.subset_offset_y)) {
            AbstractMetadata.setAttribute(abs, AbstractMetadata.subset_offset_x,
                    srcAbs.getAttributeInt(AbstractMetadata.subset_offset_x, 0) + region.x);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.subset_offset_y,
                    srcAbs.getAttributeInt(AbstractMetadata.subset_offset_y, 0) + region.y);
            final MetadataElement swath = swathMetadata(srcAbs, source);
            if (swath != null) {
                setSwathTimesAndRange(full, srcAbs, abs, swath, source, region);
            }
        }
        final int sceneX = abs.getAttributeInt(AbstractMetadata.subset_offset_x, 0)
                - srcAbs.getAttributeInt(AbstractMetadata.subset_offset_x, 0);
        final int sceneY = abs.getAttributeInt(AbstractMetadata.subset_offset_y, 0)
                - srcAbs.getAttributeInt(AbstractMetadata.subset_offset_y, 0);
        for (Band band : subset.getBands()) {
            final Rectangle own = extent(cut, band.getName());
            final Band fullBand = full.getBand(band.getName());
            final String prefix = fullBand == null || own == null ? null : swathPrefix(fullBand);
            if (prefix == null || own.x == sceneX && own.y == sceneY) {
                continue;
            }
            for (MetadataElement elem : abs.getElements()) {
                if (elem.getName().startsWith(AbstractMetadata.BAND_PREFIX + prefix)) {
                    elem.setAttributeInt(Sentinel1Utils.SWATH_OFFSET_X, own.x - sceneX);
                    elem.setAttributeInt(Sentinel1Utils.SWATH_OFFSET_Y, own.y - sceneY);
                }
            }
        }
    }

    private static Rectangle extent(final ProductSubsetDef cut, final String name) {
        final SubsetRegionInfo info = cut.getRegionMap().get(name);
        return info == null ? null : info.getSubsetExtent();
    }

    private static void setSwathTimesAndRange(final Product full, final MetadataElement srcAbs, final MetadataElement abs,
                                              final MetadataElement swath, final Band source, final Rectangle region) {
        final ProductData.UTC first = swath.getAttributeUTC(AbstractMetadata.first_line_time, null);
        final double interval = swath.getAttributeDouble(AbstractMetadata.line_time_interval, AbstractMetadata.NO_METADATA);
        final double[] burstTimes = isKnown(interval) ? burstTimes(full, swath, region, interval) : null;
        if (burstTimes != null) {
            AbstractMetadata.setAttribute(abs, AbstractMetadata.first_line_time, new ProductData.UTC(burstTimes[0]));
            AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, new ProductData.UTC(burstTimes[1]));
        } else if (isKnown(first) && isKnown(interval)) {
            final double firstMjd = first.getMJD() + region.y * interval / Constants.secondsInDay;
            AbstractMetadata.setAttribute(abs, AbstractMetadata.first_line_time, new ProductData.UTC(firstMjd));
            AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time,
                    new ProductData.UTC(firstMjd + (region.height - 1) * interval / Constants.secondsInDay));
        }
        final String near = AbstractMetadata.slant_range_to_first_pixel;
        final double swathNear = swath.getAttributeDouble(near, AbstractMetadata.NO_METADATA);
        final double spacing = srcAbs.getAttributeDouble(AbstractMetadata.range_spacing, AbstractMetadata.NO_METADATA);
        if (abs.containsAttribute(near) && isKnown(swathNear) && isKnown(spacing)) {
            final int columns = isNearRangeOnLeft(full) ? region.x : source.getRasterWidth() - region.x - region.width;
            AbstractMetadata.setAttribute(abs, near, swathNear + columns * spacing);
        }
    }

    /**
     * The bursts of a TOPS swath overlap in time: a burst starts before the last line of the one above it, so a line's
     * time counts from its own burst's first line.
     *
     * @return the earliest and latest time of the region's lines (MJD), null when the swath has no bursts
     */
    private static double[] burstTimes(final Product full, final MetadataElement swath, final Rectangle region,
                                       final double interval) {
        MetadataElement timing = AbstractMetadata.getOriginalProductMetadata(full);
        for (String name : new String[]{"annotation", swath.getAttributeString(AbstractMetadata.annotation, ""), "product",
                "swathTiming"}) {
            timing = timing == null ? null : timing.getElement(name);
        }
        final MetadataElement list = timing == null ? null : timing.getElement("burstList");
        final int lines = timing == null ? 0 : Integer.parseInt(timing.getAttributeString("linesPerBurst", "0").trim());
        if (list == null || lines <= 0) {
            return null;
        }
        final MetadataElement[] bursts = list.getElements();
        final int end = region.y + region.height;
        double first = Double.MAX_VALUE, last = -Double.MAX_VALUE;
        for (int b = region.y / lines; b < bursts.length && b * lines < end; b++) {
            final double start = Sentinel1Utils.getTime(bursts[b], "azimuthTime").getMJD();
            first = Math.min(first, start + (Math.max(region.y, b * lines) - b * lines) * interval / Constants.secondsInDay);
            last = Math.max(last, start + (Math.min(end, (b + 1) * lines) - 1 - b * lines) * interval / Constants.secondsInDay);
        }
        return last < first ? null : new double[]{first, last};
    }

    /** The metadata element of a swath's band, "Band_IW2_VV" of i_IW2_VV; null for a band that is not a swath's. */
    private static MetadataElement swathMetadata(final MetadataElement abs, final Band band) {
        final String prefix = swathPrefix(band);
        if (prefix != null) {
            for (MetadataElement elem : abs.getElements()) {
                if (elem.getName().startsWith(AbstractMetadata.BAND_PREFIX + prefix)) {
                    return elem;
                }
            }
        }
        return null;
    }

    /** "IW2_" of a band geocoded by IW2_latitude, else null. */
    private static String swathPrefix(final Band band) {
        if (!(band.getGeoCoding() instanceof TiePointGeoCoding)) {
            return null;
        }
        final String lat = ((TiePointGeoCoding) band.getGeoCoding()).getLatGrid().getName();
        final String prefix = gridPrefix(lat);
        return prefix.equals(lat) ? null : prefix;
    }

    /**
     * The scene's tie-point grids (latitude, incident_angle, ...) are sampled at the full scene's pixels. When another
     * raster became the scene they become that raster's: its own grid where it has one (IW2_latitude,
     * incident_angle_S), or else the scene's at the raster's pixels.
     */
    private static void replaceSceneGrids(final Product full, final Product subset, final ProductSubsetDef cut,
                                          final Band reference) {
        final Band source = reference == null ? null : full.getBand(reference.getName());
        final GeoCoding geoCoding = source == null ? null : source.getGeoCoding();
        if (geoCoding == null || full.getSceneGeoCoding() == null || isOnScene(source, full)) {
            return;
        }
        final String lat = geoCoding instanceof TiePointGeoCoding
                ? ((TiePointGeoCoding) geoCoding).getLatGrid().getName() : "";
        final double[] x = toScene(source, full, true), y = toScene(source, full, false);
        final Rectangle region = extent(cut, source.getName());
        if (region == null) {
            return;
        }
        for (String name : SCENE_GRIDS) {
            final TiePointGrid grid = subset.getTiePointGrid(name);
            if (grid == null || lat.equals(OperatorUtils.TPG_LATITUDE)) {
                continue;
            }
            final TiePointGrid own = lat.contains(OperatorUtils.TPG_LATITUDE)
                    ? full.getTiePointGrid(lat.replace(OperatorUtils.TPG_LATITUDE, name)) : null;
            final TiePointGrid placed;
            if (own != null) {
                final TiePointGrid part = TiePointGrid.createSubset(own, cut);
                placed = new TiePointGrid(name, part.getGridWidth(), part.getGridHeight(), part.getOffsetX(),
                        part.getOffsetY(), part.getSubSamplingX(), part.getSubSamplingY(), part.getTiePoints(),
                        part.getDiscontinuity());
            } else if (!Double.isNaN(x[0]) && !Double.isNaN(y[0]) && extent(cut, name) != null) {
                final Rectangle inScene = extent(cut, name);
                placed = new TiePointGrid(name, grid.getGridWidth(), grid.getGridHeight(),
                        (grid.getOffsetX() + inScene.x - x[1]) / x[0] - region.x,
                        (grid.getOffsetY() + inScene.y - y[1]) / y[0] - region.y,
                        grid.getSubSamplingX() / x[0], grid.getSubSamplingY() / y[0], grid.getTiePoints(),
                        grid.getDiscontinuity());
            } else {
                continue;
            }
            placed.setUnit(grid.getUnit());
            placed.setDescription(grid.getDescription());
            subset.removeTiePointGrid(grid);
            subset.addTiePointGrid(placed);
        }
    }

    private static final String[] SCENE_GRIDS = {OperatorUtils.TPG_LATITUDE, OperatorUtils.TPG_LONGITUDE,
            OperatorUtils.TPG_INCIDENT_ANGLE, OperatorUtils.TPG_ELEVATION_ANGLE, OperatorUtils.TPG_SLANT_RANGE_TIME};

    /** Below 5 % it is the precision of the tie points, not another grid. */
    private static void scale(final MetadataElement abs, final String name, final double factor) {
        if (Double.isFinite(factor) && factor > 0 && Math.abs(factor - 1) > 0.05 && abs.containsAttribute(name)
                && isKnown(abs.getAttributeDouble(name))) {
            AbstractMetadata.setAttribute(abs, name, abs.getAttributeDouble(name) * factor);
        }
    }

    private static boolean isOnScene(final RasterDataNode raster, final Product full) {
        return raster.getRasterWidth() == full.getSceneRasterWidth()
                && raster.getRasterHeight() == full.getSceneRasterHeight()
                && (raster.getGeoCoding() == null || raster.getGeoCoding() == full.getSceneGeoCoding());
    }

    private static void setCorner(final MetadataElement abs, final GeoCoding geoCoding, final double x, final double y,
                                  final String latName, final String lonName) {
        if (abs.containsAttribute(latName) && abs.containsAttribute(lonName)) {
            final GeoPos pos = geoCoding.getGeoPos(new PixelPos(x, y), null);
            AbstractMetadata.setAttribute(abs, latName, pos.lat);
            AbstractMetadata.setAttribute(abs, lonName, pos.lon);
        }
    }

    /** "IW1_" of "IW1_latitude"; the name itself for a grid of the whole scene. */
    private static String gridPrefix(final String gridName) {
        for (String name : SCENE_GRIDS) {
            if (gridName.endsWith('_' + name)) {
                return gridName.substring(0, gridName.length() - name.length());
            }
        }
        return gridName;
    }

    /** The region on one raster's own pixels, empty when it lies outside or cannot be placed there. */
    private static Rectangle rasterRegion(final RasterDataNode raster, final Rectangle scenePixels,
                                          final AbstractSubsetRegion geometry, final Product full) throws IOException {
        final int w = raster.getRasterWidth(), h = raster.getRasterHeight();
        final GeoCoding geoCoding = raster.getGeoCoding();
        if (scenePixels != null && isOnScene(raster, full)) {
            return scenePixels;
        }
        if (scenePixels != null && (geometry == null || geoCoding == null || geoCoding == full.getSceneGeoCoding()
                || w < 2 || h < 2)) {
            // (a raster of another size without a geocoding of its own answers with the scene's; a single row or
            // column has no outline to intersect the region with, which failed the subset of every other band)
            // nothing to place it with but the sizes: the same fraction of the raster, as ProductSubsetBuilder does
            final double sx = (double) w / full.getSceneRasterWidth(), sy = (double) h / full.getSceneRasterHeight();
            final int x0 = (int) (scenePixels.x * sx), y0 = (int) (scenePixels.y * sy);
            return new Rectangle(x0, y0, (int) Math.ceil((scenePixels.x + scenePixels.width) * sx) - x0,
                    (int) Math.ceil((scenePixels.y + scenePixels.height) * sy) - y0).intersection(new Rectangle(w, h));
        }
        if (geoCoding == null) {
            SystemUtils.LOG.warning("Subset of " + full.getName() + ": " + raster.getName() + " (" + w + " x " + h
                    + ") has no geocoding to place the region with and is left out");
            return new Rectangle();
        }
        try {
            return geometry.computeProductPixelRegion(geoCoding, w, h, false).intersection(new Rectangle(w, h));
        } catch (RuntimeException e) {
            throw new IOException("Unable to subset " + raster.getName() + " of " + full.getName() + ": "
                    + e.getMessage(), e);
        }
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
