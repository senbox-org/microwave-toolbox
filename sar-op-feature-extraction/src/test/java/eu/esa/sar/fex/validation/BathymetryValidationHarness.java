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

import eu.esa.sar.fex.gpf.oceantools.BathymetryRetrievalOp;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.common.BandMathsOp;
import org.esa.snap.raster.gpf.masks.CreateLandMaskOp;

import java.util.HashMap;
import java.util.Map;

/**
 * Standalone driver for {@code docs/SAR-Bathymetry-Op-Spec.md} §7 test-plan items 5/6 (the
 * real-site and Copernicus Marine reference comparisons), which need a real downloaded Sentinel-1
 * scene and are explicitly NOT run by {@code TestBathymetryRetrievalOp}. This class runs the full
 * Calibration -&gt; Land-Sea-Mask -&gt; coastal_mask -&gt; SAR-Bathymetry chain against a real scene
 * and writes the result as GeoTIFF, for {@code docs/validation/compare_against_reference.py} to
 * score against an external reference (a nautical chart raster or the Copernicus Marine coastal
 * bathymetry product).
 * <p>
 * NOT a JUnit test - there is no {@code @Test} method here, so {@code mvn test} never runs this,
 * and it is intentionally kept out of {@code src/main} since it is a one-off validation tool, not
 * shipped functionality. See {@code docs/validation/README.md} for full setup instructions
 * (where to get a scene and a reference product) and exactly how to invoke this class's
 * {@code main} method via Maven's classpath.
 * <p>
 * <b>Caveat, read before trusting a quantitative result from this tool:</b> the automatic
 * coastal-mask derivation below (used only when no {@code coastalMaskBandName} is supplied) has
 * not been run against a real scene in this repository - it was written and reasoned through
 * against {@code CreateLandMaskOp}'s source, not verified end-to-end against real SRTM-backed DEM
 * access or a real calibrated product's no-data configuration. Visually inspect the emitted
 * {@code coastal_mask} band (e.g. in SNAP Desktop, overlaid on a basemap) before trusting any
 * downstream bathymetry comparison - if it looks wrong, supply a hand-made coastal mask band via
 * the third CLI argument instead of relying on auto-derivation.
 */
public final class BathymetryValidationHarness {

    private BathymetryValidationHarness() {
    }

    public static void main(final String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: BathymetryValidationHarness <sourceScene> <outputGeoTiff> "
                    + "[coastalMaskBandName] [sourceBandName]");
            System.err.println("  If coastalMaskBandName is omitted, a Land-Sea-Mask-derived water mask is "
                    + "generated automatically (requires SRTM DEM auto-download access) - see the caveat in "
                    + "this class's javadoc before trusting it.");
            System.exit(1);
            return;
        }
        final String sourcePath = args[0];
        final String outputPath = args[1];
        final String suppliedMaskBand = args.length > 2 ? args[2] : null;
        final String sourceBandName = args.length > 3 ? args[3] : "";

        System.out.println("Reading " + sourcePath + " ...");
        Product product = ProductIO.readProduct(sourcePath);
        if (product == null) {
            throw new IllegalArgumentException("Could not read product: " + sourcePath);
        }

        System.out.println("Calibrating...");
        product = calibrate(product);

        String coastalMaskBandName = suppliedMaskBand;
        if (coastalMaskBandName == null) {
            System.out.println("No coastal mask supplied - deriving a water mask via Land-Sea-Mask (SRTM)...");
            product = addWaterMask(product);
            coastalMaskBandName = "coastal_mask";
        }

        System.out.println("Running SAR-Bathymetry (coastalMaskBandName=" + coastalMaskBandName + ")...");
        product = retrieveBathymetry(product, coastalMaskBandName, sourceBandName);

        System.out.println("Writing " + outputPath + " ...");
        ProductIO.writeProduct(product, outputPath, "GeoTIFF");
        System.out.println("Done. bathymetry/bathymetry_quality bands written to " + outputPath);
    }

    /**
     * Dispatched via {@code GPF.createProduct} rather than a direct {@code CalibrationOp} import -
     * {@code sar-op-feature-extraction} has no compile-time dependency on {@code sar-op-calibration},
     * and this tool deliberately doesn't add one just for itself. At runtime, the Calibration
     * operator's SPI must be on the classpath (include {@code sar-op-calibration}'s classes - see
     * {@code docs/validation/README.md}).
     */
    private static Product calibrate(final Product source) {
        final Map<String, Object> params = new HashMap<>();
        params.put("outputSigmaBand", true);
        params.put("outputImageScaleInDb", false); // BathymetryRetrievalOp wants linear intensity
        return GPF.createProduct("Calibration", params, source);
    }

    /**
     * Water = SRTM has no elevation sample there (ocean); land gets masked to the amplitude band's
     * no-data value by {@link CreateLandMaskOp}, which this then turns into a 0/1 {@code coastal_mask}
     * band. See this class's javadoc caveat - not verified against a real scene.
     */
    private static Product addWaterMask(final Product calibrated) {
        final CreateLandMaskOp landMaskOp = new CreateLandMaskOp();
        landMaskOp.setSourceProduct(calibrated);
        landMaskOp.setParameter("landMask", true);
        landMaskOp.setParameter("useSRTM", true);
        final Product masked = landMaskOp.getTargetProduct();

        final Band ampBand = findFirstIntensityBand(masked);
        final double landSentinel = ampBand.getNoDataValue();

        final BandMathsOp.BandDescriptor coastalMask = new BandMathsOp.BandDescriptor();
        coastalMask.name = "coastal_mask";
        coastalMask.type = "int8";
        // CreateLandMaskOp writes the band's own getNoDataValue() into every land pixel regardless
        // of whether the no-data flag is "used"/enabled on that band - compare against that literal
        // directly rather than isPixelValid()/nan(), which would treat every pixel as valid if the
        // no-data flag isn't enabled.
        coastalMask.expression = ampBand.getName() + " == " + landSentinel + " ? 0 : 1";

        final BandMathsOp bandMathsOp = new BandMathsOp();
        bandMathsOp.setSourceProduct(masked);
        bandMathsOp.setTargetBandDescriptors(coastalMask);
        return bandMathsOp.getTargetProduct();
    }

    private static Band findFirstIntensityBand(final Product product) {
        for (final Band band : product.getBands()) {
            if (band.getName().startsWith("Sigma0")) {
                return band;
            }
        }
        throw new IllegalStateException("No Sigma0 band found after calibration.");
    }

    private static Product retrieveBathymetry(final Product source, final String coastalMaskBandName,
                                                final String sourceBandName) {
        final BathymetryRetrievalOp op = new BathymetryRetrievalOp();
        op.setSourceProduct(source);
        op.setParameter("coastalMaskBandName", coastalMaskBandName);
        if (sourceBandName != null && !sourceBandName.isEmpty()) {
            op.setParameter("sourceBandName", sourceBandName);
        }
        return op.getTargetProduct();
    }
}
