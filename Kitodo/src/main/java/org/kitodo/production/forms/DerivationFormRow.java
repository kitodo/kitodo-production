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

package org.kitodo.production.forms;

import java.io.Serializable;
import java.util.Objects;

import org.kitodo.data.database.derivation.DerivationCounts;
import org.kitodo.production.model.LazyDerivationProblemModel;

/**
 * One row of the table of derivation data on the system page: the counts of
 * the data of one derivation.
 */
public class DerivationFormRow implements Serializable {
    private static final DerivationCounts NO_COUNTS = new DerivationCounts(0, 0, 0, 0, 0, 0, 0, 0);

    private final int jobIndex;
    private final String label;
    private final DerivationCounts counts;
    private final LazyDerivationProblemModel problems;

    /**
     * Creates a row.
     *
     * @param jobIndex
     *            position of the job in the list of
     *            {@link org.kitodo.production.services.derivation.DerivationService#getJobs()}
     * @param label
     *            translated name of the derivation data
     * @param counts
     *            the counts, or {@code null} if they could not be read
     * @param problems
     *            the sources with errors or warnings, or {@code null} if there
     *            are none
     */
    DerivationFormRow(int jobIndex, String label, DerivationCounts counts, LazyDerivationProblemModel problems) {
        this.jobIndex = jobIndex;
        this.label = label;
        this.counts = counts;
        this.problems = problems;
    }

    /**
     * Returns the position of the job in the list of jobs.
     *
     * @return the position
     */
    public int getJobIndex() {
        return jobIndex;
    }

    /**
     * Returns the translated name of the derivation data, shown in the first
     * column.
     *
     * @return the name
     */
    public String getLabel() {
        return label;
    }

    /**
     * Returns the numbers of sources by the state of their derivation data.
     *
     * @return the counts, all zero if they could not be read
     */
    public DerivationCounts getCounts() {
        return Objects.requireNonNullElse(counts, NO_COUNTS);
    }

    /**
     * Returns whether the counts could not be read from the database.
     *
     * @return whether counting failed
     */
    public boolean isCountFailed() {
        return Objects.isNull(counts);
    }

    /**
     * Returns the sources with errors or warnings, loaded page by page.
     *
     * @return the model, or {@code null} if there are none
     */
    public LazyDerivationProblemModel getProblems() {
        return problems;
    }
}
