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
package eu.esa.sar.io.nisar.subreaders;

import eu.esa.sar.commons.product.Missions;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import ucar.ma2.DataType;
import ucar.nc2.Attribute;
import ucar.nc2.Group;
import ucar.nc2.Variable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class NisarSMEProductReader extends NisarSubReader {

    public NisarSMEProductReader() {
        productType = "SME2";
    }

    @Override
    protected String getProductType(Group groupID) throws Exception {
        return productType;
    }

    @Override
    protected Group getSARGroup() {
        return this.netcdfFile.getRootGroup();
    }

    /** science/LSAR/SME2/grids of the operational products; null for the pre-launch ones, whose rasters are at the root. */
    private Group getGrids() {
        for (String band : new String[]{"LSAR", "SSAR"}) {
            final Group grids = this.netcdfFile.findGroup("science/" + band + "/SME2/grids");
            if (grids != null) {
                return grids;
            }
        }
        return null;
    }

    @Override
    protected Group getFrequencyAGroup(final Group groupLSAR) {
        final Group grids = getGrids();
        return grids != null ? grids : this.netcdfFile.getRootGroup();
    }

    @Override
    protected Group getFrequencyBGroup(final Group groupLSAR) {
        return null;
    }

    @Override
    protected Variable[] getRasterVariables(final Group groupFrequencyA) {
        List<Variable> rasterVariables = new ArrayList<>();
        if (getGrids() != null) {
            collectRasters(groupFrequencyA, rasterVariables);
            // a layer covers the grid; other 2-D datasets are tables, which made the product multi-size
            final Variable lat = groupFrequencyA.findVariable("latitude"), lon = groupFrequencyA.findVariable("longitude");
            if (lat != null && lon != null) {
                rasterVariables.removeIf(v -> v.getDimension(0).getLength() != lat.getSize()
                        || v.getDimension(1).getLength() != lon.getSize());
            }
            return rasterVariables.toArray(new Variable[0]);
        }

        final Variable Waterbody_fraction = groupFrequencyA.findVariable("Waterbody_fraction");
        final Variable landcover = groupFrequencyA.findVariable("Landcover");
        if (Waterbody_fraction == null || landcover == null) {
            return new Variable[0]; // reported by the caller: neither of the two layouts
        }

        rasterVariables.add(Waterbody_fraction);
        rasterVariables.add(landcover);

        return rasterVariables.toArray(new Variable[0]);
    }

    private static void collectRasters(final Group group, final List<Variable> rasters) {
        for (Variable v : group.getVariables()) {
            if (v.getRank() == 2 && v.getDataType().isNumeric()) { // a list of names is 2-D text
                rasters.add(v);
            }
        }
        for (Group child : group.getGroups()) {
            collectRasters(child, rasters);
        }
    }

    /** The layer's own name; the algorithm (DSG, PMI, TSR) or frequency goes in front of it where they repeat. */
    static String bandName(final String group, final String layer) {
        final boolean qualified = group.contains("algorithmCandidates/") || group.contains("radarData/");
        return qualified ? group.substring(group.lastIndexOf('/') + 1) + '_' + layer : layer;
    }

    private void addGridBands(final Group grids) {
        for (Variable v : getRasterVariables(grids)) {
            final String layer = v.getShortName();
            final Attribute units = v.findAttribute("units");
            final String unit = layer.startsWith("soilMoisture") ? Unit.SOIL_MOISTURE
                    : layer.endsWith("Flag") || layer.equals("landCover") || layer.equals("cropType") ? Unit.CLASS
                    : units != null && units.getStringValue() != null ? units.getStringValue().trim() : "1";
            final Band band = createBand(bandName(v.getParentGroup().getFullName(), layer),
                    v.getDimension(1).getLength(), v.getDimension(0).getLength(), unit, v);
            final Attribute fill = v.findAttribute("_FillValue");
            // 0 is a value of these layers (flags, water fraction), not their fill
            band.setNoDataValueUsed(fill != null);
            if (fill != null) {
                band.setNoDataValue(fill.getNumericValue().doubleValue());
            }
        }
    }

    @Override
    protected void addBandsForFrequency(Group groupFrequency, String suffix) {
        if (getGrids() != null) {
            addGridBands(groupFrequency);
            return;
        }
        final Variable Waterbody_fraction = groupFrequency.findVariable("Waterbody_fraction");
        final Variable landcover = groupFrequency.findVariable("Landcover");

        final int rasterHeight = Waterbody_fraction.getDimension(0).getLength();
        final int rasterWidth = Waterbody_fraction.getDimension(1).getLength();

        createBand("Waterbody_fraction", rasterWidth, rasterHeight, Unit.SOIL_MOISTURE, Waterbody_fraction);

        createBand("landcover", rasterWidth, rasterHeight, Unit.CLASS, landcover);
    }

    @Override
    protected void addAbstractedMetadataHeader(final MetadataElement root) throws Exception {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, product.getName());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, Missions.NISAR);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);
        product.setDescription("NISAR SME2 Soil Moisture Product");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, "NISAR SME2 Soil Moisture Product");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, "Stripmap");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS,
                identification("orbitPassDirection", "DESCENDING").toUpperCase());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing,
                identification("lookDirection", "right").toLowerCase());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, product.getSceneRasterHeight());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, product.getSceneRasterWidth());

        // SME2 is a Level-3 geophysical (soil moisture) product derived from SAR
        // observations, NOT a SAR measurement itself. Crucially we do NOT set
        // radar_frequency — InputProductValidator.isSARProduct() returns true iff
        // radar_frequency is set, so leaving it unset correctly classifies SME2 as
        // a non-SAR product. The downstream consequences:
        //   * MetadataValidator skips validateSAR() (no PRF / spacing / orbit checks).
        //   * Radiometric operators that gate on isSARProduct() refuse to touch it.
        //   * Coregistration / interferometry / Doppler operators likewise bail out.
        // abs_calibration_flag=1 belt-and-suspenders the "don't calibrate me" signal
        // for operators that look at that flag without the isSARProduct() check.
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.abs_calibration_flag, 1);

        // Parse start/end times from filename (e.g. ...20261021T173144_20261021T173203...).
        try {
            final String name = product.getName();
            final java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "(\\d{8}T\\d{6})_(\\d{8}T\\d{6})").matcher(name);
            if (m.find()) {
                final java.text.DateFormat fmt = ProductData.UTC.createDateFormat("yyyyMMdd HHmmss");
                final ProductData.UTC startTime = ProductData.UTC.parse(m.group(1).replace("T", " "), fmt);
                final ProductData.UTC endTime = ProductData.UTC.parse(m.group(2).replace("T", " "), fmt);
                product.setStartTime(startTime);
                product.setEndTime(endTime);
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, startTime);
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, endTime);
            }
        } catch (Exception e) {
            org.esa.snap.core.util.SystemUtils.LOG.warning("Failed to parse SME2 times: " + e.getMessage());
        }
        // Deliberately NOT populating orbit_state_vectors or PRF / spacing fields with
        // synthetic placeholders — earlier versions wrote (1,1,1) position vectors and
        // PRF=1.0 to "pass validation", but those fake values silently corrupt any
        // operator that tries to use orbit interpolation. A missing orbit is honest;
        // a fake orbit is a footgun.
    }

    /**
     * The grid is EASE-Grid 2.0 (EPSG 6933, cylindrical equal area), a projection GeoTools cannot transform: the
     * geocoding comes from the grid's latitude per line and longitude per column, at tie points 25 pixels apart.
     */
    private void addEaseGridGeoCoding(final Group grids) throws IOException {
        final Variable latVar = grids.findVariable("latitude"), lonVar = grids.findVariable("longitude");
        final int width = product.getSceneRasterWidth(), height = product.getSceneRasterHeight();
        if (latVar == null || lonVar == null || latVar.getSize() != height || lonVar.getSize() != width) {
            org.esa.snap.core.util.SystemUtils.LOG.warning("NISAR SME2: no latitude / longitude axes, the product is not geocoded");
            return;
        }
        final double[] lat = axisNodes((double[]) latVar.read().get1DJavaArray(DataType.DOUBLE));
        final double[] lon = axisNodes((double[]) lonVar.read().get1DJavaArray(DataType.DOUBLE));
        final float[] lats = new float[lat.length * lon.length], lons = new float[lats.length];
        for (int j = 0, k = 0; j < lat.length; j++) {
            for (int i = 0; i < lon.length; i++, k++) {
                lats[k] = (float) lat[j];
                lons[k] = (float) lon[i];
            }
        }
        final double stepX = (width - 1.0) / (lon.length - 1), stepY = (height - 1.0) / (lat.length - 1);
        final TiePointGrid latGrid = new TiePointGrid("latitude", lon.length, lat.length, 0.5, 0.5, stepX, stepY, lats);
        latGrid.setUnit(Unit.DEGREES);
        final TiePointGrid lonGrid = new TiePointGrid("longitude", lon.length, lat.length, 0.5, 0.5, stepX, stepY, lons,
                TiePointGrid.DISCONT_AT_180);
        lonGrid.setUnit(Unit.DEGREES);
        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));
    }

    private static double[] axisNodes(final double[] axis) {
        final double[] nodes = new double[Math.max(2, (axis.length - 1) / 25 + 1)];
        for (int i = 0; i < nodes.length; i++) {
            final double at = i * (axis.length - 1.0) / (nodes.length - 1);
            final int k = Math.min((int) at, axis.length - 2);
            nodes[i] = axis[k] + (at - k) * (axis[k + 1] - axis[k]);
        }
        return nodes;
    }

    private String identification(final String name, final String defaultValue) throws IOException {
        final Group grids = getGrids();
        final Variable v = grids == null ? null
                : grids.getParentGroup().getParentGroup().findGroup("identification").findVariable(name);
        return v == null ? defaultValue : v.readScalarString().trim();
    }

    @Override
    protected void addTiePointGridsToProduct() throws IOException {
        final Group grids = getGrids();
        if (grids != null) {
            addEaseGridGeoCoding(grids);
            return;
        }
        try {
            Variable lonVar = netcdfFile.getRootGroup().findVariable("longitude");
            Variable latVar = netcdfFile.getRootGroup().findVariable("latitude");
            if (lonVar == null || latVar == null) return;

            float[] lonValues = (float[]) lonVar.read().get1DJavaArray(DataType.FLOAT);
            float[] latValues = (float[]) latVar.read().get1DJavaArray(DataType.FLOAT);
            final int gridWidth = lonValues.length;
            final int gridHeight = latValues.length;
            final int sceneWidth = product.getSceneRasterWidth();
            final int sceneHeight = product.getSceneRasterHeight();
            final double subSamplingX = (double) sceneWidth / (double) (gridWidth - 1);
            final double subSamplingY = (double) sceneHeight / (double) (gridHeight - 1);

            final int length = gridWidth * gridHeight;
            final float[] latTiePoints = new float[length];
            final float[] lonTiePoints = new float[length];

            for (int j = 0; j < gridHeight; j++) {
                for (int i = 0; i < gridWidth; i++) {
                    latTiePoints[j * gridWidth + i] = latValues[j];
                    lonTiePoints[j * gridWidth + i] = lonValues[i];
                }
            }

            TiePointGrid latGrid = new TiePointGrid("latitude", gridWidth, gridHeight, 0.5f, 0.5f,
                    subSamplingX, subSamplingY, latTiePoints);
            latGrid.setUnit(Unit.DEGREES);

            TiePointGrid lonGrid = new TiePointGrid("longitude", gridWidth, gridHeight, 0.5f, 0.5f,
                    subSamplingX, subSamplingY, lonTiePoints, TiePointGrid.DISCONT_AT_180);
            lonGrid.setUnit(Unit.DEGREES);

            product.addTiePointGrid(latGrid);
            product.addTiePointGrid(lonGrid);
            product.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));
        } catch (Exception e) {
            org.esa.snap.core.util.SystemUtils.LOG.warning("Error creating SME2 geocoding: " + e.getMessage());
        }
    }
}