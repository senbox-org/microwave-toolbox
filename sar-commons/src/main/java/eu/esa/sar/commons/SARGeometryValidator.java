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
package eu.esa.sar.commons;

import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.MapGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;

/**
 * SAR geometry checks that complement {@code InputProductValidator}.
 * <p>
 * Readers flag products that the provider has already orthorectified on a DEM with
 * {@code is_terrain_corrected = 1} (RADARSAT-2 SSG/SPG and RCM GCD/GCC with a DEM, CSK/K5/SAOCOM GTC,
 * TSX/PAZ EEC, NISAR L2, ...). Many of them carry a tie-point geo-coding, so the flag is checked as well
 * as the map projection. Products on a map grid that were not corrected with a DEM (RADARSAT-2 SSG/SPG
 * and RCM GCD/GCC at a base elevation, CSK/K5/SAOCOM GEC, ...) are recognised by {@code map_projection}
 * or a map geo-coding.
 * <p>
 * None of the checks adds an abstracted metadata header to a product that has none.
 */
public final class SARGeometryValidator {

    private static final String LEGACY_ABSTRACTED_METADATA = "Abstracted Metadata";

    private SARGeometryValidator() {
    }

    /** {@code true} when the product's abstracted metadata has {@code is_terrain_corrected = 1}. */
    public static boolean isTerrainCorrected(final Product product) {
        final MetadataElement absRoot = findAbstractedMetadata(product);
        return absRoot != null && absRoot.getAttributeInt(AbstractMetadata.is_terrain_corrected, 0) == 1;
    }

    /**
     * Whether the product is on a map grid: a {@link CrsGeoCoding} or {@link MapGeoCoding}, or a
     * non-empty {@code map_projection} (readers set it for map-grid products that carry a tie-point
     * geo-coding).
     */
    public static boolean isMapProjected(final Product product) {
        final GeoCoding gc = product.getSceneGeoCoding();
        if (gc instanceof CrsGeoCoding || gc instanceof MapGeoCoding) {
            return true;
        }
        final MetadataElement absRoot = findAbstractedMetadata(product);
        return absRoot != null && !AbstractMetadata.isNoData(absRoot, AbstractMetadata.map_projection);
    }

    /**
     * Whether a product is on a geographic or map grid rather than in radar geometry: it is flagged
     * terrain corrected, or it is map-projected (map geo-coding or {@code map_projection}).
     */
    public static boolean isGeocoded(final Product product) {
        return isTerrainCorrected(product) || isMapProjected(product);
    }

    /**
     * Refuses a product that is already terrain corrected. Terrain correction, terrain flattening and
     * the other operators that model the radar geometry need a product in slant or ground range.
     *
     * @param product      the source product
     * @param operatorName the operator alias, used to start the message
     * @throws OperatorException naming the operator and the product when it has {@code is_terrain_corrected = 1}
     */
    public static void checkIfTerrainCorrected(final Product product, final String operatorName)
            throws OperatorException {
        if (isTerrainCorrected(product)) {
            throw new OperatorException(operatorName + ": product '" + product.getName() +
                    "' is already terrain corrected (is_terrain_corrected = 1); it must be in radar geometry " +
                    "(slant or ground range).");
        }
    }

    /** The abstracted metadata element, or {@code null}; never creates one. */
    private static MetadataElement findAbstractedMetadata(final Product product) {
        final MetadataElement root = product.getMetadataRoot();
        if (root == null) {
            return null;
        }
        final MetadataElement absRoot = root.getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        return absRoot != null ? absRoot : root.getElement(LEGACY_ABSTRACTED_METADATA);
    }
}
