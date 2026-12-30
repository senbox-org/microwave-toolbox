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
package eu.esa.microwave.dat.toolviews.Projects;

import org.apache.commons.io.FileUtils;
import org.jdom2.Document;
import org.jdom2.Element;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The project's files on disk: folders, product sets, the project file. Data-free, without the Desktop. */
public class TestProjectFiles {

    private File dir;

    @Before
    public void setUp() throws IOException {
        // a # and a % in the path: XMLSupport read through a URI with only the spaces escaped
        dir = Files.createTempDirectory("prj #50% é").toFile();
    }

    @After
    public void tearDown() throws IOException {
        FileUtils.deleteDirectory(dir);
    }

    private static void touch(final File f) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), "x".getBytes(StandardCharsets.UTF_8));
    }

    /** The new path was made of the old name, so nothing was renamed, and the files kept the old path. */
    @Test
    public void renamingAPhysicalFolderMovesItAndItsFiles() throws IOException {
        final ProjectSubFolder root = new ProjectSubFolder(dir, "p", true, ProjectSubFolder.FolderType.PRODUCT);
        final ProjectSubFolder folder = root.addSubFolder("old");
        final ProjectSubFolder inner = folder.addSubFolder("inner");
        final File product = new File(inner.getPath(), "a.dim");
        touch(product);
        inner.addFile(new ProjectFile(product, "a"));

        folder.renameTo("new");

        assertEquals("new", folder.getName());
        assertTrue(new File(dir, "new").isDirectory());
        assertFalse(new File(dir, "old").exists());
        final File moved = new File(new File(new File(dir, "new"), "inner"), "a.dim");
        assertEquals(moved, inner.getFileList().get(0).getFile());
        assertTrue(inner.containsFile(moved));
        assertTrue(moved.exists());
    }

    @Test
    public void renamingOntoAnExistingFolderIsRefused() throws IOException {
        final ProjectSubFolder root = new ProjectSubFolder(dir, "p", true, ProjectSubFolder.FolderType.PRODUCT);
        root.addSubFolder("a");
        final ProjectSubFolder b = root.addSubFolder("b");
        try {
            b.renameTo("a");
            fail("renamed onto a");
        } catch (IOException expected) {
            assertEquals("b", b.getName());
        }
    }

    /** "..\x" made a folder outside the project. */
    @Test
    public void namesThatArePathsAreRefused() {
        final ProjectSubFolder root = new ProjectSubFolder(dir, "p", true, ProjectSubFolder.FolderType.PRODUCT);
        for (String bad : new String[]{"..", "../x", "..\\x", "a/b", "", "  ", "a:b", "x."}) {
            try {
                root.addSubFolder(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // the message says why
            }
        }
        assertFalse(new File(dir.getParentFile(), "x").exists());
    }

    /**
     * The "user" flag was read from the name attribute and set on the parent. Paths inside the project are stored
     * relative to it, so the project can be moved; a link whose product is gone is kept.
     */
    @Test
    public void foldersRoundTripWithTheirFlagsAndRelativePaths() throws IOException {
        final ProjectSubFolder root = new ProjectSubFolder(dir, "p", false, ProjectSubFolder.FolderType.ROOT);
        final ProjectSubFolder processed = new ProjectSubFolder(new File(dir, "Processed Products"),
                "Processed Products", true, ProjectSubFolder.FolderType.PRODUCT);
        root.addSubFolder(processed);
        final ProjectSubFolder mine = processed.addSubFolder("Mine");
        mine.setCreatedByUser(true);
        final File inside = new File(mine.getPath(), "in.dim");
        touch(inside);
        mine.addFile(new ProjectFile(inside, "in"));
        final ProjectSubFolder links = root.addSubFolder("External Product Links");
        final File gone = new File(dir.getParentFile(), "moved-away.dim");
        links.addFile(new ProjectFile(gone, "gone"));

        final Element xml = new Element("Project");
        for (ProjectSubFolder f : root.getSubFolders()) {
            xml.addContent(f.toXML(dir));
        }
        assertTrue(new org.jdom2.output.XMLOutputter().outputString(xml),
                new org.jdom2.output.XMLOutputter().outputString(xml).contains("path=\"Processed Products/Mine/in.dim\""));

        // the project moved: the relative paths resolve in the new folder
        final File movedDir = new File(dir, "moved");
        final ProjectSubFolder loaded = new ProjectSubFolder(movedDir, "p", false, ProjectSubFolder.FolderType.ROOT);
        final List<ProjectSubFolder> folders = new ArrayList<>();
        final List<ProjectFile> files = new ArrayList<>();
        Project.readProjectFolders(new Document(xml), loaded, movedDir, folders, files);

        final ProjectSubFolder loadedMine = loaded.findFolder("Processed Products").findFolder("Mine");
        assertNotNull(loadedMine);
        assertTrue("user flag", loadedMine.isCreatedByUser());
        assertFalse("not the parent", loaded.findFolder("Processed Products").isCreatedByUser());
        assertEquals(2, files.size());
        assertEquals(new File(movedDir, "Processed Products" + File.separator + "Mine" + File.separator + "in.dim"),
                files.get(0).getFile());
        assertEquals(gone.getAbsoluteFile(), files.get(1).getFile().getAbsoluteFile());
        assertTrue(files.get(1).isMissing());
    }

    /** An element without its name or path was a NullPointerException, after the open project was replaced. */
    @Test
    public void malformedEntriesAreSkipped() {
        final Element xml = new Element("subFolder");
        xml.setAttribute("name", "f");
        xml.addContent(new Element("product")); // no path
        xml.addContent(new Element("subFolder")); // no name
        final Element ok = new Element("product");
        ok.setAttribute("path", "x.dim");
        xml.addContent(ok);
        final ProjectSubFolder root = new ProjectSubFolder(dir, "p", false, ProjectSubFolder.FolderType.ROOT);
        final List<ProjectSubFolder> folders = new ArrayList<>();
        final List<ProjectFile> files = new ArrayList<>();
        root.fromXML(xml, dir, folders, files);
        assertEquals(1, files.size());
        assertEquals("x.dim", files.get(0).getDisplayName());
    }

    /** XMLSupport wrote with the platform encoding, in place; a path with # or % did not load. */
    @Test
    public void projectFilesRoundTripInUtf8WithoutATemporaryFileLeft() throws IOException {
        final Element root = new Element("Project");
        root.setAttribute("name", "Ünïcode ✓");
        final File file = new File(dir, "p #1%.xml");
        ProjectXml.save(new Document(root), file);
        ProjectXml.save(new Document(root.clone()), file); // over an existing file
        assertEquals("Ünïcode ✓", ProjectXml.load(file).getRootElement().getAttributeValue("name"));
        assertEquals(Arrays.toString(dir.list()), 1, dir.list().length);
    }

    @Test
    public void anInvalidProjectFileIsAnError() throws IOException {
        final File file = new File(dir, "bad.xml");
        Files.write(file.toPath(), "<Project><subFolder".getBytes(StandardCharsets.UTF_8));
        try {
            ProjectXml.load(file);
            fail("loaded");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("bad.xml"));
        }
    }

    /** "ProductSet" + (count + 1) named an existing set once one had been deleted; OK then overwrote it. */
    @Test
    public void aNewProductSetGetsAFreeName() throws IOException {
        touch(new File(dir, "ProductSet2.xml"));
        touch(new File(dir, "ProductSet1.xml"));
        final ProductSet set = ProductSet.createNew(dir);
        assertEquals("ProductSet3.xml", set.getName());
        assertFalse(set.wouldOverwrite());
        set.setName("ProductSet1");
        assertTrue("renamed onto an existing set", set.wouldOverwrite());
    }

    /** The old file was deleted before the new one was saved: a failed save lost the set. */
    @Test
    public void renamingAProductSetDeletesTheOldFileOnlyWhenSaved() throws IOException {
        final File old = new File(dir, "Old.xml");
        final ProductSet set = new ProductSet(old);
        set.setFileList(new File[]{new File(dir, "a.dim")});
        set.Save();
        assertTrue(old.exists());

        final ProductSet loaded = new ProductSet(old);
        loaded.Load(old);
        assertFalse(loaded.wouldOverwrite());
        loaded.setName("New");
        assertTrue("deleted before the save", old.exists());
        loaded.Save();
        assertFalse(old.exists());
        final ProductSet again = new ProductSet(new File(dir, "New.xml"));
        again.Load(new File(dir, "New.xml"));
        assertEquals(new File(dir, "a.dim").getAbsoluteFile(), again.getFileList()[0].getAbsoluteFile());
    }

    /** An unreadable set was opened empty, and OK wrote the empty list over it. */
    @Test
    public void anUnreadableProductSetIsAnError() throws IOException {
        final File file = new File(dir, "Broken.xml");
        Files.write(file.toPath(), "not xml".getBytes(StandardCharsets.UTF_8));
        try {
            new ProductSet(file).Load(file);
            fail("loaded");
        } catch (IOException expected) {
            // reported to the user by the caller
        }
        assertEquals("", ProductSet.GetListAsString(file));
    }

    /** A DIMAP product without a .data folder was kept on disk while it left the tree. */
    @Test
    public void deletingADimapProductDeletesItsDataFolderAndAlone() throws IOException {
        final ProjectSubFolder folder = new ProjectSubFolder(dir, "p", true, ProjectSubFolder.FolderType.PRODUCT);
        final File dim = new File(dir, "a.dim");
        touch(dim);
        touch(new File(dir, "a.data" + File.separator + "band.img"));
        final File lonely = new File(dir, "b.dim");
        touch(lonely);
        assertTrue(Project.deleteFromDisk(folder, dim).isEmpty());
        assertFalse(dim.exists());
        assertFalse(new File(dir, "a.data").exists());
        assertTrue(Project.deleteFromDisk(folder, lonely).isEmpty());
        assertFalse(lonely.exists());
    }

    /** A link's product is not deleted: Remove deleted the user's own product, outside the project. */
    @Test
    public void onlyFilesOfPhysicalFoldersAreDeletedFromDisk() {
        assertFalse(Project.removeDeletesFromDisk(
                new ProjectSubFolder(dir, "External Product Links", false, ProjectSubFolder.FolderType.PRODUCT)));
        assertTrue(Project.removeDeletesFromDisk(
                new ProjectSubFolder(new File(dir, "Imported Products"), "Imported Products", true,
                        ProjectSubFolder.FolderType.PRODUCT)));
    }

    @Test
    public void copyingAProjectSkipsItsProjectAndSessionFiles() throws IOException {
        final File prj = new File(dir, "p.xml");
        touch(prj);
        touch(new File(dir, "p.session.snap"));
        touch(new File(dir, "Graphs" + File.separator + "g.xml"));
        final File target = Files.createTempDirectory("prj-copy").toFile();
        try {
            Project.copyProjectFolder(dir.toPath(), target.toPath(), prj, com.bc.ceres.core.ProgressMonitor.NULL);
            assertTrue(new File(target, "Graphs" + File.separator + "g.xml").exists());
            assertFalse(new File(target, "p.xml").exists());
            assertFalse(new File(target, "p.session.snap").exists());
        } finally {
            FileUtils.deleteDirectory(target);
        }
    }

    /**
     * Every project file before 2026-12-30 stored absolute paths: in a copy, the original's products were listed in
     * the copy's folders, and Remove deleted them. A path into the same layout elsewhere is taken into this
     * project; one elsewhere, or out by .., is skipped.
     */
    @Test
    public void filesOfPhysicalFoldersAreConfinedToThem() throws IOException {
        final File processed = new File(dir, "Processed Products");
        final File cal = new File(processed, "Calibrated");
        final File old = new File(dir.getParentFile(), "OldProject");
        final File legacy = new File(old, "Processed Products" + File.separator + "Calibrated" + File.separator + "a.dim");
        assertEquals(new File(cal, "a.dim").getAbsoluteFile(), ProjectXml.confine(legacy, cal, dir));
        assertEquals(new File(cal, "b.dim").getAbsoluteFile(),
                ProjectXml.confine(new File(cal, "b.dim"), cal, dir));
        assertEquals(null, ProjectXml.confine(new File(old, "x.dim"), cal, dir));
        assertEquals(null, ProjectXml.confine(ProjectXml.fromStoredPath("Processed Products/Calibrated/../../../x.dim",
                dir), cal, dir));

        final Element xml = new Element("subFolder");
        xml.setAttribute("name", "Processed Products");
        final Element outside = new Element("product");
        outside.setAttribute("path", new File(old, "elsewhere.dim").getAbsolutePath());
        xml.addContent(outside);
        final Element moved = new Element("product");
        moved.setAttribute("path", new File(old, "Processed Products" + File.separator + "p.dim").getAbsolutePath());
        xml.addContent(moved);
        final ProjectSubFolder folder = new ProjectSubFolder(processed, "Processed Products", true,
                ProjectSubFolder.FolderType.PRODUCT);
        final List<ProjectSubFolder> folders = new ArrayList<>();
        final List<ProjectFile> files = new ArrayList<>();
        folder.fromXML(xml, dir, folders, files);
        assertEquals(1, files.size());
        assertEquals(new File(processed, "p.dim").getAbsoluteFile(), files.get(0).getFile().getAbsoluteFile());
    }

    /** A folder the user made at the root was a link folder after a reload: Remove then only unlinked. */
    @Test
    public void thePhysicalFlagRoundTrips() {
        final ProjectSubFolder root = new ProjectSubFolder(dir, "p", false, ProjectSubFolder.FolderType.ROOT);
        final ProjectSubFolder mine = root.addSubFolder("Mine");
        mine.setPhysical(true);
        mine.setCreatedByUser(true);
        final Element xml = new Element("Project");
        xml.addContent(mine.toXML(dir));
        final ProjectSubFolder loaded = new ProjectSubFolder(dir, "p", false, ProjectSubFolder.FolderType.ROOT);
        Project.readProjectFolders(new Document(xml), loaded, dir, new ArrayList<>(), new ArrayList<>());
        assertTrue(loaded.findFolder("Mine").isPhysical());
    }

    /** A project folder deleted outside SNAP was made again by the next automatic save. */
    @Test
    public void savingIntoAMissingFolderFails() {
        final File gone = new File(dir, "gone" + File.separator + "p.xml");
        try {
            ProjectXml.save(new Document(new Element("Project")), gone);
            fail("saved");
        } catch (IOException expected) {
            assertFalse(gone.getParentFile().exists());
        }
    }

    @Test
    public void windowsReservedNamesAreRefused() {
        for (String bad : new String[]{"CON", "nul", "com1", "LPT9.txt"}) {
            try {
                ProjectXml.checkName(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // the message says why
            }
        }
        assertEquals("CONSOLE", ProjectXml.checkName("CONSOLE"));
    }
}
