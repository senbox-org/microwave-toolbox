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
package eu.esa.sar.commons.test;

import org.esa.snap.engine_utilities.util.TestUtils;

import java.nio.file.Path;

/**
 * Paths to common SAR input data
 */
public class TestData {

    public static String inputSAR = TestUtils.TESTDATA_ROOT;
    static {
        if(!inputSAR.endsWith("SAR/")) {
            inputSAR += "/SAR/";
        }
    }

    //ASAR
    public final static Path inputASAR_IMM = Path.of(inputSAR + "ASAR/ASA_IMM.zip");
    public final static Path inputASAR_APM = Path.of(inputSAR + "ASAR/ASA_APM.zip");
    public final static Path inputASAR_WSM = Path.of(inputSAR + "ASAR/subset_1_of_ENVISAT-ASA_WSM_1PNPDE20080119_093446_000000852065_00165_30780_2977.dim");
    public final static Path inputASAR_IMS = Path.of(inputSAR + "ASAR/subset_3_ASA_IMS_1PNUPA20031203_061259_000000162022_00120_09192_0099.dim");
    public final static Path inputASAR_IMMSub = Path.of(inputSAR + "ASAR/subset_0_of_ENVISAT-ASA_IMM_1P_0739.dim");

    public final static Path inputStackIMS = Path.of(inputSAR + "Stack/coregistered_stack.dim");

    //ERS
    public final static Path inputERS_IMP = Path.of(inputSAR + "ERS/subset_0_of_ERS-1_SAR_PRI-ORBIT_32506_DATE__02-OCT-1997_14_53_43.dim");
    public final static Path inputERS_IMS = Path.of(inputSAR + "ERS/subset_0_of_ERS-2_SAR_SLC-ORBIT_10249_DATE__06-APR-1997_03_09_34.dim");

    //RS2
    public final static Path inputRS2_SQuad = Path.of(inputSAR + "RS2/RS2-standard-quad.zip");

    //RCM

    //QuadPol
    public final static Path inputQuad = Path.of(inputSAR + "QuadPol/QuadPol_subset_0_of_RS2-SLC-PDS_00058900.dim");
    public final static Path inputQuadFullStack = Path.of(inputSAR + "QuadPolStack/RS2-Quad_Pol_Stack.dim");
    public final static Path inputC3Stack = Path.of(inputSAR + "QuadPolStack/RS2-C3-Stack.dim");
    public final static Path inputT3Stack = Path.of(inputSAR + "QuadPolStack/RS2-T3-Stack.dim");

    //ALOS
    public final static Path inputALOS1_1 = Path.of(inputSAR + "ALOS/subset_0_of_ALOS-H1_1__A-ORBIT__ALPSRP076360690.dim");
    public final static Path inputALOS_Zip = Path.of(inputSAR + "ALOS/ALPSRS267172700-L1.5.zip");

    //S1
    public final static Path inputS1_GRD = Path.of(inputSAR + "S1/S1A_S1_GRDM_1SDV_20140607T172812_20140607T172836_000947_000EBD_7543.zip");
    public final static Path inputS1C_GRD = Path.of(inputSAR + "S1/GRD/S1C_IW_GRDH_1SDV_20250117T181329_20250117T181357_000624_000495_FC84.SAFE.zip");
    public final static Path inputS1_GRDSubset = Path.of(inputSAR + "S1/subset_0_of_subset_1_of_S1A_S1_GRDH_1SDH_20150828T165902_20150828T165921_007466_00A4B2_84A5.dim");
    public final static Path inputS1_SLC = Path.of(inputSAR + "S1/S1A_IW_SLC__1SDV_20180620T222319_20180620T222347_022446_026E52_B227.zip");
    public final static Path inputS1_StripmapSLC = Path.of(inputSAR + "S1/subset_2_S1A_S1_SLC__1SSV_20140807T142342_20140807T142411_001835_001BC1_05AA.dim");
    public final static Path inputStackS1 = Path.of(inputSAR + "S1/subset_0_of_S1A_IW_SLC__1SDV_20180225T055001_20180225T055028_020759_02393B_4117_IW1_Cal_Stack.dim");

    //Capella
    public final static Path inputCapella_StripmapSLC = Path.of(inputSAR + "Capella/test/subset_0_of_CAPELLA_C02_SM_SLC_HH_20201118185123_20201118185127.dim");
}
