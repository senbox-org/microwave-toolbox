/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.iogdal.umbra;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.SARReader;
import eu.esa.sar.commons.sicd.SicdMetadata;
import eu.esa.sar.commons.sicd.SicdOrbit;
import eu.esa.sar.iogdal.sicd.SicdNitfFile;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.dataop.downloadable.XMLSupport;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.jdom2.Document;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

/**
 * Reads Umbra SICD NITF files natively (I and Q) as a complex product, transposed to SNAP
 * convention: raster x = SICD row (range), raster y = SICD column (azimuth). When increasing SICD column
 * runs against the platform velocity (left-looking Umbra collects), y is reversed so it always increases
 * with time. The product stays PFA (algorithm=PFA) and needs Inverse-PFA before Range-Doppler processing.
 */
public class UmbraSICDNativeProductReader extends SARReader {

    private SicdNitfFile nitf;
    private boolean flipY;
    private int numSicdCols;

    public UmbraSICDNativeProductReader(final ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    @Override
    protected Product readProductNodesImpl() throws IOException {
        try {
            final File file = getPathFromInput(getInput()).toFile();
            nitf = new SicdNitfFile(file);

            final Document doc = XMLSupport.LoadXML(
                    new ByteArrayInputStream(nitf.getSicdXml().getBytes(StandardCharsets.UTF_8)));
            final MetadataElement tmpRoot = new MetadataElement("tmp");
            AbstractMetadataIO.AddXMLMetadata(doc.getRootElement(), tmpRoot);
            final MetadataElement sicdElem = tmpRoot.getElement("SICD");
            final SicdMetadata sicd = new SicdMetadata(sicdElem);

            if (sicd.numRows() != nitf.getNumRows() || sicd.numCols() != nitf.getNumCols()) {
                throw new IOException("SICD XML size " + sicd.numRows() + "x" + sicd.numCols()
                        + " does not match NITF " + nitf.getNumRows() + "x" + nitf.getNumCols());
            }

            flipY = sicd.colReversedInTime();
            numSicdCols = sicd.numCols();

            final String name = stripExtension(file.getName());
            final int width = sicd.numRows();
            final int height = sicd.numCols();
            final Product product = new Product(name, "SICD", width, height, this);
            product.setFileLocation(file);

            final MetadataElement root = product.getMetadataRoot();
            final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
            final MetadataElement origRoot = AbstractMetadata.addOriginalProductMetadata(root);
            tmpRoot.removeElement(sicdElem);
            origRoot.addElement(sicdElem);

            final String pol = polarization(sicd, file);
            addAbstractedMetadata(absRoot, sicd, name, pol);
            product.setStartTime(absRoot.getAttributeUTC(AbstractMetadata.first_line_time));
            product.setEndTime(absRoot.getAttributeUTC(AbstractMetadata.last_line_time));

            final Band i = new Band("i_" + pol, ProductData.TYPE_FLOAT32, width, height);
            i.setUnit(Unit.REAL);
            product.addBand(i);
            final Band q = new Band("q_" + pol, ProductData.TYPE_FLOAT32, width, height);
            q.setUnit(Unit.IMAGINARY);
            product.addBand(q);
            ReaderUtils.createVirtualIntensityBand(product, i, q, "_" + pol);

            addGeoCoding(product, sicd, flipY);
            addCommonSARMetadata(product);
            return product;
        } catch (Throwable e) {
            if (nitf != null) {
                nitf.close();
                nitf = null;
            }
            handleReaderException(e);
        }
        return null;
    }

    private static void addAbstractedMetadata(MetadataElement absRoot, SicdMetadata sicd, String name, String pol)
            throws Exception {
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "Umbra");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, name);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, "SICD");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.algorithm, sicd.imageFormAlgo());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, sicd.modeType());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS,
                sicd.arpVel(sicd.scpTime())[2] < 0 ? "DESCENDING" : "ASCENDING");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing,
                "L".equals(sicd.sideOfTrack()) ? "left" : "right");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency,
                (sicd.txFreqProcMin() + sicd.txFreqProcMax()) / 2.0 / 1.0e6);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, pol);

        final double mjd0 = sicd.collectStart().getMJD();
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time,
                new ProductData.UTC(mjd0 + sicd.tStartProc() / 86400.0));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time,
                new ProductData.UTC(mjd0 + sicd.tEndProc() / 86400.0));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
                (sicd.tEndProc() - sicd.tStartProc()) / Math.max(1, sicd.numCols() - 1));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, sicd.rowSampleSpacing());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, sicd.colSampleSpacing());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, sicd.numRows());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, sicd.numCols());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, 1);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, 1);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.srgr_flag, 0);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.bistatic_correction_applied, 0);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 0);

        final OrbitStateVector[] osv = SicdOrbit.stateVectors(sicd);
        AbstractMetadata.setOrbitStateVectors(absRoot, osv);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.STATE_VECTOR_TIME, osv[0].time);
    }

    /** "V:V" -> "VV"; "OTHER"/absent -> sidecar METADATA.json collects[0].polarizations[0] -> "VV". */
    private static String polarization(SicdMetadata sicd, File file) {
        final String proc = sicd.txRcvPolarizationProc();
        if (proc != null && proc.contains(":")) {
            return proc.replace(":", "").toUpperCase();
        }
        final File json = UmbraSICDReaderPlugIn.findMetadataFile(file);
        if (json != null) {
            try (Reader r = new FileReader(json, StandardCharsets.UTF_8)) {
                final JSONObject obj = (JSONObject) new JSONParser().parse(r);
                final JSONArray collects = (JSONArray) obj.get("collects");
                if (collects != null && !collects.isEmpty()) {
                    final JSONArray pols = (JSONArray) ((JSONObject) collects.get(0)).get("polarizations");
                    if (pols != null && !pols.isEmpty()) {
                        return pols.get(0).toString().toUpperCase();
                    }
                }
            } catch (Exception e) {
                SystemUtils.LOG.warning("Umbra SICD: could not read polarization from " + json + ": " + e.getMessage());
            }
        }
        SystemUtils.LOG.warning("Umbra SICD: polarization not stated; assuming VV");
        return "VV";
    }

    /** Corner geocoding; transposed, so x runs along SICD rows and y along SICD columns (reversed if flipY). */
    private static void addGeoCoding(Product product, SicdMetadata sicd, boolean flipY) {
        final double[][] c = sicd.imageCorners();   // 1:FRFC, 2:FRLC, 3:LRLC, 4:LRFC
        final int[] k = flipY ? new int[]{1, 2, 0, 3} : new int[]{0, 3, 1, 2};   // UL, UR, LL, LR
        final double[] lat = {c[k[0]][0], c[k[1]][0], c[k[2]][0], c[k[3]][0]};
        final double[] lon = {c[k[0]][1], c[k[1]][1], c[k[2]][1], c[k[3]][1]};
        ReaderUtils.addGeoCoding(product, lat, lon);
    }

    private static String stripExtension(String fileName) {
        final int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        final boolean real = Unit.REAL.equals(destBand.getUnit());
        final int count = (destHeight - 1) * sourceStepY + 1;
        final int lastY = sourceOffsetY + count - 1;
        final int col0 = flipY ? numSicdCols - 1 - lastY : sourceOffsetY;
        final float[] line = new float[count];
        pm.beginTask("Reading SICD", destWidth);
        try {
            for (int i = 0; i < destWidth; i++) {
                final int sicdRow = sourceOffsetX + i * sourceStepX;
                nitf.readRow(sicdRow, col0, count, real ? line : null, real ? null : line);
                for (int j = 0; j < destHeight; j++) {
                    final int k = flipY ? count - 1 - j * sourceStepY : j * sourceStepY;
                    destBuffer.setElemFloatAt(j * destWidth + i, line[k]);
                }
                pm.worked(1);
            }
        } finally {
            pm.done();
        }
    }

    @Override
    public void close() throws IOException {
        if (nitf != null) {
            nitf.close();
            nitf = null;
        }
        super.close();
    }
}
