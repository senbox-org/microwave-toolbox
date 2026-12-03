/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.OrbitStateVectors;
import eu.esa.sar.commons.S1BistaticCorrection;
import eu.esa.sar.commons.SARGeocoding;
import eu.esa.sar.commons.SARUtils;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.sentinel1.gpf.TOPSARDeburstOp;
import eu.esa.sar.sentinel1.gpf.TOPSARSplitOp;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

/**
 * MEASUREMENT (prints a table, asserts nothing): is each provider's geolocation grid - the tie-point
 * geocoding Ellipsoid-Correction-GG inverts - consistent with where the range-Doppler model plus the
 * bistatic rule ({@link S1BistaticCorrection#azimuthTimeOffsetDays}) puts the target in the image?
 * <p>
 * For a 7x7 lattice of image positions: lat/lon from the scene geocoding, back to the pixel the geocoding
 * gives (what GG uses), and forward with the orbit: zero-Doppler time plus the bistatic rule, at height 0
 * and at avg_scene_height. "needed" = model row - geocoding row [lines] is what GG must add. "grid-zd" =
 * geocoding row - pure zero-Doppler row, i.e. what the grid itself contains. dR = TPG slant range - model.
 * <pre>
 *   mvn -o test -pl sar-op-sar-processing -Dtest=GeolocationGridConsistencyMeasurement
 *       -Denable.long.tests=true "-Dsurefire.jvm.extra.args=-Dtests.data.dir=E:/TestData/s1tbx"
 * </pre>
 */
@RunWith(LongTestRunner.class)
public class GeolocationGridConsistencyMeasurement {

    private static final String SAR = TestData.inputSAR;

    private static final String[][] PRODUCTS = {
            {"S1 IW GRD Rosamond", "S1/corner_reflectors/JPL/Rosamond/S1A_IW_GRDH_1SDV_20250427T135223_20250427T135248_058943_074EF3_3768.SAFE.zip"},
            {"S1 IW GRD Surat", "S1/corner_reflectors/GA/Surat/S1A_IW_GRDH_1SSV_20231225T083316_20231225T083341_051808_064216_FBB8.SAFE.zip"},
            {"S1C IW GRD", "S1/GRD/S1C_IW_GRDH_1SDV_20250117T181329_20250117T181357_000624_000495_FC84.SAFE.zip"},
            {"S1 SM GRDM 2014", "S1/S1A_S1_GRDM_1SDV_20140607T172812_20140607T172836_000947_000EBD_7543.zip"},
            {"S1 SM SLC subset", "S1/subset_2_S1A_S1_SLC__1SSV_20140807T142342_20140807T142411_001835_001BC1_05AA.dim"},
            {"S1 IW SLC IW2 deburst", "S1/corner_reflectors/JPL/Rosamond/S1A_IW_SLC__1SDV_20250415T135221_20250415T135248_058768_0747CA_07E0.SAFE.zip#IW2"},
            {"ASAR IMS subset", "ASAR/subset_3_ASA_IMS_1PNUPA20031203_061259_000000162022_00120_09192_0099.dim"},
            {"ASAR IMM subset", "ASAR/subset_0_of_ENVISAT-ASA_IMM_1P_0739.dim"},
            {"ASAR WSM subset", "ASAR/subset_1_of_ENVISAT-ASA_WSM_1PNPDE20080119_093446_000000852065_00165_30780_2977.dim"},
            {"ERS-1 PRI subset", "ERS/subset_0_of_ERS-1_SAR_PRI-ORBIT_32506_DATE__02-OCT-1997_14_53_43.dim"},
            {"ERS-2 SLC subset", "ERS/subset_0_of_ERS-2_SAR_SLC-ORBIT_10249_DATE__06-APR-1997_03_09_34.dim"},
            {"RS2 SLC quad subset", "QuadPol/QuadPol_subset_0_of_RS2-SLC-PDS_00058900.dim"},
            {"ALOS-1 subset", "ALOS/subset_0_of_ALOS-H1_1__A-ORBIT__ALPSRP076360690.dim"},
            {"ALOS-2 GRD", "ALOS2/GRD/0000021462_001001_ALOS2004060740-140620/VOL-ALOS2004060740-140620-UBDL1.5GUA"},
            {"TSX SSC SM", "TerraSAR-X/Sendai_D_Orbit042_20101020/dims_op_oc_dfd2_338933326_1/TSX-1.SAR.L1B/TSX1_SAR__SSC______SM_S_SRA_20101020T204312_20101020T204320/TSX1_SAR__SSC______SM_S_SRA_20101020T204312_20101020T204320.xml"},
            {"TSX MGD ST", "TerraSAR-X/Oslo_StaringSpotlight/TSX1_SAR__MGD_SE___ST_S_SRA_20130410T165445_20130410T165446/TSX1_SAR__MGD_SE___ST_S_SRA_20130410T165445_20130410T165446.xml"},
            {"CSK SCS", "Cosmo/level1B/hdf5/EL20100624_102783_1129476.6.2/CSKS2_SCS_B_S2_01_VV_RA_SF_20100623045532_20100623045540.h5"},
            {"CSK DGM", "Cosmo/level1B/hdf5/EL20141029_928699_3776081.6.2/CSKS4_DGM_B_WR_03_VV_RA_SF_20141001061215_20141001061230.h5"},
            {"CSG DGM", "Cosmo/STRIPMAP/HH_Level_1B_hdf5/CSG_SSAR1_DGM_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5"},
            {"CSG SCS", "Cosmo/STRIPMAP/HH_Level_1A_hdf5/CSG_SSAR1_SCS_B_0101_STR_012_HH_RD_F_20200921215026_20200921215032_1_F_09S_Z19_N00.h5"},
            {"Capella SLC subset", "Capella/test/subset_0_of_CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.dim"},
    };

    @Test
    public void measure() {
        System.out.println("GGMEAS | product | mission | flag | srgr | lti[ms] | needed h=0 near/mid/far [lines] | needed h=avg mid | grid-zd mid [lines] | grid-zd mid [ms] | dR mid [m]");
        for (String[] p : PRODUCTS) {
            try {
                measureOne(p[0], p[1]);
            } catch (Throwable e) {
                System.out.println("GGMEAS | " + p[0] + " | ERROR " + e);
            }
        }
    }

    static double[] measureOne(final String label, final String rel) throws Exception {
        String path = rel;
        String swath = null;
        if (rel.contains("#")) {
            path = rel.substring(0, rel.indexOf('#'));
            swath = rel.substring(rel.indexOf('#') + 1);
        }
        final File file = new File(SAR + path);
        if (!file.exists()) {
            System.out.println("GGMEAS | " + label + " | (not found)");
            return null;
        }
        Product src = ProductIO.readProduct(file);
        Product product = src;
        try {
            if (swath != null) {
                final TOPSARSplitOp split = new TOPSARSplitOp();
                split.setSourceProduct(src);
                split.setParameter("subswath", swath);
                final TOPSARDeburstOp deburst = new TOPSARDeburstOp();
                deburst.setSourceProduct(split.getTargetProduct());
                product = deburst.getTargetProduct();
            }
            final double[] r = measure(label, product);
            return r;
        } finally {
            src.dispose();
        }
    }

    /** @return {needed near, mid, far (h=0), needed mid h=avg, grid-zd mid} in lines */
    static double[] measure(final String label, final Product product) throws Exception {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION);
        final boolean bulk = absRoot.getAttributeInt(AbstractMetadata.bistatic_correction_applied, 0) == 1;
        final boolean srgr = absRoot.getAttributeInt(AbstractMetadata.srgr_flag, 0) == 1;
        final S1BistaticCorrection residual = bulk ? S1BistaticCorrection.createForGeocoding(absRoot,
                AbstractMetadata.getOriginalProductMetadata(product), mission, "GGMEAS") : null;
        final int w = product.getSceneRasterWidth();
        final int h = product.getSceneRasterHeight();
        final double firstLine = AbstractMetadata.parseUTC(absRoot.getAttributeString(AbstractMetadata.first_line_time)).getMJD();
        final double lti = absRoot.getAttributeDouble(AbstractMetadata.line_time_interval) / Constants.secondsInDay;
        final double wavelength = SARUtils.getRadarWavelength(absRoot);
        final OrbitStateVectors orbit = new OrbitStateVectors(AbstractMetadata.getOrbitStateVectors(absRoot), firstLine, lti, h);
        final double avgH = absRoot.getAttributeDouble(AbstractMetadata.avg_scene_height, 0);
        final GeoCoding gc = product.getSceneGeoCoding();
        final TiePointGrid srt = OperatorUtils.getSlantRangeTime(product);

        final int n = 7;
        final double[] neededH0 = new double[n];      // per column, averaged over rows
        final double[] neededAvg = new double[n];
        final double[] gridZd = new double[n];
        final double[] dR = new double[n];
        final int[] cnt = new int[n];
        final PosVector earth = new PosVector();
        final PosVector sensor = new PosVector();
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                final double x = (w - 1) * (0.05 + 0.9 * i / (n - 1)) + 0.5;
                final double y = (h - 1) * (0.05 + 0.9 * j / (n - 1)) + 0.5;
                final GeoPos geo = gc.getGeoPos(new PixelPos(x, y), null);
                if (!geo.isValid()) {
                    continue;
                }
                final PixelPos pix = gc.getPixelPos(geo, null);     // what GG obtains
                final double[] zd0 = model(geo, 0.0, wavelength, lti, orbit, firstLine, bulk, residual, earth, sensor);
                final double[] zdA = model(geo, avgH, wavelength, lti, orbit, firstLine, bulk, residual, earth, sensor);
                if (zd0 == null || zdA == null) {
                    continue;
                }
                // corner-based row (pixel k spans [k, k+1)), as the geocoding and GG's resampling use
                neededH0[i] += zd0[1] + 0.5 - pix.y;
                neededAvg[i] += zdA[1] + 0.5 - pix.y;
                gridZd[i] += pix.y - (zd0[0] + 0.5);
                if (srt != null) {
                    dR[i] += srt.getPixelDouble(pix.x, pix.y) * 1e-9 * Constants.halfLightSpeed - zd0[2];
                }
                cnt[i]++;
            }
        }
        for (int i = 0; i < n; i++) {
            if (cnt[i] > 0) {
                neededH0[i] /= cnt[i];
                neededAvg[i] /= cnt[i];
                gridZd[i] /= cnt[i];
                dR[i] /= cnt[i];
            }
        }
        final int m = n / 2;
        System.out.printf("GGMEAS | %s | %s | %d | %s | %.4f | %+.3f / %+.3f / %+.3f | %+.3f | %+.3f | %+.4f | %+.1f%n",
                label, mission, bulk ? 1 : 0, srgr, lti * Constants.secondsInDay * 1e3,
                neededH0[0], neededH0[m], neededH0[n - 1], neededAvg[m], gridZd[m],
                gridZd[m] * lti * Constants.secondsInDay * 1e3, dR[m]);
        return new double[]{neededH0[0], neededH0[m], neededH0[n - 1], neededAvg[m], gridZd[m]};
    }

    /** {zero-Doppler row, model row with the bistatic rule, slant range} (centre-based rows), or null. */
    private static double[] model(final GeoPos geo, final double height, final double wavelength, final double lti,
                                  final OrbitStateVectors orbit, final double firstLine, final boolean bulk,
                                  final S1BistaticCorrection residual, final PosVector earth, final PosVector sensor) {
        GeoUtils.geo2xyzWGS84(geo.lat, geo.lon, height, earth);
        final double t = SARGeocoding.getEarthPointZeroDopplerTimeNewton(lti, wavelength, earth, orbit);
        if (t == SARGeocoding.NonValidZeroDopplerTime) {
            return null;
        }
        final double r = SARGeocoding.computeSlantRange(t, orbit, earth, sensor);
        final double tc = t + S1BistaticCorrection.azimuthTimeOffsetDays(bulk, residual, r);
        return new double[]{(t - firstLine) / lti, (tc - firstLine) / lti, r};
    }
}
