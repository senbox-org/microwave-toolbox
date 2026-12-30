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
package eu.esa.microwave.dat.dialogs;

import eu.esa.microwave.io.generic.GenericBinaryParameters;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.graphbuilder.rcp.utils.DialogUtils;
import org.esa.snap.ui.ModalDialog;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.nio.ByteOrder;

/**
 * The layout of a raw binary file: real (Generic Binary) or complex i/q (Generic Complex) samples.
 * <p>
 * The fields are whole numbers only ("1.5" was truncated to 1 and "1,000" read as 1), the values are checked
 * against the file with a message (they were refused without one), and the byte order and data type are kept
 * with the other values (the byte order was always reset to big endian).
 */
public class GenericBinaryDialog extends ModalDialog {

    private static final String BIG_ENDIAN = "BIG ENDIAN";
    private static final String LITTLE_ENDIAN = "LITTLE ENDIAN";

    private final boolean complex;
    private final File file;
    private final GenericBinaryParameters params;

    private final JTextField widthField = integerField();
    private final JTextField heightField = integerField();
    private final JTextField bandsField = integerField();
    private final JTextField headerBytesField = integerField();
    private final JComboBox<String> dataTypeBox;
    private final JComboBox<String> byteOrderBox = new JComboBox<>(new String[]{LITTLE_ENDIAN, BIG_ENDIAN});

    /**
     * @param file    the file to read, to check the layout against its size; null for no check
     * @param initial the values to show
     */
    public GenericBinaryDialog(final Window parent, final String helpID, final boolean complex, final File file,
                               final GenericBinaryParameters initial) {
        super(parent, complex ? "Complex Binary" : "Generic Binary", ModalDialog.ID_OK_CANCEL_HELP, helpID);
        this.complex = complex;
        this.file = file;
        this.params = initial.copy();
        dataTypeBox = new JComboBox<>(complex
                ? new String[]{ProductData.TYPESTRING_INT16, ProductData.TYPESTRING_INT32,
                ProductData.TYPESTRING_FLOAT32, ProductData.TYPESTRING_FLOAT64}
                : new String[]{ProductData.TYPESTRING_INT8, ProductData.TYPESTRING_UINT8,
                ProductData.TYPESTRING_INT16, ProductData.TYPESTRING_UINT16, ProductData.TYPESTRING_INT32,
                ProductData.TYPESTRING_UINT32, ProductData.TYPESTRING_FLOAT32, ProductData.TYPESTRING_FLOAT64});
        createUI();
    }

    private static JTextField integerField() {
        return new JTextField(10);
    }

    /**
     * The whole text as a number in [min, max]. A NumberFormat field committed the part it could parse: "1,000"
     * was 1, "1.5" 1, and 5000000000 wrapped to 705032704.
     */
    public static long parseWhole(final String label, final String text, final long min, final long max) throws IOException {
        final String t = text == null ? "" : text.trim();
        final long value;
        try {
            value = Long.parseLong(t);
        } catch (NumberFormatException e) {
            throw new IOException(label + " must be a whole number, without separators: \"" + t + "\"");
        }
        if (value < min || value > max) {
            throw new IOException(label + " must be from " + min + " to " + max + ": " + value);
        }
        return value;
    }

    /** The values entered, after OK. */
    public GenericBinaryParameters getParameters() {
        return params.copy();
    }

    private void createUI() {
        widthField.setText(String.valueOf(params.width));
        heightField.setText(String.valueOf(params.height));
        bandsField.setText(String.valueOf(params.numBands));
        headerBytesField.setText(String.valueOf(params.headerBytes));
        dataTypeBox.setSelectedItem(ProductData.getTypeString(params.dataType));
        if (dataTypeBox.getSelectedIndex() < 0) {
            dataTypeBox.setSelectedItem(complex ? ProductData.TYPESTRING_FLOAT32 : ProductData.TYPESTRING_INT16);
        }
        byteOrderBox.setSelectedItem(params.byteOrder == ByteOrder.BIG_ENDIAN ? BIG_ENDIAN : LITTLE_ENDIAN);

        final DialogUtils.ComponentListPanel contentPane = new DialogUtils.ComponentListPanel();
        contentPane.addComponent("Width:", widthField);
        contentPane.addComponent("Height:", heightField);
        if (!complex) { // one i/q pair is read: the field was shown and ignored
            contentPane.addComponent("Number Of Bands:", bandsField);
        }
        contentPane.addComponent(complex ? "Complex Data Type:" : "Data Type:", dataTypeBox);
        contentPane.addComponent("Header Bytes:", headerBytesField);
        contentPane.addComponent("Byte Order:", byteOrderBox);
        contentPane.addComponent("Interleave:", new JLabel("BSQ (band sequential)"));
        setContent(contentPane);
    }

    @Override
    protected boolean verifyUserInput() {
        final GenericBinaryParameters p;
        try {
            p = new GenericBinaryParameters(
                    (int) parseWhole("The width", widthField.getText(), 1, Integer.MAX_VALUE),
                    (int) parseWhole("The height", heightField.getText(), 1, Integer.MAX_VALUE),
                    complex ? 1 : (int) parseWhole("The number of bands", bandsField.getText(), 1, Integer.MAX_VALUE),
                    ProductData.getType((String) dataTypeBox.getSelectedItem()),
                    parseWhole("The header bytes", headerBytesField.getText(), 0, Long.MAX_VALUE),
                    BIG_ENDIAN.equals(byteOrderBox.getSelectedItem()) ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
        } catch (IOException e) {
            showErrorDialog(e.getMessage());
            return false;
        }
        try {
            if (file != null) {
                p.validate(file, complex);
            } else if (p.width <= 0 || p.height <= 0 || p.numBands <= 0 || p.headerBytes < 0) {
                throw new IOException("The width, height and number of bands must be positive, "
                        + "the header bytes 0 or more");
            }
        } catch (IOException e) {
            showErrorDialog(e.getMessage());
            return false;
        }
        params.width = p.width;
        params.height = p.height;
        params.numBands = p.numBands;
        params.dataType = p.dataType;
        params.headerBytes = p.headerBytes;
        params.byteOrder = p.byteOrder;
        return super.verifyUserInput();
    }
}
