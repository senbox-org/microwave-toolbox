/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.microwave.io.generic;

import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

/**
 * Reads one complex image of interleaved i/q samples (Re, Im, Re, Im, ...), line after line.
 * The reading is that of {@link GenericReader}, with a pixel of two elements.
 */
public class GenericComplexReader extends GenericReader {

    static final String PREFERENCES_PREFIX = "generic.complex.";

    public GenericComplexReader(final ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    @Override
    protected boolean isComplex() {
        return true;
    }

    @Override
    protected String getProductType() {
        return "Complex";
    }

    @Override
    protected String getHelpId() {
        return "importGenericComplex"; // the dialog opened the help of the real-valued reader
    }

    @Override
    protected String getPreferencesPrefix() {
        return PREFERENCES_PREFIX;
    }

    @Override
    protected void createBands(final Product product) {
        final int w = product.getSceneRasterWidth();
        final int h = product.getSceneRasterHeight();
        final int dataType = getLayout().dataType;
        final Band bandI = new Band("i", dataType, w, h);
        final Band bandQ = new Band("q", dataType, w, h);
        bandI.setDescription("i");
        bandI.setUnit(Unit.REAL);
        bandQ.setDescription("q");
        bandQ.setUnit(Unit.IMAGINARY);
        product.addBand(bandI);
        product.addBand(bandQ);
        addBandLayout(bandI, 0, 0);
        addBandLayout(bandQ, 0, 1);
        ReaderUtils.createVirtualIntensityBand(product, bandI, bandQ, "");
    }
}
