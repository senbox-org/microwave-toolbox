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
package eu.esa.sar.utilities.gpf.ui;

import eu.esa.sar.utilities.gpf.UndersamplingOp;
import org.esa.snap.engine_utilities.gpf.FilterWindow;
import org.esa.snap.graphbuilder.gpf.ui.BaseOperatorUI;
import org.esa.snap.graphbuilder.gpf.ui.OperatorUIUtils;
import org.esa.snap.graphbuilder.gpf.ui.UIValidation;
import org.esa.snap.graphbuilder.rcp.utils.DialogUtils;
import org.esa.snap.ui.AppContext;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.util.Map;

/**
 * Created by IntelliJ IDEA.
 * User: lveci
 * Date: Feb 12, 2008
 * Time: 1:52:49 PM
 * To change this template use File | Settings | File Templates.
 */
public class UndersamplingOpUI extends BaseOperatorUI {

    private final JList<String> bandList = new JList();
    private final JComboBox<String> method = new JComboBox(new String[]{UndersamplingOp.SUB_SAMPLING,
            UndersamplingOp.KERNEL_FILTERING});

    private final JTextField subSamplingX = new JTextField("");
    private final JTextField subSamplingY = new JTextField("");
    /*
    private final JComboBox filterType = new JComboBox(new String[] {   UndersamplingOp.SUMMARY,
                                                                        UndersamplingOp.EDGE_DETECT,
                                                                        UndersamplingOp.EDGE_ENHANCEMENT,
                                                                        UndersamplingOp.LOW_PASS,
                                                                        UndersamplingOp.HIGH_PASS,
                                                                        UndersamplingOp.HORIZONTAL,
                                                                        UndersamplingOp.VERTICAL,
                                                                        UndersamplingOp.USER_DEFINED } );
    */
    private final JComboBox<String> filterSize = new JComboBox(new String[]{
            FilterWindow.SIZE_3x3,
            FilterWindow.SIZE_5x5,
            FilterWindow.SIZE_7x7});

    private final JComboBox<String> outputImageBy = new JComboBox(new String[]{
            UndersamplingOp.IMAGE_SIZE,
            UndersamplingOp.RATIO,
            UndersamplingOp.PIXEL_SPACING});

    private final JTextField targetImageHeight = new JTextField("");
    private final JTextField targetImageWidth = new JTextField("");
    private final JTextField widthRatio = new JTextField("");
    private final JTextField heightRatio = new JTextField("");
    private final JTextField rangeSpacing = new JTextField("");
    private final JTextField azimuthSpacing = new JTextField("");

    private final JLabel subSamplingXLabel = new JLabel("Sub-Sampling in X:");
    private final JLabel subSamplingYLabel = new JLabel("Sub-Sampling in Y:");
    //    private final JLabel filterTypeLabel = new JLabel("Filter Type:");
    private final JLabel filterSizeLabel = new JLabel("Filter Size:");
    private final JLabel targetImageHeightLabel = new JLabel("Rows:");
    private final JLabel targetImageWidthLabel = new JLabel("Columns:");
    private final JLabel widthRatioLabel = new JLabel("Width Ratio:");
    private final JLabel heightRatioLabel = new JLabel("Height Ratio:");
    private final JLabel rangeSpacingLabel = new JLabel("Range Spacing (m):");
    private final JLabel azimuthSpacingLabel = new JLabel("Azimuth Spacing (m):");
    private final JLabel outputImageByLabel = new JLabel("Output Image By:");

//    private final JLabel kernelFileLabel = new JLabel("Kernel File:");
//    private final JTextField kernelFile = new JTextField("");

    @Override
    public JComponent CreateOpTab(String operatorName, Map<String, Object> parameterMap, AppContext appContext) {

        initializeOperatorUI(operatorName, parameterMap);
        final JComponent panel = createPanel();
        initParameters();

        return new JScrollPane(panel);
    }

    @Override
    public void initParameters() {

        Object bands = paramMap.get(OperatorUIUtils.SOURCE_BAND_NAMES);
        OperatorUIUtils.initParamList(bandList, getBandNames(),
                (Object[]) (bands != null ? bands : paramMap.get("sourceBands")));

        method.setSelectedItem(value("method", UndersamplingOp.KERNEL_FILTERING));
        subSamplingX.setText(value("subSamplingX", "2"));
        subSamplingY.setText(value("subSamplingY", "2"));

//        filterType.setSelectedItem(paramMap.get("filterType"));
        filterSize.setSelectedItem(value("filterSize", FilterWindow.SIZE_3x3));
//        File kFile = (File)paramMap.get("kernelFile");
//        if(kFile != null)
//            kernelFile.setText(kFile.getAbsolutePath());

        outputImageBy.setSelectedItem(value("outputImageBy", UndersamplingOp.RATIO));
        targetImageHeight.setText(value("targetImageHeight", "1000"));
        targetImageWidth.setText(value("targetImageWidth", "1000"));
        widthRatio.setText(value("widthRatio", "0.5"));
        heightRatio.setText(value("heightRatio", "0.5"));
        rangeSpacing.setText(value("rangeSpacing", "12.5"));
        azimuthSpacing.setText(value("azimuthSpacing", "12.5"));

        updateMethod();
    }

    /** A loaded value, or the default where a graph has none: String.valueOf gave "null", which did not parse. */
    private String value(final String name, final String defaultValue) {
        final Object value = paramMap.get(name);
        return value == null ? defaultValue : String.valueOf(value);
    }

    private static Integer integer(final JTextField field) {
        try {
            return Integer.parseInt(field.getText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A number in the user's or the C locale ("0,5" or "0.5"), null when it is none. */
    private static Float decimal(final JTextField field) {
        try {
            final float value = Float.parseFloat(field.getText().trim().replace(',', '.'));
            return Float.isFinite(value) ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public UIValidation validateParameters() {
        if (UndersamplingOp.SUB_SAMPLING.equals(method.getSelectedItem())) {
            final Integer x = integer(subSamplingX), y = integer(subSamplingY);
            if (x == null || y == null || x < 1 || y < 1) {
                return new UIValidation(UIValidation.State.ERROR, "The sub-sampling must be a whole number, 1 or more");
            }
            return new UIValidation(UIValidation.State.OK, "");
        }
        final Object by = outputImageBy.getSelectedItem();
        if (UndersamplingOp.IMAGE_SIZE.equals(by)) {
            final Integer rows = integer(targetImageHeight), cols = integer(targetImageWidth);
            if (rows == null || cols == null || rows < 1 || cols < 1) {
                return new UIValidation(UIValidation.State.ERROR, "The rows and columns must be whole numbers above 0");
            }
        } else if (UndersamplingOp.RATIO.equals(by)) {
            final Float w = decimal(widthRatio), h = decimal(heightRatio);
            if (w == null || h == null || w <= 0 || w > 1 || h <= 0 || h > 1) {
                return new UIValidation(UIValidation.State.ERROR, "The ratios must be within (0, 1]");
            }
        } else {
            final Float r = decimal(rangeSpacing), a = decimal(azimuthSpacing);
            if (r == null || a == null || r <= 0 || a <= 0) {
                return new UIValidation(UIValidation.State.ERROR, "The spacings must be numbers above 0");
            }
        }
        return new UIValidation(UIValidation.State.OK, "");
    }

    private void put(final String name, final Object value) {
        if (value != null) { // a field that is not a number keeps its value; validateParameters reports it
            paramMap.put(name, value);
        }
    }

    @Override
    public void updateParameters() {

        OperatorUIUtils.updateParamList(bandList, paramMap, OperatorUIUtils.SOURCE_BAND_NAMES, true);
        paramMap.remove("sourceBands");

        paramMap.put("method", method.getSelectedItem());
        put("subSamplingX", integer(subSamplingX));
        put("subSamplingY", integer(subSamplingY));

//        paramMap.put("filterType", filterType.getSelectedItem());
        paramMap.put("filterSize", filterSize.getSelectedItem());
//        paramMap.put("kernelFile", new File(kernelFile.getText()));

        paramMap.put("outputImageBy", outputImageBy.getSelectedItem());
        put("targetImageHeight", integer(targetImageHeight));
        put("targetImageWidth", integer(targetImageWidth));
        put("widthRatio", decimal(widthRatio));
        put("heightRatio", decimal(heightRatio));
        put("rangeSpacing", decimal(rangeSpacing));
        put("azimuthSpacing", decimal(azimuthSpacing));
    }

    private JComponent createPanel() {

        final JPanel contentPane = new JPanel(new GridBagLayout());
        final GridBagConstraints gbc = DialogUtils.createGridBagConstraints();

        DialogUtils.addComponent(contentPane, gbc, "Source Bands:", new JScrollPane(bandList));

        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, "Under-Sampling Method:", method);
        method.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent event) {
                updateMethod();
            }
        });

        int savedY = ++gbc.gridy;
        DialogUtils.addComponent(contentPane, gbc, subSamplingXLabel, subSamplingX);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, subSamplingYLabel, subSamplingY);

        gbc.gridy = savedY;
        DialogUtils.addComponent(contentPane, gbc, filterSizeLabel, filterSize);
        /*
        contentPane.add(filterTypeLabel, gbc);
        gbc.gridx = 1;
        contentPane.add(filterType, gbc);
        filterType.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent event) {
                String item = (String)filterType.getSelectedItem();
                if(item.equals(UndersamplingOp.USER_DEFINED)) {
                    DialogUtils.enableComponents(kernelFileLabel, kernelFile, true);
                    DialogUtils.enableComponents(filterSizeLabel, filterSize, false);
                } else {
                    DialogUtils.enableComponents(kernelFileLabel, kernelFile, false);
                    DialogUtils.enableComponents(filterSizeLabel, filterSize, true);
                }
            }
        });

        savedY = ++gbc.gridy;
        gbc.gridx = 0;
        */
        enableKernelFiltering(false);
        /*
        gbc.gridy = savedY;
        DialogUtils.addComponent(contentPane, gbc, kernelFileLabel, kernelFile);
        DialogUtils.enableComponents(kernelFileLabel, kernelFile, false);
        */
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, outputImageByLabel, outputImageBy);
        outputImageBy.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent event) {
                updateOutputImageBy(true);
            }
        });

        savedY = ++gbc.gridy;
        DialogUtils.addComponent(contentPane, gbc, targetImageHeightLabel, targetImageHeight);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, targetImageWidthLabel, targetImageWidth);

        gbc.gridy = savedY;
        DialogUtils.addComponent(contentPane, gbc, widthRatioLabel, widthRatio);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, heightRatioLabel, heightRatio);

        gbc.gridy = savedY;
        DialogUtils.addComponent(contentPane, gbc, rangeSpacingLabel, rangeSpacing);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, azimuthSpacingLabel, azimuthSpacing);

        DialogUtils.fillPanel(contentPane, gbc);

        return contentPane;
    }

    private void enableSubSampling(boolean flag) {
        DialogUtils.enableComponents(subSamplingXLabel, subSamplingX, flag);
        DialogUtils.enableComponents(subSamplingYLabel, subSamplingY, flag);
    }

    private void enableKernelFiltering(boolean flag) {
//        DialogUtils.enableComponents(filterTypeLabel, filterType, flag);
        DialogUtils.enableComponents(filterSizeLabel, filterSize, flag);
//        if(!flag)
//            DialogUtils.enableComponents(kernelFileLabel, kernelFile, flag);
    }

    private void enableRowColumn(boolean flag) {
        DialogUtils.enableComponents(targetImageWidthLabel, targetImageWidth, flag);
        DialogUtils.enableComponents(targetImageHeightLabel, targetImageHeight, flag);
    }

    private void enableRatio(boolean flag) {
        DialogUtils.enableComponents(widthRatioLabel, widthRatio, flag);
        DialogUtils.enableComponents(heightRatioLabel, heightRatio, flag);
    }

    private void enablePixelSpacing(boolean flag) {
        DialogUtils.enableComponents(rangeSpacingLabel, rangeSpacing, flag);
        DialogUtils.enableComponents(azimuthSpacingLabel, azimuthSpacing, flag);
    }

    private void updateMethod() {
        final String item = (String) method.getSelectedItem();
        if (UndersamplingOp.SUB_SAMPLING.equals(item)) {
            enableKernelFiltering(false);
            enableSubSampling(true);
            updateOutputImageBy(false);
        } else {
            enableKernelFiltering(true);
            enableSubSampling(false);
            updateOutputImageBy(true);
        }
    }

    private void updateOutputImageBy(boolean show) {
        if (show) {
            outputImageBy.setVisible(true);
            outputImageByLabel.setVisible(true);

            String item = (String) outputImageBy.getSelectedItem();
            switch (item == null ? UndersamplingOp.RATIO : item) {
                case UndersamplingOp.IMAGE_SIZE:
                    enableRowColumn(true);
                    enableRatio(false);
                    enablePixelSpacing(false);
                    break;
                case UndersamplingOp.RATIO:
                    enableRowColumn(false);
                    enableRatio(true);
                    enablePixelSpacing(false);
                    break;
                default:
                    enableRowColumn(false);
                    enableRatio(false);
                    enablePixelSpacing(true);
                    break;
            }
        } else {
            outputImageBy.setVisible(false);
            outputImageByLabel.setVisible(false);
            enableRowColumn(false);
            enableRatio(false);
            enablePixelSpacing(false);
        }
    }
}
