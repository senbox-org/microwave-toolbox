/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.validation;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.fex.gpf.oceantools.BathymetryRetrievalOp;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.common.BandMathsOp;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.datamodel.Unit;

import javax.media.jai.JAI;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs SAR-Bathymetry on a real scene and writes the depths together with a reference, for the comparison of
 * {@code docs/SAR-Bathymetry-Op-Spec.md} §7. {@code docs/validation/README.md} says how to get the data, how to start
 * it, and how to score the result with {@code compare_against_reference.py}.
 * <p>
 * The chain is: subset, calibration, elevation of the sea floor from the reference, both masks from that elevation,
 * SAR-Bathymetry. The output stays in the geometry of the image, so the reference is on the same grid and nothing has to
 * be projected.
 * <p>
 * This is not a unit test, because it needs a downloaded scene.
 */
public final class BathymetryValidationHarness {

    private static final String REFERENCE_BAND = "reference_elevation";

    private static final long TILE_CACHE_BYTES = 2L << 30;

    private static final double COAST_DEPTH = 2.0;   // meters; the shallowest water in the coastal mask
    private static final double DEEP_WATER = 300.0;  // meters; half of the longest wavelength in the scenes of §7

    private BathymetryValidationHarness() {
    }

    public static void main(final String[] args) throws Exception {
        if (args.length < 3 || args.length > 4) {
            System.err.println("Usage: BathymetryValidationHarness <scene> <referenceElevation.tif> <output.tif> [x,y,width,height]");
            System.err.println("  referenceElevation.tif: elevation of the sea floor in meters, negative below the sea, in WGS84 degrees");
            System.err.println("  x,y,width,height: part of the scene to use, pixels");
            System.exit(1);
            return;
        }
        // Outside SNAP, the images are computed by a single thread, and the cache is so small that the overlapping tiles
        // calibrate the same pixels many times.
        JAI.getDefaultInstance().getTileScheduler().setParallelism(Runtime.getRuntime().availableProcessors());
        JAI.getDefaultInstance().getTileCache().setMemoryCapacity(TILE_CACHE_BYTES);
        GPF.getDefaultInstance().getOperatorSpiRegistry().loadOperatorSpis();

        final File referenceFile = new File(args[1]);
        if (!referenceFile.isFile()) {
            throw new IllegalArgumentException("Could not find the reference: " + referenceFile);
        }
        final Product scene = ProductIO.readProduct(args[0]);
        if (scene == null) {
            throw new IllegalArgumentException("Could not read product: " + args[0]);
        }
        final Product calibrated = calibrate(args.length > 3 ? subset(scene, args[3]) : scene);
        final Product elevation = addElevation(calibrated, referenceFile);
        final Product masks = createMasks(elevation);
        for (final Band mask : masks.getBands()) {
            ProductUtils.copyBand(mask.getName(), masks, elevation, true);
        }

        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("coastalMaskBandName", "coastal_mask");
        parameters.put("deepWaterRegionBandName", "deep_water");
        final BathymetryRetrievalOp op = new BathymetryRetrievalOp();
        op.setSourceProduct(elevation);
        parameters.forEach(op::setParameter);
        final Product result = op.getTargetProduct();
        ProductUtils.copyBand(REFERENCE_BAND, elevation, result, true);

        // not ProductIO: it writes the metadata before the wave period is known
        GPF.writeProduct(result, new File(args[2]), "GeoTIFF", false, ProgressMonitor.NULL);
        for (final MetadataAttribute attribute : result.getMetadataRoot().getAttributes()) {
            System.out.println(attribute.getName() + " = " + attribute.getData().getElemString());
        }
        for (int i = 0; i < result.getNumBands(); i++) {
            System.out.println("Band " + (i + 1) + " of " + args[2] + ": " + result.getBandAt(i).getName());
        }
    }

    private static Product subset(final Product source, final String region) {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("region", region);
        parameters.put("copyMetadata", true);
        return GPF.createProduct("Subset", parameters, source);
    }

    /** Only the bands of the radar image: the calibration needs a unit, which other bands may not have. */
    private static Product calibrate(final Product source) {
        final List<String> bandNames = new ArrayList<>();
        for (final Band band : source.getBands()) {
            if (Unit.AMPLITUDE.equals(band.getUnit()) || Unit.INTENSITY.equals(band.getUnit())) {
                bandNames.add(band.getName());
            }
        }
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("sourceBandNames", bandNames.toArray(new String[0]));
        parameters.put("outputSigmaBand", true);
        return GPF.createProduct("Calibration", parameters, source);
    }

    private static Product addElevation(final Product source, final File referenceFile) {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("demName", "External DEM");
        parameters.put("externalDEMFile", referenceFile);
        parameters.put("externalDEMNoDataValue", -99999.0);
        parameters.put("externalDEMApplyEGM", false); // depths count from the sea, not from the ellipsoid
        parameters.put("demResamplingMethod", "BILINEAR_INTERPOLATION");
        parameters.put("elevationBandName", REFERENCE_BAND);
        return GPF.createProduct("AddElevation", parameters, source);
    }

    private static Product createMasks(final Product source) {
        final BandMathsOp op = new BandMathsOp();
        op.setSourceProduct(source);
        op.setTargetBandDescriptors(mask("coastal_mask", COAST_DEPTH), mask("deep_water", DEEP_WATER));
        return op.getTargetProduct();
    }

    private static BandMathsOp.BandDescriptor mask(final String name, final double depth) {
        final BandMathsOp.BandDescriptor descriptor = new BandMathsOp.BandDescriptor();
        descriptor.name = name;
        descriptor.type = "int8";
        // -99999 is outside the reference
        descriptor.expression = REFERENCE_BAND + " < " + -depth + " && " + REFERENCE_BAND + " > -20000 ? 1 : 0";
        return descriptor;
    }
}
