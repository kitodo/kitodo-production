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

package org.kitodo.data.database.derivation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class DerivationWriteOrderTest {

    private final DerivationWriteOrder writeOrder = new DerivationWriteOrder();

    @Test
    public void shouldDropRowReadBeforeLaterWrite() {
        long backgroundRead = writeOrder.startRead();
        long saveRead = writeOrder.startRead();
        write(5, saveRead);
        writeOrder.finishRead(saveRead);

        writeOrder.lock();
        try {
            assertTrue(writeOrder.isSuperseded(5, backgroundRead));
            assertFalse(writeOrder.isSuperseded(6, backgroundRead));
        } finally {
            writeOrder.unlock();
        }
        writeOrder.finishRead(backgroundRead);
    }

    @Test
    public void shouldWriteLaterReadEvenIfEarlierReadWroteFirst() {
        long earlierRead = writeOrder.startRead();
        long laterRead = writeOrder.startRead();
        write(5, earlierRead);
        writeOrder.finishRead(earlierRead);

        writeOrder.lock();
        try {
            assertFalse(writeOrder.isSuperseded(5, laterRead));
        } finally {
            writeOrder.unlock();
        }
        writeOrder.finishRead(laterRead);
    }

    @Test
    public void shouldDropRowsReadBeforeFloor() {
        long earlierRead = writeOrder.startRead();
        writeOrder.lock();
        try {
            writeOrder.raiseFloor(writeOrder.nextSequence());
        } finally {
            writeOrder.unlock();
        }
        long laterRead = writeOrder.startRead();

        writeOrder.lock();
        try {
            assertTrue(writeOrder.isSuperseded(5, earlierRead));
            assertFalse(writeOrder.isSuperseded(5, laterRead));
        } finally {
            writeOrder.unlock();
        }
        writeOrder.finishRead(earlierRead);
        writeOrder.finishRead(laterRead);
    }

    @Test
    public void shouldKeepRecordWhileOlderReadIsInProgress() {
        long backgroundRead = writeOrder.startRead();
        // written and released while the background read is in progress
        writeOrder.lock();
        try {
            writeOrder.recordWrite(5, writeOrder.nextSequence());
        } finally {
            writeOrder.unlock();
        }
        // another write releases the lock, which forgets only records no read needs
        long otherRead = writeOrder.startRead();
        write(6, otherRead);
        writeOrder.finishRead(otherRead);

        writeOrder.lock();
        try {
            assertTrue(writeOrder.isSuperseded(5, backgroundRead));
        } finally {
            writeOrder.unlock();
        }
        writeOrder.finishRead(backgroundRead);
    }

    private void write(Integer sourceId, long readSequence) {
        writeOrder.lock();
        try {
            assertFalse(writeOrder.isSuperseded(sourceId, readSequence));
            writeOrder.recordWrite(sourceId, readSequence);
        } finally {
            writeOrder.unlock();
        }
    }
}
