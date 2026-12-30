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
package eu.esa.microwave.dat.toolviews.Projects;

import eu.esa.microwave.dat.dialogs.ProductSetDialog;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.util.ProductFunctions;
import org.esa.snap.rcp.util.Dialogs;
import org.jdom2.Content;
import org.jdom2.Document;
import org.jdom2.Element;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A named list of products, saved as an XML file of the project's ProductSets folder.
 */
public final class ProductSet {

    private List<File> fileList = new ArrayList<>(10);
    /** The file the set was loaded from or last saved to; null for a new set. */
    private File savedFile;
    private File productSetFile;
    private final File productSetFolder;
    private String name;

    ProductSet(final File path) {
        productSetFolder = path.getParentFile();
        setName(path.getName());
    }

    /** A new set of the folder with a name no set has: "ProductSet" + (count + 1) named an existing one. */
    static ProductSet createNew(final File folder) {
        int i = 1;
        File file;
        do {
            file = new File(folder, "ProductSet" + i++ + ".xml");
        } while (file.exists());
        return new ProductSet(file);
    }

    public File[] getFileList() {
        return fileList.toArray(new File[0]);
    }

    public void setFileList(final File[] inFileList) {
        fileList.clear();
        fileList.addAll(Arrays.asList(inFileList));
    }

    public File getFile() {
        return productSetFile;
    }

    boolean addProduct(final File file) {
        if (ProductFunctions.isValidProduct(file)) {
            fileList.add(file);
            return true;
        }
        return false;
    }

    /**
     * Names the set. The file of the old name is removed when the set is saved under the new one: it was deleted
     * here, before the save, so a failed save lost the set.
     *
     * @throws IllegalArgumentException for a name that is not a plain file name
     */
    public void setName(String newName) {
        String n = ProjectXml.checkName(newName);
        if (!n.toLowerCase().endsWith(".xml"))
            n += ".xml";
        name = n;
        productSetFile = new File(productSetFolder, name);
    }

    public String getName() {
        return name;
    }

    /** True when saving would replace another set: a new set, or a rename, overwrote it without a warning. */
    public boolean wouldOverwrite() {
        return productSetFile.exists() && !productSetFile.equals(savedFile);
    }

    public void Save() throws IOException {
        final Element root = new Element("ProjectSet");
        final Document doc = new Document(root);
        for (File file : fileList) {
            final Element fileElem = new Element("product");
            // relative to the project (the folder above ProductSets): a copied project kept the original's paths
            fileElem.setAttribute("path", ProjectXml.toStoredPath(file, baseFolder(productSetFile)));
            root.addContent(fileElem);
        }
        ProjectXml.save(doc, productSetFile);
        if (savedFile != null && !savedFile.equals(productSetFile)) {
            Files.deleteIfExists(savedFile.toPath()); // renamed: only now that the new file is written
        }
        savedFile = productSetFile;
    }

    /** Loads the list; an unreadable file is an error, not an empty list that OK then wrote over the file. */
    void Load(final File file) throws IOException {
        if (!file.exists())
            throw new IOException(file + " does not exist");
        final Document doc = ProjectXml.load(file);

        final List<File> files = new ArrayList<>(10);
        for (Content aChild : doc.getRootElement().getContent()) {
            if (aChild instanceof Element && ((Element) aChild).getName().equals("product")) {
                final String path = ((Element) aChild).getAttributeValue("path");
                if (path == null || path.trim().isEmpty()) {
                    SystemUtils.LOG.warning(file.getName() + ": a product without a path is skipped");
                } else {
                    files.add(ProjectXml.fromStoredPath(path.trim(), baseFolder(file)));
                }
            }
        }
        fileList = files;
        savedFile = file;
    }

    private static ProductSet loadOrShowError(final File file) {
        final ProductSet prodSet = new ProductSet(file);
        try {
            prodSet.Load(file);
            return prodSet;
        } catch (IOException e) {
            Dialogs.showError("Unable to load the product set " + file.getName() + ": " + e.getMessage());
            return null;
        }
    }

    public static void OpenProductSet(File file) {
        final ProductSet prodSet = loadOrShowError(file);
        if (prodSet != null) {
            ProductSetDialog.open("ProductSet", prodSet, null);
        }
    }

    public static void AddProduct(File productSetFile, File inputFile) {
        final ProductSet prodSet = loadOrShowError(productSetFile);
        if (prodSet != null && prodSet.addProduct(inputFile)) {
            ProductSetDialog.open("ProductSet", prodSet, null);
        }
    }

    /** Adds the products to the set and opens it; false when none of them is a product. */
    public static boolean AddProducts(File productSetFile, java.util.List<File> inputFiles) {
        final ProductSet prodSet = loadOrShowError(productSetFile);
        if (prodSet == null) {
            return false;
        }
        boolean added = false;
        for (File f : inputFiles) {
            added |= prodSet.addProduct(f);
        }
        if (added) {
            ProductSetDialog.open("ProductSet", prodSet, null);
        }
        return added;
    }

    public static String GetListAsString(File productSetFile) {
        final ProductSet prodSet = new ProductSet(productSetFile);
        try {
            prodSet.Load(productSetFile);
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to load the product set " + productSetFile + ": " + e.getMessage());
            return "";
        }
        final StringBuilder listStr = new StringBuilder(256);
        for (File file : prodSet.getFileList()) {
            listStr.append(file.getAbsolutePath());
            listStr.append('\n');
        }
        return listStr.toString();
    }

    /** The folder paths are stored relative to: the one above the set's folder (the project). */
    private static File baseFolder(final File setFile) {
        final File folder = setFile.getAbsoluteFile().getParentFile();
        return folder == null ? null : folder.getParentFile();
    }
}
