/*
 * (c) Kitodo. Key to digital objects e. V. <contact@kitodo.org>
 *
 * This file is part of the Kitodo project.
 *
 * It is licensed under GNU General Public License version 3 or later.
 *
 * For the full copyright and license information, please read the
 * GPL3-License.txt file that was distributed with this source code.
 */

package org.kitodo.production.services.derived;

import java.time.Instant;

/**
 * Outcome of the runs of a {@link DerivedDataJob}, for the derived data tab of
 * the system page.
 *
 * @param name
 *            name of the job
 * @param lastSuccess
 *            when the last successful run ended, or {@code null}
 * @param lastFailure
 *            when the last failed run ended, or {@code null}
 * @param lastError
 *            error of the last failed run, or {@code null}
 */
public record DerivedDataJobStatus(String name, Instant lastSuccess, Instant lastFailure, String lastError) {
}
