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

import org.esa.snap.core.util.SystemUtils;
import org.jdom2.Content;
import org.jdom2.Element;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A folder of a project: physical (a folder of the project on disk) or not (a group of links).
 */
public class ProjectSubFolder {

    private String folderName;
    private File path;
    private final List<ProjectFile> fileList = new ArrayList<>();
    /** The files of this folder (not of its sub-folders): a scan searched every list of the tree for every file. */
    private final Set<File> fileIndex = new HashSet<>();
    private final List<ProjectSubFolder> subFolders = new ArrayList<>();
    private boolean removeable = true;
    private boolean physical;
    private boolean createdByUser = false;
    private FolderType folderType;

    enum FolderType {ROOT, PRODUCTSET, GRAPH, PRODUCT}

    ProjectSubFolder(File newPath, String name, boolean isPhysical, FolderType type) {
        path = newPath;
        folderName = name;
        physical = isPhysical;
        folderType = type;

        if (physical) {
            makeFolder();
        }
    }

    private void makeFolder() {
        if (!path.exists() && !path.mkdirs()) {
            SystemUtils.LOG.warning("Unable to create the project folder " + path);
        }
    }

    void setCreatedByUser(boolean flag) {
        createdByUser = flag;
    }

    boolean isCreatedByUser() {
        return createdByUser;
    }

    FolderType getFolderType() {
        return folderType;
    }

    public void setFolderType(FolderType type) {
        folderType = type;
    }

    void setRemoveable(boolean flag) {
        removeable = flag;
    }

    public boolean canBeRemoved() {
        return removeable;
    }

    void setPhysical(boolean flag) {
        physical = flag;
        if (physical) {
            makeFolder();
        }
    }

    boolean isPhysical() {
        return physical;
    }

    public String getName() {
        return folderName;
    }

    public File getPath() {
        return path;
    }

    void clear() {
        fileList.clear();
        fileIndex.clear();
        subFolders.clear();
    }

    boolean addFile(ProjectFile file) {
        if (!containsFile(file.getFile())) {
            file.setFolderType(this.folderType);
            fileList.add(file);
            fileIndex.add(file.getFile());
            return true;
        }
        return false;
    }

    /** True when the file is one of this folder's own (not of a sub-folder). */
    boolean containsOwnFile(File file) {
        return fileIndex.contains(file);
    }

    /**
     * The sub-folder of that name, made when there is none.
     *
     * @throws IllegalArgumentException for a name that is not a plain folder name
     */
    ProjectSubFolder addSubFolder(String name) {
        ProjectSubFolder newFolder = findFolder(name);
        if (newFolder != null)
            return newFolder;

        final String checked = ProjectXml.checkName(name);
        newFolder = new ProjectSubFolder(new File(path, checked), checked, physical, folderType);
        subFolders.add(newFolder);
        return newFolder;
    }

    ProjectSubFolder addSubFolder(ProjectSubFolder newFolder) {
        final ProjectSubFolder existing = findFolder(newFolder.getName());
        if (existing != null)
            return existing;

        if (physical) {
            newFolder.setPhysical(true);
        }
        subFolders.add(newFolder);
        return newFolder;
    }

    /**
     * Renames the folder, on disk too when it is physical. The new path was made of the old name, so the folder was
     * never renamed, and the path was final, so a rename left the folder and its files at the old path.
     */
    void renameTo(String newName) throws IOException {
        final String checked = ProjectXml.checkName(newName);
        if (physical) {
            final File newPath = new File(path.getParentFile(), checked);
            if (newPath.exists()) {
                throw new IOException("A folder " + checked + " exists already");
            }
            if (!path.renameTo(newPath)) {
                throw new IOException("Unable to rename " + path + " to " + checked
                        + ": a file in it may be open");
            }
            relocate(newPath);
        }
        folderName = checked;
    }

    /** The folder is now at newPath: its own path, its files' and its sub-folders'. */
    private void relocate(final File newPath) {
        final File oldPath = path;
        path = newPath;
        fileIndex.clear();
        for (ProjectFile f : fileList) {
            final File file = f.getFile();
            if (file.getParentFile() != null && file.getParentFile().equals(oldPath)) {
                f.moveTo(new File(newPath, file.getName()));
            }
            fileIndex.add(f.getFile());
        }
        for (ProjectSubFolder sub : subFolders) {
            sub.relocate(new File(newPath, sub.getName()));
        }
    }

    void removeSubFolder(ProjectSubFolder subFolder) {
        subFolders.remove(subFolder);
    }

    void removeFile(File file) {
        for (ProjectFile projFile : fileList) {
            if (projFile.getFile().equals(file)) {
                fileList.remove(projFile);
                fileIndex.remove(file);
                return;
            }
        }
    }

    public ProjectSubFolder findFolder(String name) {
        for (final ProjectSubFolder folder : subFolders) {
            if (folder.getName().equals(name))
                return folder;
        }
        return null;
    }

    public boolean containsFile(File file) {
        if (fileIndex.contains(file)) {
            return true;
        }
        for (final ProjectSubFolder folder : subFolders) {
            if (folder.containsFile(file))
                return true;
        }
        return false;
    }

    /** All files of this folder and its sub-folders. */
    void collectFiles(final List<File> files) {
        for (ProjectFile f : fileList) {
            files.add(f.getFile());
        }
        for (ProjectSubFolder sub : subFolders) {
            sub.collectFiles(files);
        }
    }

    public List<ProjectSubFolder> getSubFolders() {
        return subFolders;
    }

    public List<ProjectFile> getFileList() {
        return fileList;
    }

    public Element toXML() {
        return toXML(null);
    }

    /** Paths inside the project folder are stored relative to it: a project could not be moved. */
    public Element toXML(final File projectFolder) {
        final Element elem = new Element("subFolder");
        elem.setAttribute("name", folderName);
        if (createdByUser)
            elem.setAttribute("user", "true");
        if (physical) // a root folder of the user's was a link folder after a reload, and Remove only unlinked
            elem.setAttribute("physical", "true");

        for (final ProjectSubFolder sub : subFolders) {
            elem.addContent(sub.toXML(projectFolder));
        }

        for (final ProjectFile projFile : fileList) {
            final Element fileElem = new Element("product");
            fileElem.setAttribute("path", ProjectXml.toStoredPath(projFile.getFile(), projectFolder));
            fileElem.setAttribute("name", projFile.getDisplayName());
            elem.addContent(fileElem);
        }

        return elem;
    }

    public void fromXML(Element elem, List<ProjectSubFolder> folderList, List<ProjectFile> prodList) {
        fromXML(elem, null, folderList, prodList);
    }

    /**
     * Reads the folders and files of a project file. An element without its name or path is skipped (it was a
     * NullPointerException, after the open project had been replaced); the "user" flag is that of the sub-folder
     * (the name was tested for "true", and the flag set on this folder).
     */
    public void fromXML(Element elem, File projectFolder, List<ProjectSubFolder> folderList,
                        List<ProjectFile> prodList) {
        final List<Content> children = elem.getContent();
        for (Object aChild : children) {
            if (!(aChild instanceof Element)) {
                continue;
            }
            final Element child = (Element) aChild;
            if (child.getName().equals("subFolder")) {
                final String name = child.getAttributeValue("name");
                final ProjectSubFolder subFolder;
                try {
                    subFolder = name == null ? null : addSubFolder(name);
                } catch (IllegalArgumentException e) {
                    SystemUtils.LOG.warning("Project folder skipped: " + e.getMessage());
                    continue;
                }
                if (subFolder == null) {
                    SystemUtils.LOG.warning("Project folder without a name skipped");
                    continue;
                }
                if ("true".equals(child.getAttributeValue("user"))) {
                    subFolder.setCreatedByUser(true);
                }
                if ("true".equals(child.getAttributeValue("physical")) && !subFolder.isPhysical()) {
                    subFolder.setPhysical(true); // before its files: they are confined to it
                }
                subFolder.fromXML(child, projectFolder, folderList, prodList);
            } else if (child.getName().equals("product")) {
                final String stored = child.getAttributeValue("path");
                if (stored == null || stored.trim().isEmpty()) {
                    SystemUtils.LOG.warning("Project file entry without a path skipped");
                    continue;
                }
                File file = ProjectXml.fromStoredPath(stored, projectFolder);
                if (physical) {
                    file = ProjectXml.confine(file, path, projectFolder);
                    if (file == null) {
                        SystemUtils.LOG.warning("Project file " + stored + " is not in " + path + ": skipped");
                        continue;
                    }
                }
                folderList.add(this);
                final ProjectFile newFile = new ProjectFile(file, child.getAttributeValue("name"));
                prodList.add(newFile);
            }
        }
    }
}
