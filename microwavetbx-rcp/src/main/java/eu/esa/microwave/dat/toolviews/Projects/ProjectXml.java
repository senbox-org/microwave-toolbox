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

import org.jdom2.Document;
import org.jdom2.JDOMException;
import org.jdom2.input.SAXBuilder;
import org.jdom2.output.Format;
import org.jdom2.output.XMLOutputter;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Reading and writing of the project and product-set files.
 * <p>
 * XMLSupport wrote with the platform encoding under a UTF-8 declaration, in place (a crash during one of the
 * automatic saves truncated the project), and read through a URI with only the spaces escaped (a path with # or %
 * did not load).
 */
final class ProjectXml {

    private static final Pattern RESERVED =
            Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])(\\..*)?");
    private static final Pattern INVALID_NAME = Pattern.compile("[<>:\"/\\\\|?*\\x00-\\x1F]");

    private ProjectXml() {
    }

    static Document load(final File file) throws IOException {
        final SAXBuilder builder = new SAXBuilder();
        builder.setExpandEntities(false);
        // no DTD is fetched: a DOCTYPE could make the load open a URL
        builder.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        builder.setFeature("http://xml.org/sax/features/external-general-entities", false);
        builder.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        try {
            return builder.build(file);
        } catch (JDOMException e) {
            throw new IOException(file.getName() + " is not a valid XML file: " + e.getMessage(), e);
        }
    }

    /** Writes the document to a file beside the target and moves it over the target. */
    static void save(final Document doc, final File file) throws IOException {
        final Path target = file.toPath().toAbsolutePath();
        final Path dir = target.getParent();
        // not made: a project folder deleted outside SNAP came back at the next automatic save
        if (dir == null || !Files.isDirectory(dir)) {
            throw new java.nio.file.NoSuchFileException(String.valueOf(dir), null, "the folder does not exist");
        }
        final Path tmp = Files.createTempFile(dir, target.getFileName().toString(), ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                new XMLOutputter(Format.getPrettyFormat().setEncoding("UTF-8")).output(doc, out);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * A folder or file name, not a path: "..\x" from the prompt or the XML made a folder outside the project.
     *
     * @throws IllegalArgumentException with a message for the user
     */
    static String checkName(final String name) {
        final String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new IllegalArgumentException("The name is empty");
        }
        if (n.equals(".") || n.equals("..") || INVALID_NAME.matcher(n).find() || n.endsWith(".")) {
            throw new IllegalArgumentException("'" + n + "' is not a valid name: it may not contain "
                    + "< > : \" / \\ | ? * or end with a dot");
        }
        if (RESERVED.matcher(n).matches()) { // Windows makes no folder of these
            throw new IllegalArgumentException("'" + n + "' is a name reserved by Windows");
        }
        return n;
    }

    /** The path of a file to store in the project: relative (with /) inside the project folder, else absolute. */
    static String toStoredPath(final File file, final File projectFolder) {
        if (projectFolder != null) {
            final Path base = projectFolder.toPath().toAbsolutePath().normalize();
            final Path p = file.toPath().toAbsolutePath().normalize();
            if (p.startsWith(base) && !p.equals(base)) {
                return base.relativize(p).toString().replace(File.separatorChar, '/');
            }
        }
        return file.getAbsolutePath();
    }

    static File fromStoredPath(final String stored, final File projectFolder) {
        final File f = new File(stored.replace('/', File.separatorChar));
        if (f.isAbsolute() || projectFolder == null) {
            return f.toPath().normalize().toFile();
        }
        return new File(projectFolder, f.getPath()).toPath().normalize().toFile();
    }

    /**
     * The file of a physical folder: one below that folder. A path outside it (absolute in every project file
     * before 2026-12-30, or with ..) listed, in a copied project, the original's products, and Remove deleted
     * them. An absolute path into a project of the same layout elsewhere (the project was copied or moved) is
     * taken to the same place below this folder; anything else is null.
     */
    static File confine(final File file, final File folder, final File projectFolder) {
        final Path f = file.toPath().toAbsolutePath().normalize();
        final Path dir = folder.toPath().toAbsolutePath().normalize();
        if (f.startsWith(dir) && !f.equals(dir)) {
            return f.toFile();
        }
        if (projectFolder == null) {
            return null;
        }
        final Path root = projectFolder.toPath().toAbsolutePath().normalize();
        if (!dir.startsWith(root) || dir.equals(root)) {
            return null;
        }
        final Path rel = root.relativize(dir);
        final int n = rel.getNameCount();
        for (int i = f.getNameCount() - n - 1; i >= 0; i--) { // the last match: the deepest copy of the layout
            if (f.subpath(i, i + n).equals(rel)) {
                final Path candidate = dir.resolve(f.subpath(i + n, f.getNameCount()).toString()).normalize();
                if (candidate.startsWith(dir) && !candidate.equals(dir)) {
                    return candidate.toFile();
                }
            }
        }
        return null;
    }

    static boolean isDimap(final File file) {
        return file.getName().toLowerCase(Locale.ROOT).endsWith(".dim");
    }
}
