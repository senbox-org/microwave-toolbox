/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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

import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.SnapFileFilter;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.rcp.actions.file.ProductFileChooser;
import org.esa.snap.rcp.actions.file.ProductOpener;
import org.esa.snap.rcp.util.Dialogs;

import javax.swing.*;
import java.awt.event.ActionEvent;
import java.io.File;
import java.io.IOException;
import java.text.MessageFormat;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.logging.Level;
import java.util.prefs.Preferences;

/**
 * Generic configurable action for importing data products with parameters.
 *
 * @author Luis Veci
 */
public class ImportParameterizedProductAction extends AbstractAction {

    protected static final Set<String> KNOWN_KEYS = new HashSet<>(Arrays.asList("displayName", "formatName",
                                                                                "useAllFileFilter", "helpId"));

    public static ImportParameterizedProductAction create(Map<String, Object> properties) {
        ImportParameterizedProductAction action = new ImportParameterizedProductAction();
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            if (KNOWN_KEYS.contains(entry.getKey())) {
                action.putValue(entry.getKey(), entry.getValue());
            }
        }
        return action;
    }

    public String getPropertyString(final String key) {
        Object value = getValue(key);
        if (value instanceof String) {
            return (String) value;
        }
        return null;
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        openProduct();
    }

    private boolean openProduct() {
        final String formatName = getPropertyString("formatName");
        final ProductReader probe = formatName == null ? null : ProductIO.getProductReader(formatName);
        if (probe == null) { // a null pointer
            Dialogs.showError("Import", "No reader for the format " + formatName);
            return false;
        }

        final Preferences preferences = SnapApp.getDefault().getPreferences();
        final String userHomePath = SystemUtils.getUserHomeDir().getAbsolutePath();
        final ProductFileChooser fc = new ProductFileChooser(
                new File(preferences.get(ProductOpener.PREFERENCES_KEY_LAST_PRODUCT_DIR, userHomePath)));
        // the subset dialog read the file with any reader that took it (ProductIO auto-detection), not this one
        fc.setSubsetEnabled(false);
        fc.setDialogTitle("Import " + formatName);
        final SnapFileFilter filter = probe.getReaderPlugIn().getProductFileFilter();
        if (filter != null) {
            fc.addChoosableFileFilter(filter);
        }
        final Object useAll = getValue("useAllFileFilter"); // set in layer.xml and not read
        fc.setAcceptAllFileFilterUsed(!(useAll instanceof Boolean) || (Boolean) useAll);
        if (filter != null && !fc.isAcceptAllFileFilterUsed()) {
            fc.setFileFilter(filter);
        }
        fc.setMultiSelectionEnabled(true);
        fc.setFileSelectionMode(JFileChooser.FILES_ONLY);

        if (fc.showOpenDialog(SnapApp.getDefault().getMainFrame()) != JFileChooser.APPROVE_OPTION) {
            return false;
        }
        final File[] files = fc.getSelectedFiles();
        if (files == null || files.length == 0) {
            return false;
        }
        final File currentDirectory = fc.getCurrentDirectory();
        if (currentDirectory != null) {
            preferences.put(ProductOpener.PREFERENCES_KEY_LAST_PRODUCT_DIR, currentDirectory.toString());
        }

        for (File file : files) {
            openProduct(file, formatName);
        }
        return true;
    }

    /**
     * Asks for the layout here, on the event dispatch thread, and reads in the background: the product was read on
     * the EDT, a cancel showed the error "Import Canceled", and a runtime exception went to the EDT.
     */
    private static void openProduct(final File file, final String formatName) {
        final Product opened = findOpenedProduct(file);
        if (opened != null) {
            Dialogs.showInformation("Import", "The product is open already: " + opened.getDisplayName(), null);
            return;
        }
        final ProductReader reader = ProductIO.getProductReader(formatName);
        if (reader instanceof GenericReader && GenericBinaryParameters.sidecarOf(file) == null) {
            final GenericReader genericReader = (GenericReader) reader;
            final GenericBinaryParameters params;
            try {
                params = GenericReader.askParameters(file, genericReader.isComplex(), genericReader.getHelpId(),
                        genericReader.getPreferencesPrefix());
            } catch (IOException e) {
                Dialogs.showError("Import", e.getMessage());
                return;
            }
            if (params == null) {
                return; // cancelled
            }
            genericReader.setParameters(params);
        }

        SnapApp.getDefault().setStatusBarMessage(MessageFormat.format("Reading product ''{0}''...", file.getName()));
        new SwingWorker<Product, Void>() {
            @Override
            protected Product doInBackground() throws Exception {
                return reader.readProductNodes(file, null);
            }

            @Override
            protected void done() {
                SnapApp.getDefault().setStatusBarMessage("");
                try {
                    final Product product = get();
                    if (product == null) {
                        Dialogs.showError("Import", String.format("File '%s' can not be opened.", file));
                    } else {
                        SnapApp.getDefault().getProductManager().addProduct(product);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    final Throwable cause = e.getCause() == null ? e : e.getCause();
                    SystemUtils.LOG.log(Level.WARNING, "Import of " + file + " failed", cause);
                    Dialogs.showError("Import", "Cannot read " + file.getName() + ": " + cause.getMessage());
                }
            }
        }.execute();
    }

    private static Product findOpenedProduct(final File file) {
        for (Product product : SnapApp.getDefault().getProductManager().getProducts()) {
            if (file.equals(product.getFileLocation())) {
                return product;
            }
        }
        return null;
    }
}
