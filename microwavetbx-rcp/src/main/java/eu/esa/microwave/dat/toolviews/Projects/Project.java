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

import com.bc.ceres.core.SubProgressMonitor;
import com.bc.ceres.swing.progress.ProgressMonitorSwingWorker;
import eu.esa.microwave.dat.dialogs.ProductSetDialog;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.dimap.DimapProductConstants;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductManager;
import org.esa.snap.core.datamodel.ProductNodeList;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.core.util.io.SnapFileFilter;
import org.esa.snap.engine_utilities.gpf.CommonReaders;
import org.esa.snap.engine_utilities.util.ProductFunctions;
import org.esa.snap.engine_utilities.util.ResourceUtils;
import org.esa.snap.graphbuilder.rcp.dialogs.GraphBuilderDialog;
import org.esa.snap.graphbuilder.rcp.dialogs.PromptDialog;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.rcp.actions.file.OpenProductAction;
import org.esa.snap.rcp.actions.file.SaveProductAsAction;
import org.esa.snap.rcp.session.OpenSessionAction;
import org.esa.snap.rcp.session.SaveSessionAction;
import org.esa.snap.rcp.util.Dialogs;
import org.esa.snap.ui.ModelessDialog;
import org.esa.snap.ui.NewProductDialog;
import org.esa.snap.ui.product.ProductSubsetDialog;
import org.jdom2.Content;
import org.jdom2.Document;
import org.jdom2.Element;
import org.openide.windows.TopComponent;
import org.openide.windows.WindowManager;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Observable;
import java.util.StringTokenizer;
import java.util.concurrent.ExecutionException;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A Project helps to organize your data by storing all your work in one folder.
 * <p>
 * The project's state is changed on the event dispatch thread only: the refresh timer is a Swing timer, and the
 * background work (reading, writing, copying) hands its results back to the EDT.
 * User: lveci
 * Date: Jan 23, 2008
 */
public class Project extends Observable {

    private final static Project _instance = new Project();
    private final List<Listener> listeners = new ArrayList<>();

    private File projectFolder = null;
    private File projectFile = null;
    private ProductManager.Listener productManagerListener = null;
    private ProjectSubFolder projectSubFolders = null;
    private final static boolean SAVE_PROJECT = true;
    /**
     * Scans the project folders for outside changes, on the event dispatch thread. A java.util.Timer did it on its
     * own thread, beside the EDT and on the same lists, and died at the first exception (New and Load Project then
     * failed until a restart).
     */
    private javax.swing.Timer updateTimer = null;

    private final static SnapFileFilter projectFileFilter = new SnapFileFilter("Project", new String[]{".xml"}, "SNAP project files");
    private final static String LAST_PROJECT_DIR_KEY = "snap.lastProjectDir";

    /**
     * @return The unique instance of this class.
     */
    public static Project instance() {
        return _instance;
    }

    /**
     * Tells the tree and the actions, on the EDT, and with saveProject writes the project file. The session is
     * written only by Save Project: at every change it could ask to save each unsaved product.
     */
    void notifyEvent(boolean saveProject) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> notifyEvent(saveProject));
            return;
        }
        if (saveProject)
            saveProjectFile();

        setChanged();
        notifyObservers();
        clearChanged();

        for (Listener listener : listeners.toArray(new Listener[0])) {
            listener.projectChanged();
        }
    }

    private static void showProjectsView() {
        SwingUtilities.invokeLater(() -> {
            final TopComponent window = WindowManager.getDefault().findTopComponent("ProjectsToolView");
            if (window != null) {
                window.open();
                window.requestActive();
            }
        });
    }

    /** Asks for a name and makes the project in a folder of that name. Returns true when it was made. */
    public boolean CreateNewProject() {
        // a save dialog: the open dialog asked for an existing file
        final File file = Dialogs.requestFileForSave("Create Project", false, projectFileFilter, ".xml",
                "NewProject", null, LAST_PROJECT_DIR_KEY);
        if (file == null) {
            return false;
        }
        String prjName = file.getName();
        if (!prjName.toLowerCase().endsWith(".xml")) {
            prjName += ".xml";
        }
        final String folderName = FileUtils.getFilenameWithoutExtension(prjName);
        final File prjFolder = new File(file.getParentFile(), folderName);
        final File newProjectFile = new File(prjFolder, prjName);
        if (newProjectFile.exists()) { // checked before the folder is made
            Dialogs.showError("Project already exists!", "A project with the given name " + prjName
                    + " already exists in this directory.");
            return false;
        }
        if (!prjFolder.exists() && !prjFolder.mkdirs()) {
            Dialogs.showError("Unable to create the project folder " + prjFolder);
            return false;
        }
        showProjectsView();
        initProject(newProjectFile);
        addExistingOpenedProducts();
        notifyEvent(SAVE_PROJECT);
        return true;
    }

    private void addExistingOpenedProducts() {
        final ProductManager prodman = SnapApp.getDefault().getProductManager();
        final int numProducts = prodman.getProductCount();
        for (int i = 0; i < numProducts; ++i) {
            addProductLink(prodman.getProduct(i));
        }
    }

    /**
     * The files found not to be products, with their modification time: each was probed again by every reader
     * plug-in at every scan, every 5 s, on the EDT. Changed only on the EDT.
     */
    private static final java.util.Map<File, Long> NOT_PRODUCTS = new java.util.HashMap<>();

    private static boolean isProduct(final File f) {
        final long modified = f.lastModified();
        final Long known = NOT_PRODUCTS.get(f);
        if (known != null && known == modified) {
            return false;
        }
        final boolean valid = ProductFunctions.isValidProduct(f);
        if (valid) {
            NOT_PRODUCTS.remove(f);
        } else {
            NOT_PRODUCTS.put(f, modified);
        }
        return valid;
    }

    private static boolean findSubFolders(final File currentFolder, final ProjectSubFolder projSubFolder) {
        final File[] files = currentFolder.listFiles();
        boolean hasProducts = false;
        if (files == null) return false;

        for (File f : files) {
            if (f.isDirectory() && Files.isSymbolicLink(f.toPath())) {
                continue; // a link or junction may lead out of the project, or into a loop
            }
            if (f.isDirectory()) {
                if (f.getName().endsWith(DimapProductConstants.DIMAP_DATA_DIRECTORY_EXTENSION)) {
                    continue;
                }
                if (projSubFolder.getFolderType() == ProjectSubFolder.FolderType.PRODUCT && isProductFolder(f)) {
                    // an unpacked product (.SAFE): one product, not a folder tree of its parts
                    if (!projSubFolder.containsOwnFile(f)) {
                        projSubFolder.addFile(new ProjectFile(f, f.getName()));
                        hasProducts = true;
                    }
                    continue;
                }
                final ProjectSubFolder newProjFolder;
                try {
                    newProjFolder = projSubFolder.addSubFolder(f.getName());
                } catch (IllegalArgumentException e) {
                    continue; // a name the project cannot hold
                }
                if (findSubFolders(f, newProjFolder))
                    hasProducts = true;
            } else if (!projSubFolder.containsOwnFile(f)) {
                boolean found = false;
                final ProjectSubFolder.FolderType folderType = projSubFolder.getFolderType();
                if (folderType == ProjectSubFolder.FolderType.PRODUCT) {
                    found = isProduct(f);
                } else if (folderType == ProjectSubFolder.FolderType.PRODUCTSET ||
                        folderType == ProjectSubFolder.FolderType.GRAPH) {
                    found = f.getName().toLowerCase().endsWith(".xml");
                }

                if (found) {
                    hasProducts = true;
                    // addFile sets the type: setting it again read every graph twice
                    projSubFolder.addFile(new ProjectFile(f, f.getName()));
                }
            }
        }
        return hasProducts;
    }

    private static boolean isProductFolder(final File dir) {
        final String n = dir.getName().toUpperCase(Locale.ROOT);
        return n.endsWith(".SAFE") || n.endsWith(".SEN3") || n.endsWith(".ZARR");
    }

    public File getProjectFolder() {
        return projectFolder;
    }

    public File getProjectFile() {
        return projectFile;
    }

    String getProjectName() {
        final String name = projectFile.getName();
        if (name.endsWith(".xml"))
            return name.substring(0, name.length() - 4);
        return name;
    }

    protected void initProject(final File file) {
        if (productManagerListener == null && SnapApp.getDefault() != null) {
            productManagerListener = new ProductManager.Listener() {
                @Override
                public void productAdded(ProductManager.Event event) {
                    // a session restore adds its products from a worker thread: the tree was changed there,
                    // beside the timer and the view on the EDT
                    final Product product = event.getProduct();
                    SwingUtilities.invokeLater(() -> {
                        if (projectSubFolders == null) return;
                        addProductLink(product);
                        notifyEvent(SAVE_PROJECT);
                    });
                }

                @Override
                public void productRemoved(ProductManager.Event event) {
                }
            };
            SnapApp.getDefault().getProductManager().addListener(productManagerListener);
        }

        projectFile = file;
        projectFolder = file.getAbsoluteFile().getParentFile();
        NOT_PRODUCTS.clear();

        projectSubFolders = new ProjectSubFolder(projectFolder, getProjectName(), false,
                                                 ProjectSubFolder.FolderType.ROOT);
        projectSubFolders.setRemoveable(false);

        final ProjectSubFolder productSetsFolder = new ProjectSubFolder(
                new File(projectFolder, "ProductSets"), "ProductSets", true, ProjectSubFolder.FolderType.PRODUCTSET);
        projectSubFolders.addSubFolder(productSetsFolder);
        productSetsFolder.setRemoveable(false);

        final ProjectSubFolder graphsFolder = new ProjectSubFolder(
                new File(projectFolder, "Graphs"), "Graphs", true, ProjectSubFolder.FolderType.GRAPH);
        projectSubFolders.addSubFolder(graphsFolder);
        graphsFolder.setRemoveable(false);

        final ProjectSubFolder productLinksFolder = projectSubFolders.addSubFolder("External Product Links");
        productLinksFolder.setRemoveable(false);
        productLinksFolder.setFolderType(ProjectSubFolder.FolderType.PRODUCT);

        final ProjectSubFolder importedFolder = new ProjectSubFolder(
                new File(projectFolder, "Imported Products"), "Imported Products", true,
                ProjectSubFolder.FolderType.PRODUCT);
        projectSubFolders.addSubFolder(importedFolder);
        importedFolder.setRemoveable(false);

        final ProjectSubFolder processedFolder = new ProjectSubFolder(
                new File(projectFolder, "Processed Products"), "Processed Products", true,
                ProjectSubFolder.FolderType.PRODUCT);
        projectSubFolders.addSubFolder(processedFolder);
        processedFolder.setRemoveable(false);

        refreshProjectTree();

        final String[] defaultFolders = getDefaultProjectFolders();
        for (String folderName : defaultFolders) {
            try {
                final ProjectSubFolder newFolder = processedFolder.addSubFolder(folderName);
                newFolder.setCreatedByUser(true);
            } catch (IllegalArgumentException e) {
                SystemUtils.LOG.warning("Default project folder skipped: " + e.getMessage());
            }
        }

        if (SnapApp.getDefault() != null) {
            SnapApp.getDefault().getPreferences().put(
                    SaveProductAsAction.PREFERENCES_KEY_LAST_PRODUCT_DIR, processedFolder.getPath().getAbsolutePath());
        }

        // start refresh timer for any outside changes to project folder
        startUpdateTimer();
    }

    private static String[] getDefaultProjectFolders() {
        String defaultProjectFolders = System.getProperty("defaultProjectFolders");
        if (defaultProjectFolders == null) {
            defaultProjectFolders = "Calibrated Products, Coregistered Products, Orthorectified Products";
        }

        final List<String> folderNames = new ArrayList<>(5);
        final StringTokenizer st = new StringTokenizer(defaultProjectFolders, ",");
        int length = st.countTokens();
        for (int i = 0; i < length; i++) {
            folderNames.add(st.nextToken().trim());
        }
        return folderNames.toArray(new String[0]);
    }

    private void startUpdateTimer() {
        stopUpdateTimer();
        updateTimer = new javax.swing.Timer(5000, e -> {
            try {
                if (IsProjectOpen() && refreshProjectTree()) {
                    notifyEvent(SAVE_PROJECT);
                }
            } catch (RuntimeException ex) {
                SystemUtils.LOG.log(Level.WARNING, "Project refresh failed", ex);
            }
        });
        updateTimer.setInitialDelay(2000);
        updateTimer.setCoalesce(true);
        updateTimer.start();
    }

    private void stopUpdateTimer() {
        if (updateTimer != null) {
            updateTimer.stop();
            updateTimer = null;
        }
    }

    /** For tests: true while the refresh timer runs. */
    boolean isUpdateTimerRunning() {
        return updateTimer != null && updateTimer.isRunning();
    }

    private void addProductLink(final Product product) {
        final File productFile = product.getFileLocation();
        if (productFile == null || projectSubFolders == null)
            return;
        if (projectSubFolders.containsFile(productFile))
            return;

        // a product written into the project shows by a scan; for one outside it the scan was for nothing
        if (productFile.getAbsoluteFile().toPath().startsWith(projectFolder.getAbsoluteFile().toPath())) {
            refreshProjectTree();
            if (projectSubFolders.containsFile(productFile))
                return;
        }

        final ProjectSubFolder productLinksFolder = projectSubFolders.addSubFolder("External Product Links");
        ProjectSubFolder destFolder = productLinksFolder;
        // a product with a file and no reader (a subset, a product being written) was a null pointer
        final ProductReader reader = product.getProductReader();
        final String[] formats = reader == null || reader.getReaderPlugIn() == null ? new String[0]
                : reader.getReaderPlugIn().getFormatNames();
        if (formats.length > 0) {
            try {
                destFolder = productLinksFolder.addSubFolder(formats[0]);
            } catch (IllegalArgumentException e) {
                destFolder = productLinksFolder; // a format name with a / in it
            }
        }

        final ProjectFile newFile = new ProjectFile(productFile, product.getName());
        destFolder.addFile(newFile);
    }

    public boolean refreshProjectTree() {
        if (projectSubFolders == null) {
            return false;
        }
        boolean found = false;
        // every physical folder of the root: a folder the user made there was deleted by Remove Folder but never
        // scanned, so what was put in it never showed
        for (ProjectSubFolder folder : projectSubFolders.getSubFolders().toArray(new ProjectSubFolder[0])) {
            if (!folder.isPhysical()) {
                continue;
            }
            if (findSubFolders(folder.getPath(), folder))
                found = true;
            if (pruneNonExistantFiles(folder))
                found = true; // a file deleted outside: the tree and the project file change too
        }
        return found;
    }

    private static boolean pruneNonExistantFiles(final ProjectSubFolder projSubFolder) {
        boolean removed = false;
        final ProjectFile[] fileList = projSubFolder.getFileList().toArray(new ProjectFile[0]);
        for (ProjectFile projFile : fileList) {
            final File f = projFile.getFile();
            if (!f.exists() || f.getName().endsWith(DimapProductConstants.DIMAP_DATA_DIRECTORY_EXTENSION)) {
                projSubFolder.removeFile(f);
                removed = true;
            }
        }
        for (ProjectSubFolder subFolder : projSubFolder.getSubFolders()) {
            if (pruneNonExistantFiles(subFolder))
                removed = true;
        }
        return removed;
    }

    public void createNewFolder(final ProjectSubFolder subFolder) {
        final PromptDialog dlg = new PromptDialog("New Folder", "Name", "", PromptDialog.TYPE.TEXTFIELD);
        dlg.show();
        if (dlg.IsOK()) {
            try {
                final String name = ProjectXml.checkName(dlg.getValue("Name"));
                if (subFolder.findFolder(name) != null) {
                    Dialogs.showError("A folder " + name + " exists already");
                    return;
                }
                if ((subFolder == projectSubFolders || subFolder.isPhysical())
                        && new File(subFolder.getPath(), name).isFile()) {
                    // the folder was the file, and Remove Folder deleted it
                    Dialogs.showError("A file " + name + " exists already in " + subFolder.getName());
                    return;
                }
                final ProjectSubFolder newFolder = subFolder.addSubFolder(name);
                newFolder.setCreatedByUser(true);
                if (subFolder == projectSubFolders || subFolder.isPhysical())
                    newFolder.setPhysical(true);
                notifyEvent(SAVE_PROJECT);
            } catch (Exception ex) {
                Dialogs.showError(ex.getMessage());
            }
        }
    }

    /**
     * Opens a new product set; it is added to the tree when it is saved. The dialog is modeless: IsOK() was tested
     * just after show(), so the set was added only by the next scan, and its default name ("ProductSet" + count + 1)
     * could be that of an existing set, overwritten without a warning.
     */
    public void createNewProductSet(final ProjectSubFolder subFolder) {
        final ProductSet prodSet = ProductSet.createNew(subFolder.getPath());
        ProductSetDialog.open("New ProductSet", prodSet, () -> {
            refreshProjectTree();
            notifyEvent(SAVE_PROJECT);
        });
    }

    public static void createNewGraph(final ProjectSubFolder subFolder) {
        final ModelessDialog dialog = new GraphBuilderDialog(SnapApp.getDefault().getAppContext(), "Graph Builder", "graph_builder");
        dialog.show();
    }

    public static void openFile(final ProjectSubFolder parentFolder, final File file) {
        if (!file.exists()) {
            Dialogs.showError(file + " does not exist (moved or deleted)");
            return;
        }
        if (parentFolder.getFolderType() == ProjectSubFolder.FolderType.PRODUCTSET) {
            ProductSet.OpenProductSet(file);
        } else if (parentFolder.getFolderType() == ProjectSubFolder.FolderType.GRAPH) {
            final GraphBuilderDialog dialog = new GraphBuilderDialog(SnapApp.getDefault().getAppContext(), "Graph Builder", "graph_builder");
            dialog.show();
            dialog.loadGraph(file);
        } else if (parentFolder.getFolderType() == ProjectSubFolder.FolderType.PRODUCT) {

            final OpenProductAction open = new OpenProductAction();
            open.setFile(file);
            open.execute();
        }
    }

    public static void openSubset(final ProjectSubFolder parentFolder, final File prodFile) {
        Product product = null;
        try {
            product = CommonReaders.readProduct(prodFile);
            if (product != null) {
                final Product subsetProduct = getProductSubset(product);
                if (subsetProduct != null) {
                    // the subset reads from the product: it stays open with it
                    SnapApp.getDefault().getProductManager().addProduct(subsetProduct);
                    product = null;
                }
            }
        } catch (Exception e) {
            Dialogs.showError(e.getMessage());
        } finally {
            if (product != null) { // cancelled or failed: the product read for it was left open
                product.dispose();
            }
        }
    }

    public void importSubset(final ProjectSubFolder parentFolder, final File prodFile) {
        final ProductReader reader = ProductIO.getProductReaderForInput(prodFile);
        if (reader == null) {
            Dialogs.showError("No reader found for " + prodFile.getName());
            return;
        }
        final ProjectSubFolder importedFolder = projectSubFolders.findFolder("Imported Products");
        Product product = null;
        try {
            product = reader.readProductNodes(prodFile, null);
            final Product subsetProduct = getProductSubset(product);
            if (subsetProduct != null) {
                final File destFile = new File(importedFolder.getPath(), subsetProduct.getName());
                if (dimapExists(destFile)) {
                    subsetProduct.dispose();
                    Dialogs.showError(subsetProduct.getName() + " exists already in " + importedFolder.getName());
                    return;
                }
                writeProduct(subsetProduct, product, destFile);
                product = null; // disposed by the writer
            }
        } catch (Exception e) {
            Dialogs.showError("Unable to import product:" + e.getMessage());
        } finally {
            if (product != null) { // the product read for the subset was left open
                product.dispose();
            }
        }
    }

    private static Product getProductSubset(final Product product) {
        if (product != null) {
            final Frame mainFrame = SnapApp.getDefault().getMainFrame();
            final ProductSubsetDialog productSubsetDialog = new ProductSubsetDialog(mainFrame, product);
            if (productSubsetDialog.show() == ProductSubsetDialog.ID_OK) {
                final ProductNodeList<Product> products = new ProductNodeList<>();
                products.add(product);
                final NewProductDialog newProductDialog = new NewProductDialog(mainFrame, products, 0, true);
                newProductDialog.setSubsetDef(productSubsetDialog.getProductSubsetDef());
                if (newProductDialog.show() == NewProductDialog.ID_OK) {
                    final Product subsetProduct = newProductDialog.getResultProduct();
                    if (subsetProduct == null || newProductDialog.getException() != null) {
                        Dialogs.showError("The product subset could not be created:\n" +
                                (newProductDialog.getException() == null ? "no product"
                                        : newProductDialog.getException().getMessage()));
                    } else {
                        return subsetProduct;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Writes the products as DIMAP into Imported Products, in the background. Each product read is disposed (they
     * were left open), and the failures are reported once, at the end, from the EDT (an error dialog was shown from
     * the worker thread for each). The tree is refreshed when the import is done, not when it starts.
     */
    private class ImportProducts extends ProgressMonitorSwingWorker<List<String>, Void> {
        final File[] productFilesToOpen;
        final ProjectSubFolder importedFolder;

        ImportProducts(final File[] productFilesToOpen, final ProjectSubFolder importedFolder) {
            super(SnapApp.getDefault().getMainFrame(), "Importing...");
            this.productFilesToOpen = productFilesToOpen;
            this.importedFolder = importedFolder;
        }

        @Override
        protected List<String> doInBackground(com.bc.ceres.core.ProgressMonitor pm) {
            final List<String> errors = new ArrayList<>();
            pm.beginTask("Importing", productFilesToOpen.length);
            try {
                for (File prodFile : productFilesToOpen) {
                    if (pm.isCanceled()) {
                        break;
                    }
                    final ProductReader reader = ProductIO.getProductReaderForInput(prodFile);
                    if (reader == null) {
                        errors.add(prodFile.getName() + ": no reader found");
                        pm.worked(1);
                        continue;
                    }
                    Product product = null;
                    try {
                        product = reader.readProductNodes(prodFile, null);
                        if (product != null) {
                            if (product.getProductType().equals("ASA_WSS_1P")) {
                                throw new IOException("WSS products need to be debursted before saving as DIMAP");
                            }
                            final File destFile = new File(importedFolder.getPath(), product.getName());
                            if (dimapExists(destFile)) { // it was written over, open or not
                                throw new IOException(product.getName() + " exists already in "
                                        + importedFolder.getName());
                            }
                            ProductIO.writeProduct(product, destFile, "BEAM-DIMAP", false,
                                    SubProgressMonitor.create(pm, 1));
                        } else {
                            pm.worked(1);
                        }
                    } catch (Exception e) {
                        errors.add(prodFile.getName() + ": " + e.getMessage());
                    } finally {
                        if (product != null) {
                            product.dispose();
                        }
                    }
                }
            } finally {
                pm.done();
            }
            return errors;
        }

        @Override
        protected void done() {
            try {
                final List<String> errors = get();
                if (!errors.isEmpty()) {
                    Dialogs.showError("Unable to import:\n" + String.join("\n", errors));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException e) {
                Dialogs.showError("Unable to import: " + e.getCause().getMessage());
            }
            refreshProjectTree();
            notifyEvent(SAVE_PROJECT);
        }
    }

    /** Writes a subset in the background; a failure was lost (done() never asked the worker for its result). */
    private void writeProduct(final Product product, final Product source, final File destFile) {
        final ProgressMonitorSwingWorker<Void, Void> worker = new ProgressMonitorSwingWorker<Void, Void>(
                SnapApp.getDefault().getMainFrame(), "Writing...") {
            @Override
            protected Void doInBackground(com.bc.ceres.core.ProgressMonitor pm) throws Exception {
                try {
                    ProductIO.writeProduct(product, destFile, "BEAM-DIMAP", false, pm);
                } finally {
                    product.dispose();
                    source.dispose();
                }
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Dialogs.showError("Unable to write " + destFile.getName() + ": " + e.getCause().getMessage());
                }
                refreshProjectTree();
                notifyEvent(SAVE_PROJECT);
            }
        };
        worker.execute();
    }

    private static boolean dimapExists(final File destFile) {
        return new File(destFile.getPath() + DimapProductConstants.DIMAP_HEADER_FILE_EXTENSION).exists()
                || new File(destFile.getPath() + DimapProductConstants.DIMAP_DATA_DIRECTORY_EXTENSION).exists();
    }

    public void ImportFileList(final File[] productFilesToOpen) {
        // a cancelled New Project left no project: a null pointer
        if (!IsProjectOpen() && !CreateNewProject()) {
            return;
        }
        final ProjectSubFolder importedFolder = projectSubFolders.findFolder("Imported Products");
        new ImportProducts(productFilesToOpen, importedFolder).execute();
    }

    /**
     * Removes a folder; a physical one is deleted from disk with what it holds (the caller asks first). It was
     * removed from the tree only, and the next scan put it back.
     */
    public void deleteFolder(final ProjectSubFolder parentFolder, final ProjectSubFolder subFolder) {
        if (subFolder.isPhysical()) {
            // every open product below the folder on disk: those of the tree only were checked, and the folder
            // was then deleted with whatever else was in it
            final Product open = findOpenProduct(subFolder.getPath());
            if (open != null) {
                Dialogs.showError("Close " + open.getDisplayName() + " first: it is in " + subFolder.getName());
                return;
            }
            if (subFolder.getPath().exists() && !deleteTree(subFolder.getPath())) {
                Dialogs.showError("Unable to delete " + subFolder.getPath() + " completely");
            }
        }
        parentFolder.removeSubFolder(subFolder);
        notifyEvent(SAVE_PROJECT);
    }

    public void clearFolder(final ProjectSubFolder subFolder) {
        subFolder.clear();
        notifyEvent(SAVE_PROJECT);
    }

    public void renameFolder(final ProjectSubFolder parentFolder, final ProjectSubFolder subFolder) {
        final PromptDialog dlg = new PromptDialog("Rename Folder", "Name", subFolder.getName(),
                PromptDialog.TYPE.TEXTFIELD);
        dlg.show();
        if (dlg.IsOK()) {
            try {
                final String name = ProjectXml.checkName(dlg.getValue("Name"));
                if (name.equals(subFolder.getName())) {
                    return;
                }
                if (parentFolder != null && parentFolder.findFolder(name) != null) {
                    Dialogs.showError("A folder " + name + " exists already");
                    return;
                }
                final Product open = subFolder.isPhysical() ? findOpenProduct(subFolder.getPath()) : null;
                if (open != null) { // on Linux the rename succeeded under an open product
                    Dialogs.showError("Close " + open.getDisplayName() + " first: it is in " + subFolder.getName());
                    return;
                }
                subFolder.renameTo(name);
                notifyEvent(SAVE_PROJECT);
            } catch (Exception ex) {
                Dialogs.showError(ex.getMessage());
            }
        }
    }

    /** True when removing a file of that folder deletes it from disk; false when only the link is removed. */
    static boolean removeDeletesFromDisk(final ProjectSubFolder parentFolder) {
        return parentFolder.isPhysical();
    }

    private static Product findOpenProduct(final File file) {
        if (SnapApp.getDefault() == null) {
            return null;
        }
        final Path path = file.toPath().toAbsolutePath();
        final Path dimapData = ProjectXml.isDimap(file)
                ? FileUtils.exchangeExtension(file, DimapProductConstants.DIMAP_DATA_DIRECTORY_EXTENSION).toPath().toAbsolutePath()
                : null;
        for (Product product : SnapApp.getDefault().getProductManager().getProducts()) {
            final File location = product.getFileLocation();
            if (location == null) {
                continue;
            }
            final Path loc = location.toPath().toAbsolutePath();
            if (loc.startsWith(path) || (dimapData != null && loc.startsWith(dimapData))) {
                return product;
            }
        }
        return null;
    }

    /**
     * Removes a file from the project. A link (External Product Links) is only removed: the user's own product was
     * deleted from disk, of a SAFE or ENVI product only the file named, which broke it. A file of the project's own
     * folders is deleted, a DIMAP product with its .data folder (a .dim without one was kept on disk), unless it is
     * open; a failure is reported, not ignored.
     */
    public void removeFile(final ProjectSubFolder parentFolder, final File file) {
        if (removeDeletesFromDisk(parentFolder)) {
            final Product open = findOpenProduct(file);
            if (open != null) {
                Dialogs.showError("Close " + open.getDisplayName() + " before deleting it");
                return;
            }
            final List<File> failed = deleteFromDisk(parentFolder, file);
            if (!failed.isEmpty()) {
                Dialogs.showError("Unable to delete " + failed);
                if (file.exists()) {
                    return; // still there: it stays in the tree
                }
            }
        }
        parentFolder.removeFile(file);
        notifyEvent(SAVE_PROJECT);
    }

    /** Deletes a file of a physical folder; returns what could not be deleted. */
    static List<File> deleteFromDisk(final ProjectSubFolder parentFolder, final File file) {
        final List<File> failed = new ArrayList<>();
        if (parentFolder.getFolderType() == ProjectSubFolder.FolderType.PRODUCT && ProjectXml.isDimap(file)) {
            final File dataDir = FileUtils.exchangeExtension(file, DimapProductConstants.DIMAP_DATA_DIRECTORY_EXTENSION);
            if (dataDir.exists() && !deleteTree(dataDir)) {
                failed.add(dataDir);
            }
        }
        if (file.exists() && !deleteTree(file)) {
            failed.add(file);
        }
        return failed;
    }

    /** Deletes a file or a folder with its contents; true when it is gone (the result was ignored). */
    static boolean deleteTree(final File file) {
        ResourceUtils.deleteFile(file);
        return !file.exists();
    }

    public ProjectSubFolder getProjectSubFolders() {
        return projectSubFolders;
    }

    public void CloseProject() {
        stopUpdateTimer();
        if (projectSubFolders != null) {
            saveProjectFile(); // the tree as it is now; the session only by Save Project
        }
        projectSubFolders = null;
        notifyEvent(false);
    }

    public boolean IsProjectOpen() {
        return projectSubFolders != null;
    }

    /**
     * Saves the project under another name. In its folder that is a new project file; elsewhere the project folder
     * is copied there and the copy opened. Only the project file and folder variables were changed: every folder
     * still pointed at the old project, whose files the copy then showed, scanned and deleted.
     */
    public void SaveProjectAs() {
        if (projectSubFolders == null) {
            return;
        }
        File file = Dialogs.requestFileForSave("Save Project", false, projectFileFilter, ".xml", getProjectName(),
                null, LAST_PROJECT_DIR_KEY);
        if (file == null) return;
        if (!file.getName().toLowerCase().endsWith(".xml")) {
            file = new File(file.getParentFile(), file.getName() + ".xml");
        }
        final File oldFolder = projectFolder.getAbsoluteFile();
        if (file.getAbsoluteFile().getParentFile().equals(oldFolder)) {
            projectFile = file;
            SaveProject();
            notifyEvent(false);
            return;
        }
        // a folder of its own, as for New Project: the copy was merged into the folder chosen, whose products the
        // copy then owned (and deleted)
        final File newFolder = new File(file.getAbsoluteFile().getParentFile(),
                FileUtils.getFilenameWithoutExtension(file.getName()));
        file = new File(newFolder, file.getName());
        if (newFolder.toPath().startsWith(oldFolder.toPath())) {
            Dialogs.showError("The project cannot be saved in a folder of its own");
            return;
        }
        final String[] existing = newFolder.list();
        if (newFolder.exists() && (existing == null || existing.length > 0)) {
            Dialogs.showError("The folder " + newFolder + " exists already and is not empty");
            return;
        }
        final Dialogs.Answer answer = Dialogs.requestDecision("Save Project As", "The project folder "
                + oldFolder + " is copied to " + newFolder + ", with all its products. Continue?", false, null);
        if (answer != Dialogs.Answer.YES) {
            return;
        }
        final File newFile = file;
        final File oldProjectFile = projectFile;
        final Document doc = createProjectDocument(oldFolder); // relative paths: they resolve in the copy
        new ProgressMonitorSwingWorker<Void, Void>(SnapApp.getDefault().getMainFrame(), "Copying project") {
            @Override
            protected Void doInBackground(com.bc.ceres.core.ProgressMonitor pm) throws Exception {
                try {
                    copyProjectFolder(oldFolder.toPath(), newFolder.toPath(), oldProjectFile, pm);
                    ProjectXml.save(doc, newFile);
                } catch (Exception e) {
                    deleteTree(newFolder); // no half copy left behind
                    throw e;
                }
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    LoadProject(newFile);
                    SaveProject();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Dialogs.showError("Unable to save the project as " + newFile + ": " + e.getCause().getMessage());
                }
            }
        }.execute();
    }

    /** Copies the project folder, without its project and session files. */
    static void copyProjectFolder(final Path from, final Path to, final File projectFile,
                                  final com.bc.ceres.core.ProgressMonitor pm) throws IOException {
        Files.createDirectories(to);
        final Path skipProject = projectFile.toPath().toAbsolutePath();
        final Path skipSession = FileUtils.exchangeExtension(projectFile, ".session.snap").toPath().toAbsolutePath();
        final List<Path> paths;
        try (Stream<Path> walk = Files.walk(from)) {
            paths = walk.collect(Collectors.toList());
        }
        pm.beginTask("Copying", paths.size());
        try {
            for (Path p : paths) {
                if (pm.isCanceled()) {
                    throw new IOException("Cancelled");
                }
                final Path abs = p.toAbsolutePath();
                if (abs.equals(skipProject) || abs.equals(skipSession)) {
                    pm.worked(1);
                    continue;
                }
                final Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target, StandardCopyOption.COPY_ATTRIBUTES);
                }
                pm.worked(1);
            }
        } finally {
            pm.done();
        }
    }

    Document createProjectDocument(final File relativeTo) {
        final Element root = new Element("Project");
        root.setAttribute("name", getProjectName());
        final Document doc = new Document(root);
        for (ProjectSubFolder folder : projectSubFolders.getSubFolders()) {
            root.addContent(folder.toXML(relativeTo));
        }
        return doc;
    }

    /** Writes the project file (UTF-8, through a temporary file: it was rewritten in place at every change). */
    private void saveProjectFile() {
        if (projectSubFolders == null)
            return;
        if (!projectFolder.isDirectory()) {
            // deleted outside SNAP: it was made again, with the project file, at the next scan
            stopUpdateTimer();
            projectSubFolders = null;
            Dialogs.showError("The project folder " + projectFolder + " no longer exists: the project is closed");
            notifyEvent(false);
            return;
        }
        try {
            ProjectXml.save(createProjectDocument(projectFolder), projectFile);
        } catch (IOException e) {
            SystemUtils.LOG.log(Level.WARNING, "Unable to save the project " + projectFile, e);
            Dialogs.showError("Unable to save project: " + e.getMessage());
        }
    }

    /** Saves the project file and the session (the products open and their views). */
    public void SaveProject() {
        if (projectSubFolders == null)
            return;
        saveProjectFile();
        saveSession(projectFile);
    }

    public void LoadProject() {

        File file = Dialogs.requestFileForOpen("Load Project", false, projectFileFilter, LAST_PROJECT_DIR_KEY);
        if (file == null) return;

        LoadProject(file);
    }

    public void LoadProject(final File file) {

        final Document doc;
        try {
            doc = ProjectXml.load(file);
        } catch (IOException e) {
            Dialogs.showError("Unable to load " + file.toString() + ": " + e.getMessage());
            return;
        }
        if (!"Project".equals(doc.getRootElement().getName())) {
            Dialogs.showError(file.getName() + " is not a project file");
            return;
        }

        showProjectsView();
        initProject(file);

        final List<ProjectSubFolder> folderList = new ArrayList<>();
        final List<ProjectFile> prodList = new ArrayList<>();
        readProjectFolders(doc, projectSubFolders, projectFolder, folderList, prodList);

        // the timer ticked in the progress dialog's event loop and saved the file before the links were back
        stopUpdateTimer();
        loadProducts(folderList, prodList);
        startUpdateTimer();

        loadSession(file);

        notifyEvent(SAVE_PROJECT);
    }

    /** The folders and files of a project document; entries that cannot be read are skipped. */
    static void readProjectFolders(final Document doc, final ProjectSubFolder root, final File projectFolder,
                                   final List<ProjectSubFolder> folderList, final List<ProjectFile> prodList) {
        for (Content aChild : doc.getRootElement().getContent()) {
            if (aChild instanceof Element && ((Element) aChild).getName().equals("subFolder")) {
                final Element child = (Element) aChild;
                final String name = child.getAttributeValue("name");
                if (name == null) {
                    continue;
                }
                final ProjectSubFolder subFolder;
                try {
                    subFolder = root.addSubFolder(name);
                } catch (IllegalArgumentException e) {
                    SystemUtils.LOG.warning("Project folder skipped: " + e.getMessage());
                    continue;
                }
                if ("true".equals(child.getAttributeValue("user"))) {
                    subFolder.setCreatedByUser(true);
                }
                if ("true".equals(child.getAttributeValue("physical")) && !subFolder.isPhysical()) {
                    subFolder.setPhysical(true); // a root folder of the user's: before its files, confined to it
                }
                subFolder.fromXML(child, projectFolder, folderList, prodList);
            }
        }
    }

    /**
     * Adds the files of the project file to their folders: in the project's own folders those that are products
     * (tested in the background), in the others (links) every one, a missing one too. Links of moved or deleted
     * products were dropped, and the next save erased them.
     */
    private static void loadProducts(final List<ProjectSubFolder> folderList,
                                     final List<ProjectFile> prodList) {
        final boolean[] keep = new boolean[prodList.size()];
        final ProgressMonitorSwingWorker<Void, Void> worker = new ProgressMonitorSwingWorker<Void, Void>(
                SnapApp.getDefault().getMainFrame(), "Opening Project") {
            @Override
            protected Void doInBackground(com.bc.ceres.core.ProgressMonitor pm) {
                pm.beginTask("Opening Project...", prodList.size());
                try {
                    for (int i = 0; i < prodList.size(); ++i) {
                        final File prodFile = prodList.get(i).getFile();
                        keep[i] = !folderList.get(i).isPhysical()
                                || (prodFile.exists() && ProductFunctions.isValidProduct(prodFile));
                        pm.worked(1);
                    }
                } finally {
                    pm.done();
                }
                return null;
            }
        };
        worker.executeWithBlocking();
        try {
            worker.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            SystemUtils.LOG.log(Level.WARNING, "Checking the project's products failed", e.getCause());
        }
        // the folders are changed here, on the EDT: the worker thread added to lists the tree was reading
        for (int i = 0; i < prodList.size(); ++i) {
            if (keep[i]) {
                folderList.get(i).addFile(prodList.get(i));
            }
        }
    }

    private static void saveSession(final File projectFile) {
        if (SnapApp.getDefault() == null) {
            return;
        }
        File sessionFile = FileUtils.exchangeExtension(projectFile, ".session.snap");
        SaveSessionAction sessionAction = new SaveSessionAction();
        sessionAction.saveSessionAsQuitely(sessionFile);
    }

    private static void loadSession(final File projectFile) {
        File sessionFile = FileUtils.exchangeExtension(projectFile, ".session.snap");
        if (sessionFile.exists()) {
            OpenSessionAction sessionAction = new OpenSessionAction();
            sessionAction.openSession(sessionFile);
        }
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public interface Listener {
        void projectChanged();
    }
}
