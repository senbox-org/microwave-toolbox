/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package org.csa.rstb.polarimetric.rcp.actions;

import com.bc.ceres.core.runtime.internal.IOHelper;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.SnapFileFilter;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.rcp.util.Dialogs;

import javax.swing.*;
import java.awt.event.ActionEvent;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.function.Predicate;
import java.util.prefs.Preferences;

//@ActionID(category = "Raster", id = "LaunchPolsarProAction" )
//@ActionRegistration(
//        displayName = "#CTL_LaunchPolsarProAction_MenuText",
//        popupText = "#CTL_LaunchPolsarProAction_MenuText",
//        lazy = true
//)
//@ActionReference(path = "Menu/Radar/Polarimetric", position = 50, separatorAfter = 51)
//@NbBundle.Messages({
//        "CTL_LaunchPolsarProAction_MenuText=Launch PolSARPro",
//        "CTL_LaunchPolsarProAction_ShortDescription=Start PolSARPro application"
//})
/**
 * This action launches PolSARPro
 */
public class LaunchPolsarProAction extends AbstractAction {

    private final static String PolsarProPathStr = "external.polsarpro.path";
    private final static String TCLPathStr = "external.TCL.path";
    private final static String LAST_POLSARPRO_DIR_KEY = "snap.polsarpro.dir";

    /**
     * Launches PolSARPro
     * Invoked when a command action is performed.
     *
     * @param event the command event.
     */
    @Override
    public void actionPerformed(ActionEvent event) {
        final Preferences pref = SnapApp.getDefault().getPreferences();

        // find tcl wish
        Path tclFile = Path.of(pref.get(TCLPathStr, ""));

        if (!Files.exists(tclFile)) {
            tclFile = findTCLWish();
            if (Files.exists(tclFile))
                pref.put(TCLPathStr, tclFile.toAbsolutePath().toString());
        }

        // find polsar pro
        Path polsarProFile = Path.of(pref.get(PolsarProPathStr, ""));

        if (!Files.exists(polsarProFile)) {
            polsarProFile = findPolsarPro();
        }
        if (!Files.exists(polsarProFile)) {
            // ask for location
            polsarProFile = Dialogs.requestFileForOpen("PolSARPro Location", false,
                                                       new SnapFileFilter("PolSARPro TCL", new String[]{".tcl"}, "PolSARPro"),
                                                       LAST_POLSARPRO_DIR_KEY);
        }
        if (Files.exists(polsarProFile)) {
            externalExecute(polsarProFile, tclFile);

            // save location
            pref.put(PolsarProPathStr, polsarProFile.toAbsolutePath().toString());
        }
    }

    private static void externalExecute(final Path prog, final Path tclWishFile) {

        final Thread worker = new Thread() {

            @Override
            public void run() {
                try {

                    if (Files.exists(tclWishFile)) {
                        if (Files.exists(prog)) {
                            String command = tclWishFile.toAbsolutePath().toString() + ' ' + '"' + prog.toAbsolutePath() + '"';
                            SystemUtils.LOG.info("Launching PolSARPro: " + command);
                            final Process proc = Runtime.getRuntime().exec(command, null,prog.getParent().toFile());

                            outputTextBuffers(new BufferedReader(new InputStreamReader(proc.getInputStream())));
                            outputTextBuffers(new BufferedReader(new InputStreamReader(proc.getErrorStream())));
                        }
                        else {
                            Dialogs.showError("The file: " + prog.toAbsolutePath() + " does not exist.");
                        }
                    }
                    else {
                        Dialogs.showError("Cannot find TCL wish.exe to launch PolSARPro");
                    }
                } catch (Exception e) {
                    Dialogs.showError("Unable to launch PolSARPro:" + e.getMessage());
                }
            }
        };
        worker.start();
    }

    private static Path findTCLWish() {
        Path progFiles = Path.of("C:\\Program Files (x86)\\TCL\\bin");
        if (!Files.exists(progFiles))
            progFiles = Path.of("C:\\Program Files\\TCL\\bin");
        if (!Files.exists(progFiles))
            progFiles = Path.of("C:\\TCL\\bin");
        if (Files.exists(progFiles)) {
            final Collection<Path> files = IOHelper.listFiles(progFiles);
            if(files != null) {
                for (Path file : files) {
                    final String name = file.getFileName().toString().toLowerCase();
                    if (name.equals("wish.exe")) {
                        return file;
                    }
                }
            }
        }
        return Path.of("");
    }

    private static Path findPolsarPro() {
        Path progFiles = Path.of("C:\\Program Files (x86)");
        if (!Files.exists(progFiles))
            progFiles = Path.of("C:\\Program Files");
        if (Files.exists(progFiles)) {
            final Collection<Path> progs = IOHelper.listFiles(progFiles,new PolsarFileFilter());
            if(progs != null) {
                for (Path prog : progs) {
                    final Collection<Path> fileList = IOHelper.listFiles(prog,new PolsarFileFilter());
                    if(fileList != null) {
                        for (Path file : fileList) {
                            if (file.getFileName().toString().toLowerCase().endsWith("tcl")) {
                                return file;
                            }
                        }
                    }
                }
            }
        }
        return Path.of("");
    }

    private static class PolsarFileFilter implements Predicate<Path> {

        public boolean test(Path dir) {

            return dir.getFileName().toString().toLowerCase().startsWith("polsar");
        }
    }

    private static boolean outputTextBuffers(BufferedReader in) throws IOException {
        char c;
        boolean hasData = false;
        while ((c = (char) in.read()) != -1 && c != 65535) {
            //errStr += c;
            System.out.print(c);
            hasData = true;
        }
        return hasData;
    }
}
