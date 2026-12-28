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
package eu.esa.sar.commons.test;

import org.esa.snap.core.util.SystemUtils;

/**
 * Expected-failure ("xfail") wrapper for checks that reproduce a known, not yet fixed defect.
 * <p>
 * The check is run. If it fails, the defect is still present: the failure is logged and the
 * test passes, so the build stays green while the defect stays documented and exercised.
 * If the check passes, the defect no longer reproduces: an {@link AssertionError} tells the
 * developer to remove the wrapper so the check becomes a normal, enforcing assertion.
 * <p>
 * Defect ids refer to {@code docs/io_modules_review.md} (e.g. "B1").
 */
public final class KnownDefect {

    @FunctionalInterface
    public interface Check {
        void run() throws Exception;
    }

    private KnownDefect() {
    }

    public static void expectFailure(final String defectId, final Check check) {
        try {
            check.run();
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable t) {
            SystemUtils.LOG.info("Known defect " + defectId + " still present: " + t);
            return;
        }
        throw new AssertionError("Known defect " + defectId + " no longer reproduces - it appears fixed. "
                + "Remove the KnownDefect.expectFailure(\"" + defectId + "\", ...) wrapper so the check "
                + "runs as a normal assertion.");
    }
}
