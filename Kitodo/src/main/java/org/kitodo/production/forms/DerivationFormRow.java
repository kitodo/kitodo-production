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

import org.kitodo.production.model.LazyDerivationProblemModel;

/**
 * One row of the table of derivation data on the system page: the counts of one
 * table of derivation data, or another job.
 */
public class DerivationFormRow implements Serializable {
    private final int jobIndex;
    private final String label;
    private final boolean table;
    private long ok;
    private long degraded;
    private long failed;
    private long warned;
    private long missing;
    private long outdated;
    private long stale;
    private long outdatedOrStale;
    private boolean countFailed;
    private LazyDerivationProblemModel lazyProblemModel;

    DerivationFormRow(int jobIndex, String label, boolean table) {
        this.jobIndex = jobIndex;
        this.label = label;
        this.table = table;
    }

    /**
     * Returns the position of the job in the list of {@link
     * org.kitodo.production.services.derivation.DerivationService#getJobs()}.
     *
     * @return the position
     */
    public int getJobIndex() {
        return jobIndex;
    }

    /**
     * Returns the translated name of the derived table or job, shown in the
     * first column.
     *
     * @return the name
     */
    public String getLabel() {
        return label;
    }

    /**
     * Returns whether the job keeps a table of derivation data, so that there are row
     * counts and a full rebuild is possible.
     *
     * @return whether it is a table
     */
    public boolean isTable() {
        return table;
    }

    /**
     * Returns the number of rows that were derived completely.
     *
     * @return the number of rows
     */
    public long getOk() {
        return ok;
    }

    /**
     * Returns the number of rows that were derived incompletely, for example
     * because a file could not be read.
     *
     * @return the number of rows
     */
    public long getDegraded() {
        return degraded;
    }

    /**
     * Returns the number of rows whose last derivation failed.
     *
     * @return the number of rows
     */
    public long getFailed() {
        return failed;
    }

    /**
     * Returns the number of rows that were derived completely, but have
     * warnings, for example because search tokens were truncated. They are
     * included in {@link #getOk()}.
     *
     * @return the number of rows
     */
    public long getWarned() {
        return warned;
    }

    /**
     * Returns the number of rows shown in the list of problems: incomplete
     * rows, which have errors, and complete rows with warnings.
     *
     * @return the number of rows
     */
    public long getProblemCount() {
        return degraded + failed + warned;
    }

    /**
     * Returns the number of source rows that have no derived row yet.
     *
     * @return the number of rows
     */
    public long getMissing() {
        return missing;
    }

    /**
     * Returns the number of rows created by an older version of the derivation
     * logic.
     *
     * @return the number of rows
     */
    public long getOutdated() {
        return outdated;
    }

    /**
     * Returns the number of rows whose source data has changed, waiting to be
     * derived again in the background, for example after a project was renamed or
     * a full rebuild was started.
     *
     * @return the number of rows
     */
    public long getStale() {
        return stale;
    }

    /**
     * Returns the number of rows that are outdated or stale, each counted once.
     *
     * @return the number of rows
     */
    public long getOutdatedOrStale() {
        return outdatedOrStale;
    }

    /**
     * Returns whether the counts could not be read.
     *
     * @return whether counting failed
     */
    public boolean isCountFailed() {
        return countFailed;
    }

    /**
     * Returns the incomplete rows with their errors, loaded page by page, or
     * {@code null} if there are none.
     *
     * @return the incomplete rows, or {@code null}
     */
    public LazyDerivationProblemModel getProblems() {
        return lazyProblemModel;
    }

    /**
     * Sets the numbers of derived rows per status, as read from the database.
     */
    void setCounts(long ok, long degraded, long failed, long warned, long missing, long outdated, long stale,
            long outdatedOrStale) {
        this.ok = ok;
        this.degraded = degraded;
        this.failed = failed;
        this.warned = warned;
        this.missing = missing;
        this.outdated = outdated;
        this.stale = stale;
        this.outdatedOrStale = outdatedOrStale;
    }

    /**
     * Marks that the counts could not be read.
     */
    void setCountFailed() {
        this.countFailed = true;
    }

    /**
     * Sets the model of the incomplete rows with their errors, loaded page by
     * page.
     */
    void setProblems(LazyDerivationProblemModel lazyProblemModel) {
        this.lazyProblemModel = lazyProblemModel;
    }
}
