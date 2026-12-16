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

import java.util.Collection;
import java.util.Objects;

import org.kitodo.data.database.enums.DerivationStatus;

/**
 * What a {@link Derivation} has derived for one source: the output to store,
 * and what the framework keeps about it.
 *
 * <p>
 * Errors that may go away, such as a file that cannot be read, make the
 * result {@link DerivationStatus#DEGRADED}: its output is stored, and the
 * source is derived again by every full check. Warnings are known limits of
 * the output; they do not change the status. A
 * {@link DerivationStatus#FAILED} result has no output: the output stored
 * before is kept.
 *
 * @param <O>
 *            type of the output of the derivation for one source, such as a
 *            row of a table, or a list of rows
 */
public final class DerivationResult<O> {

    /**
     * Maximum length of the errors and of the warnings of a result.
     */
    public static final int MAX_MESSAGE_LENGTH = 1000;

    private final Integer key;
    private final DerivationStatus status;
    private final String error;
    private final String warning;
    private final O output;

    private DerivationResult(Integer key, DerivationStatus status, String error, String warning, O output) {
        this.key = Objects.requireNonNull(key);
        this.status = status;
        this.error = truncateMessage(error);
        this.warning = truncateMessage(warning);
        this.output = output;
    }

    /**
     * Creates the result of a derivation that produced an output.
     *
     * @param <O>
     *            type of the output
     * @param key
     *            key of the source
     * @param output
     *            the derived output
     * @param errors
     *            errors found while deriving; if there are any, the result
     *            is degraded
     * @param warnings
     *            known limits of the output
     * @return the result
     */
    public static <O> DerivationResult<O> of(Integer key, O output, Collection<String> errors, Collection<String> warnings) {
        return new DerivationResult<>(key, errors.isEmpty() ? DerivationStatus.OK : DerivationStatus.DEGRADED,
                formatMessages(errors), formatMessages(warnings), output);
    }

    /**
     * Creates the result of a derivation that failed.
     *
     * @param <O>
     *            type of the output
     * @param key
     *            key of the source
     * @param error
     *            description of the error
     * @return the result
     */
    public static <O> DerivationResult<O> failed(Integer key, String error) {
        return new DerivationResult<>(key, DerivationStatus.FAILED, error, null, null);
    }

    /**
     * Describes an exception for the error of a failed result.
     *
     * @param exception
     *            the exception
     * @return its class name and message
     */
    public static String describeException(Throwable exception) {
        String message = exception.getMessage();
        return exception.getClass().getSimpleName() + (Objects.nonNull(message) ? ": " + message : "");
    }

    /**
     * Joins messages to one text, one per line, cut off at
     * {@value #MAX_MESSAGE_LENGTH} characters.
     *
     * @param messages
     *            the messages
     * @return the text, or {@code null} if there are no messages
     */
    public static String formatMessages(Collection<String> messages) {
        return messages.isEmpty() ? null : truncateMessage(String.join("\n", messages));
    }

    private static String truncateMessage(String message) {
        if (Objects.isNull(message) || message.length() <= MAX_MESSAGE_LENGTH) {
            return message;
        }
        return message.substring(0, MAX_MESSAGE_LENGTH - 1) + "…";
    }

    /**
     * Returns the key of the source.
     *
     * @return the key
     */
    public Integer getKey() {
        return key;
    }

    /**
     * Returns whether the derivation succeeded.
     *
     * @return the status
     */
    public DerivationStatus getStatus() {
        return status;
    }

    /**
     * Returns whether the derivation failed, so that there is no output.
     *
     * @return whether the result is failed
     */
    public boolean isFailed() {
        return status == DerivationStatus.FAILED;
    }

    /**
     * Returns the errors found while deriving.
     *
     * @return the errors, or {@code null}
     */
    public String getError() {
        return error;
    }

    /**
     * Returns the known limits of the output.
     *
     * @return the warnings, or {@code null}
     */
    public String getWarning() {
        return warning;
    }

    /**
     * Returns the derived output.
     *
     * @return the output, or {@code null} if the result is failed
     */
    public O getOutput() {
        return output;
    }
}
