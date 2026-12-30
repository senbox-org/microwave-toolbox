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
package eu.esa.sar.calibration.gpf.ui;

import eu.esa.sar.calibration.gpf.CalibrationOp;
import eu.esa.sar.calibration.gpf.support.S1IpfVersion;
import eu.esa.sar.commons.Sentinel1Utils;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.graphbuilder.gpf.ui.BaseOperatorUI;
import org.esa.snap.graphbuilder.gpf.ui.OperatorUIUtils;
import org.esa.snap.graphbuilder.gpf.ui.UIValidation;
import org.esa.snap.graphbuilder.rcp.utils.DialogUtils;
import org.esa.snap.rcp.util.Dialogs;
import org.esa.snap.ui.AppContext;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.io.File;
import java.util.Map;

/**
 * User interface for RangeDopplerGeocodingOp
 */
public class CalibrationOpUI extends BaseOperatorUI {

    private final JList bandList = new JList();
    private final JScrollPane bandListPane = new JScrollPane(bandList);
    private final JLabel bandListLabel = new JLabel("Source Bands:");
    private final JComboBox auxFile = new JComboBox(new String[]{CalibrationOp.LATEST_AUX,
            CalibrationOp.PRODUCT_AUX,
            CalibrationOp.EXTERNAL_AUX});

    private final JLabel auxFileLabel = new JLabel("ENVISAT Auxiliary File:");
    private final JLabel externalAuxFileLabel = new JLabel("External Auxiliary File:");
    private final JTextField externalAuxFile = new JTextField("");
    private final JButton externalAuxFileBrowseButton = new JButton("...");

    private final JCheckBox saveInComplexCheckBox = new JCheckBox("Save as complex output");
    private final JCheckBox saveInDbCheckBox = new JCheckBox("Save in dB");
    private final JCheckBox createGamma0VirtualBandCheckBox = new JCheckBox("Create gamma0 virtual band");
    private final JCheckBox createBeta0VirtualBandCheckBox = new JCheckBox("Create beta0 virtual band");

    private boolean saveInComplex = false;
    private boolean saveInDb = false;
    private boolean createGamma0VirtualBand = false;
    private boolean createBeta0VirtualBand = false;

    private final JList<String> polList = new JList<>();
    private final JScrollPane polListPane = new JScrollPane(polList);
    private final JLabel polListLabel = new JLabel("Polarisations:");
    private final JCheckBox outputSigmaBandCheckBox = new JCheckBox("Output sigma0 band");
    private final JCheckBox outputGammaBandCheckBox = new JCheckBox("Output gamma0 band");
    private final JCheckBox outputBetaBandCheckBox = new JCheckBox("Output beta0 band");
    private final JCheckBox outputDNBandCheckBox = new JCheckBox("Output DN band");
    private boolean outputSigmaBand = false;
    private boolean outputGammaBand = false;
    private boolean outputBetaBand = false;
    private boolean outputDNBand = false;

    @Override
    public JComponent CreateOpTab(String operatorName, Map<String, Object> parameterMap, AppContext appContext) {

        initializeOperatorUI(operatorName, parameterMap);
        final JComponent panel = createPanel();
        initParameters();

        auxFile.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent event) {
                final String item = (String) auxFile.getSelectedItem();
                if (item.equals(CalibrationOp.EXTERNAL_AUX)) {
                    enableExternalAuxFile(true);
                } else {
                    externalAuxFile.setText("");
                    enableExternalAuxFile(false);
                }
            }
        });
        externalAuxFile.setColumns(20);
        enableExternalAuxFile(CalibrationOp.EXTERNAL_AUX.equals(auxFile.getSelectedItem()));

        externalAuxFileBrowseButton.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                final File file = Dialogs.requestFileForOpen("External Auxiliary File", false, null, "s1tbx.calibration.aux.file");
                if (file != null) { // null when the dialog is cancelled
                    externalAuxFile.setText(file.getAbsolutePath());
                }
            }
        });

        saveInComplexCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {

                saveInComplex = (e.getStateChange() == ItemEvent.SELECTED);

                if (saveInComplex) {
                    saveInDbCheckBox.setEnabled(false);
                    createGamma0VirtualBandCheckBox.setEnabled(false);
                    createBeta0VirtualBandCheckBox.setEnabled(false);
                    saveInDbCheckBox.setSelected(false);
                    createGamma0VirtualBandCheckBox.setSelected(false);
                    createBeta0VirtualBandCheckBox.setSelected(false);

                    outputSigmaBandCheckBox.setEnabled(false);
                    outputGammaBandCheckBox.setEnabled(false);
                    outputBetaBandCheckBox.setEnabled(false);
                    outputDNBandCheckBox.setEnabled(false);
                    outputSigmaBandCheckBox.setSelected(true);
                    outputGammaBandCheckBox.setSelected(false);
                    outputBetaBandCheckBox.setSelected(false);
                    outputDNBandCheckBox.setSelected(false);

                } else {
                    saveInDbCheckBox.setEnabled(true);
                    createGamma0VirtualBandCheckBox.setEnabled(true);
                    createBeta0VirtualBandCheckBox.setEnabled(true);

                    outputSigmaBandCheckBox.setEnabled(true);
                    outputGammaBandCheckBox.setEnabled(true);
                    outputBetaBandCheckBox.setEnabled(true);
                    outputDNBandCheckBox.setEnabled(true);
                    outputSigmaBandCheckBox.setSelected(true);
                }
            }
        });

        saveInDbCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                saveInDb = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        createGamma0VirtualBandCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                createGamma0VirtualBand = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        createBeta0VirtualBandCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                createBeta0VirtualBand = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        outputSigmaBandCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                outputSigmaBand = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        outputGammaBandCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                outputGammaBand = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        outputBetaBandCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                outputBetaBand = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        outputDNBandCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                outputDNBand = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        return panel;
    }

    @Override
    public void initParameters() {

        OperatorUIUtils.initParamList(bandList, getBandNames(), (Object[])paramMap.get("sourceBands"));

        // the saved choice, or the operator's default: detected products were set to the product's file, which
        // the operator and the help do not do
        final Object savedAux = paramMap.get("auxFile");
        boolean envisat = false;
        if (sourceProducts != null) {
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProducts[0]);
            if (absRoot != null) {

                final String sampleType = absRoot.getAttributeString(AbstractMetadata.SAMPLE_TYPE, "");
                if (sampleType.equals("COMPLEX")) {
                    auxFile.removeItem(CalibrationOp.PRODUCT_AUX);
                } else if (auxFile.getItemCount() == 2) {
                    auxFile.insertItemAt(CalibrationOp.PRODUCT_AUX, 1);
                }

                final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION, "");
                envisat = mission.equals("ENVISAT");

                final boolean sentinel1 = mission.startsWith("SENTINEL-1");
                DialogUtils.enableComponents(bandListLabel, bandListPane, !sentinel1);
                saveInComplexCheckBox.setSelected(false);
                saveInComplexCheckBox.setEnabled(sampleType.equals("COMPLEX"));

                // every calibrator writes beta0 and gamma0 bands of their own since SNAP-4377: the choice was
                // offered for Sentinel-1 and BIOMASS only; the virtual bands remain for the other missions
                createGamma0VirtualBandCheckBox.setVisible(!sentinel1);
                createBeta0VirtualBandCheckBox.setVisible(!sentinel1);

                // the product's polarisations, for every mission: a selection kept from another product left
                // no band to calibrate
                OperatorUIUtils.initParamList(polList, Sentinel1Utils.getProductPolarizations(absRoot),
                        (String[]) paramMap.get("selectedPolarisations"));
                DialogUtils.enableComponents(polListLabel, polListPane, true);
            }
        } else {
            envisat = true;
        }
        if (auxFile.getItemCount() > 0) {
            auxFile.setSelectedItem(savedAux != null ? savedAux : CalibrationOp.LATEST_AUX);
        }
        auxFile.setEnabled(envisat);
        auxFileLabel.setEnabled(envisat);
        if (!envisat) {
            auxFile.setSelectedItem(CalibrationOp.LATEST_AUX);
        }

        final File extFile = (File) paramMap.get("externalAuxFile");
        externalAuxFile.setText(extFile != null ? extFile.getAbsolutePath() : "");
        enableExternalAuxFile(CalibrationOp.EXTERNAL_AUX.equals(auxFile.getSelectedItem()));

        Boolean paramVal;
        paramVal = (Boolean) paramMap.get("outputImageInComplex");
        if (paramVal != null) {
            saveInComplex = paramVal && saveInComplexCheckBox.isEnabled();
            saveInComplexCheckBox.setSelected(saveInComplex);
        }
        paramVal = (Boolean) paramMap.get("outputImageScaleInDb");
        if (paramVal != null) {
            saveInDb = paramVal;
            saveInDbCheckBox.setSelected(saveInDb);
        }
        paramVal = (Boolean) paramMap.get("createGammaBand");
        if (paramVal != null) {
            createGamma0VirtualBand = paramVal;
            createGamma0VirtualBandCheckBox.setSelected(createGamma0VirtualBand);
        }
        paramVal = (Boolean) paramMap.get("createBetaBand");
        if (paramVal != null) {
            createBeta0VirtualBand = paramVal;
            createBeta0VirtualBandCheckBox.setSelected(createBeta0VirtualBand);
        }
        paramVal = (Boolean) paramMap.get("outputSigmaBand");
        if (paramVal != null) {
            outputSigmaBand = paramVal;
            outputSigmaBandCheckBox.setSelected(outputSigmaBand);
        }
        paramVal = (Boolean) paramMap.get("outputGammaBand");
        if (paramVal != null) {
            outputGammaBand = paramVal;
            outputGammaBandCheckBox.setSelected(outputGammaBand);
        }
        paramVal = (Boolean) paramMap.get("outputBetaBand");
        if (paramVal != null) {
            outputBetaBand = paramVal;
            outputBetaBandCheckBox.setSelected(outputBetaBand);
        }
        paramVal = (Boolean) paramMap.get("outputDNBand");
        if (paramVal != null) {
            outputDNBand = paramVal;
            outputDNBandCheckBox.setSelected(outputDNBand);
        }
    }

    @Override
    public UIValidation validateParameters() {

        if (sourceProducts != null) {
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProducts[0]);
            if (absRoot != null) {
                final String mission = absRoot.getAttributeString(AbstractMetadata.MISSION, "");
                if (mission.startsWith("SENTINEL-1")) {
                    try {
                        if (S1IpfVersion.get(sourceProducts[0]) < 2.34) {
                            return new UIValidation(UIValidation.State.WARNING,
                                    "The calibration LUT for this product could be incorrect and " +
                                            "therefore the calibration result may not be reliable.");
                        }
                    } catch (RuntimeException e) {
                        // the operator reports a version it cannot read
                    }
                }
            }
        }
        if (CalibrationOp.EXTERNAL_AUX.equals(auxFile.getSelectedItem()) && externalAuxFile.getText().trim().isEmpty()) {
            return new UIValidation(UIValidation.State.ERROR, "Please select the external auxiliary file");
        }
        return new UIValidation(UIValidation.State.OK, "");
    }

    @Override
    public void updateParameters() {

        OperatorUIUtils.updateParamList(bandList, paramMap, OperatorUIUtils.SOURCE_BAND_NAMES);

        paramMap.put("auxFile", auxFile.getSelectedItem());

        // a file kept from an ENVISAT product made other missions refuse the run, and could not be removed
        final String extFileStr = externalAuxFile.getText().trim();
        if (!extFileStr.isEmpty() && CalibrationOp.EXTERNAL_AUX.equals(auxFile.getSelectedItem())) {
            paramMap.put("externalAuxFile", new File(extFileStr));
        } else {
            paramMap.remove("externalAuxFile");
        }

        paramMap.put("outputImageInComplex", saveInComplex);
        paramMap.put("outputImageScaleInDb", saveInDb && !saveInComplex);
        // complex output is sigma0 only: Beta0/Gamma0 kept from before were sent with it, and the run refused
        paramMap.put("createGammaBand", createGamma0VirtualBand && createGamma0VirtualBandCheckBox.isVisible()
                && !saveInComplex);
        paramMap.put("createBetaBand", createBeta0VirtualBand && createBeta0VirtualBandCheckBox.isVisible()
                && !saveInComplex);

        // an empty selection is every polarisation: the previous selection was kept
        OperatorUIUtils.updateParamList(polList, paramMap, "selectedPolarisations", true);
        paramMap.put("outputSigmaBand", outputSigmaBand || saveInComplex); // the band complex output holds
        paramMap.put("outputGammaBand", outputGammaBand && !saveInComplex);
        paramMap.put("outputBetaBand", outputBetaBand && !saveInComplex);
        paramMap.put("outputDNBand", outputDNBand);
    }

    private JComponent createPanel() {

        final JPanel contentPane = new JPanel(new GridBagLayout());
        final GridBagConstraints gbc = DialogUtils.createGridBagConstraints();

        DialogUtils.addComponent(contentPane, gbc, bandListLabel, bandListPane);
        DialogUtils.addComponent(contentPane, gbc, polListLabel, polListPane);

        gbc.gridx = 0;
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, auxFileLabel, auxFile);
        gbc.gridy++;
        DialogUtils.addInnerPanel(contentPane, gbc, externalAuxFileLabel, externalAuxFile,
                externalAuxFileBrowseButton);

        // one row each: the dB and sigma0 boxes shared a cell, and only one of them could be shown
        for (JCheckBox box : new JCheckBox[]{saveInComplexCheckBox, saveInDbCheckBox, outputSigmaBandCheckBox,
                outputGammaBandCheckBox, outputBetaBandCheckBox, createGamma0VirtualBandCheckBox,
                createBeta0VirtualBandCheckBox}) {
            gbc.gridx = 0;
            gbc.gridy++;
            contentPane.add(box, gbc);
        }

        DialogUtils.fillPanel(contentPane, gbc);

        DialogUtils.enableComponents(polListLabel, polListPane, false);
        outputDNBandCheckBox.setVisible(false);

        return contentPane;
    }

    private void enableExternalAuxFile(boolean flag) {
        DialogUtils.enableComponents(externalAuxFileLabel, externalAuxFile, flag);
        externalAuxFileBrowseButton.setVisible(flag);
    }
}
