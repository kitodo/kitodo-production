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

package org.kitodo.data.database.persistence;

import java.util.HashMap;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps the writes of a derived table in the order of the reads they were
 * computed from, so that a row computed from old data never overwrites a row
 * computed from newer data.
 *
 * <p> Every derivation takes a sequence number with {@link #startRead()}
 * before it reads the source data, and gives it back with
 * {@link #finishRead(long)}. Reading and computing need no lock, so a slow
 * read, such as a meta.xml file on a network drive, blocks nobody. Rows are
 * written under the short {@link #lock()}: a row is only written if no row
 * read later has been written for the same source ID, see
 * {@link #isSuperseded(Integer, long)}, and the writer records its sequence
 * number with {@link #recordWrite(Integer, long)}. Marking rows as stale and
 * removing rows record a new sequence number in the same way, so that a row
 * read before the source change does not undo the mark or create the row
 * again.
 *
 * <p> This is correct because a change of the source data is committed before
 * the sequence number of the write or mark that follows it is taken. Every
 * read with a lower number may have read the old data, every read with a
 * higher number reads the new data.
 *
 * <p> The numbers recorded are only needed as long as a read with a lower
 * number is still in progress, so the map stays small. Like the lock, this
 * only works within one Kitodo instance, which is the only supported setup.
 */
class DerivedWriteOrder {

    private final ReentrantLock writeLock = new ReentrantLock(true);

    /**
     * Last sequence number handed out. Guarded by {@code this}, together with
     * {@link #readsInProgress}, so that a number is never handed out without
     * being registered.
     */
    private long sequence;

    /**
     * Sequence numbers of the reads in progress. Guarded by {@code this}.
     */
    private final NavigableSet<Long> readsInProgress = new TreeSet<>();

    /**
     * Highest sequence number written or marked for each source ID. Guarded by
     * {@link #writeLock}.
     */
    private final Map<Integer, Long> lastWritten = new HashMap<>();

    /**
     * Rows read before this sequence number are not written at all, after all
     * rows have been marked as stale. Guarded by {@link #writeLock}.
     */
    private long floor;

    /**
     * Starts a read of source data. Must be called before the source data is
     * read, and followed by {@link #finishRead(long)}.
     *
     * @return the sequence number of the read
     */
    synchronized long startRead() {
        long readSequence = ++sequence;
        readsInProgress.add(readSequence);
        return readSequence;
    }

    /**
     * Finishes a read, after its rows have been written or dropped.
     *
     * @param readSequence
     *            the sequence number from {@link #startRead()}
     */
    synchronized void finishRead(long readSequence) {
        readsInProgress.remove(readSequence);
    }

    /**
     * Returns a new sequence number for a change that is not computed from a
     * read, such as marking rows as stale. Call it with the lock held, after
     * the change of the source data has been committed.
     *
     * @return the sequence number
     */
    synchronized long nextSequence() {
        return ++sequence;
    }

    /**
     * Returns the lowest sequence number of a read in progress, or
     * {@link Long#MAX_VALUE} if there is none.
     */
    private synchronized long oldestReadInProgress() {
        return readsInProgress.isEmpty() ? Long.MAX_VALUE : readsInProgress.first();
    }

    /**
     * Acquires the write lock. The lock is fair, so a waiting save goes before
     * the next write of a background job.
     */
    void lock() {
        writeLock.lock();
    }

    /**
     * Releases the write lock, after forgetting the sequence numbers no read in
     * progress can be older than.
     */
    void unlock() {
        try {
            if (writeLock.getHoldCount() == 1 && !lastWritten.isEmpty()) {
                long oldest = oldestReadInProgress();
                lastWritten.values().removeIf(written -> written < oldest);
            }
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Returns whether the row of a source ID, computed from the read with the
     * given sequence number, must not be written, because a row from a later
     * read has been written or the row has been marked or removed since. Call
     * it with the lock held.
     *
     * @param sourceId
     *            ID of the source row
     * @param readSequence
     *            the sequence number of the read
     * @return whether the row is superseded
     */
    boolean isSuperseded(Integer sourceId, long readSequence) {
        return readSequence < floor || lastWritten.getOrDefault(sourceId, 0L) > readSequence;
    }

    /**
     * Records that the row of a source ID has been written, marked or removed
     * with the given sequence number. Call it with the lock held.
     *
     * @param sourceId
     *            ID of the source row
     * @param writeSequence
     *            the sequence number of the read or change
     */
    void recordWrite(Integer sourceId, long writeSequence) {
        lastWritten.merge(sourceId, writeSequence, Math::max);
    }

    /**
     * Drops the rows of all reads with a lower sequence number, after all rows
     * have been marked as stale. Call it with the lock held.
     *
     * @param writeSequence
     *            the sequence number of the change
     */
    void raiseFloor(long writeSequence) {
        floor = Math.max(floor, writeSequence);
    }
}
