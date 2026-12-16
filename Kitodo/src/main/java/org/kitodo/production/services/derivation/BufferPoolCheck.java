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

package org.kitodo.production.services.derivation;

import java.text.NumberFormat;
import java.util.Locale;

/**
 * Compares the size of the InnoDB buffer pool of the database with the size of
 * the derivation tables.
 *
 * <p>
 * A fulltext search reads the row of every hit, so a search with many hits
 * reads a large part of the derivation table. If the table does not fit into the
 * buffer pool, these rows are read from disk again and again, and such searches
 * take seconds instead of a fraction of a second. 
 *
 * @param bufferPoolSize
 *            size of the buffer pool in bytes
 * @param derivationDataSize
 *            size of the derivation tables with their indexes in bytes
 */
public record BufferPoolCheck(long bufferPoolSize, long derivationDataSize) {

    /**
     * Recommended sizes are rounded up to a multiple of this, 128 MiB, which is
     * the default chunk size by which the buffer pool grows.
     */
    private static final long ROUNDING = 128L << 20;

    /**
     * Returns whether the buffer pool is too small for fast searches.
     *
     * @return whether the buffer pool is smaller than the derivation tables
     */
    public boolean isTooSmall() {
        return bufferPoolSize < derivationDataSize;
    }

    /**
     * Returns the recommended size of the buffer pool: the size of the
     * derivation tables, plus a quarter for the other tables used when searching and for
     * growth, rounded up to a multiple of 128 MiB.
     *
     * @return the recommended size in bytes
     */
    public long getRecommendedSize() {
        long withMargin = derivationDataSize + derivationDataSize / 4;
        return Math.max(ROUNDING, (withMargin + ROUNDING - 1) / ROUNDING * ROUNDING);
    }

    /**
     * Formats a size in bytes for humans, in MB below 1 GB and in GB with one
     * decimal place above, for example "384 MB" or "1.5 GB". MB and GB are meant
     * as 2^20 and 2^30 bytes, as in the MariaDB configuration.
     *
     * @param bytes
     *            the size
     * @param locale
     *            locale for the decimal separator
     * @return the formatted size
     */
    public static String formatSize(long bytes, Locale locale) {
        if (bytes < 1L << 30) {
            return NumberFormat.getIntegerInstance(locale).format((bytes + (1L << 19)) >> 20) + " MB";
        }
        NumberFormat format = NumberFormat.getNumberInstance(locale);
        format.setMinimumFractionDigits(0);
        format.setMaximumFractionDigits(1);
        return format.format(bytes / (double) (1L << 30)) + " GB";
    }
}
