package org.jlinda.core.coregistration;

import org.esa.snap.core.util.SystemUtils;
import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.jlinda.core.utils.DMatrixUtils;

import java.util.logging.Logger;

public class SimpleLUT extends LUT {

    private static final Logger logger = SystemUtils.LOG;

    public SimpleLUT(String method) {
        super(method);
    }

    public SimpleLUT(String method, int kernelLength) {
        super(method, kernelLength);
    }

    @Override
    public void constructLUT() {

        double[] kernelAxis = defineAxis(kernelLength);

        // temp matrices
        DMatrixRMaj kernelTmp;

        // initialization
        axis = DMatrixUtils.column(kernelAxis); // static for simple LUT
        kernel = new DMatrixRMaj(nInterval, kernelLength);

        for (int i = 0; i < nInterval; i++) {
            switch (method) {
                case RECT:
                    kernelTmp = DMatrixUtils.column(rect(kernelAxis));
                    DMatrixUtils.putRow(kernel, i, kernelTmp);
                    break;
                case TRI:
                    kernelTmp = DMatrixUtils.column(tri(kernelAxis));
                    DMatrixUtils.putRow(kernel, i, kernelTmp);
                    break;
                case TS6P:
                    kernelTmp = DMatrixUtils.column(ts6(kernelAxis));
                    DMatrixUtils.putRow(kernel, i, kernelTmp);
                    break;
                case TS8P:
                    kernelTmp = DMatrixUtils.column(ts8(kernelAxis));
                    DMatrixUtils.putRow(kernel, i, kernelTmp);
                    break;
                case TS16P:
                    kernelTmp = DMatrixUtils.column(ts16(kernelAxis));
                    DMatrixUtils.putRow(kernel, i, kernelTmp);
                    break;
                case CC4P:
                    kernelTmp = DMatrixUtils.column(cc4(kernelAxis));
                    DMatrixUtils.putRow(kernel, i, kernelTmp);
                    break;
                case CC6P:
                    kernelTmp = DMatrixUtils.column(cc6(kernelAxis));
                    DMatrixUtils.putRow(kernel, i, kernelTmp);
                    break;
            }

            kernelAxis = DMatrixUtils.toArray(CommonOps_DDRM.subtract(DMatrixUtils.column(kernelAxis), dx, (DMatrixRMaj) null));

        }

        // Rows are deliberately not normalised to unit sum: the resampling outputs were validated with
        // unnormalised kernels.

    }

    @Override
    public void overviewLUT() {

        logger.info("Overview of Simplified LUT for interpolation");
        logger.info("--------------------------------------------");

        for (int i = 0; i < nInterval; ++i) {

            // logger
            logger.info("Kernel row [{}]: {} :"+ i+ DMatrixUtils.getRow(kernel, i).toString());

        }

    }

}
