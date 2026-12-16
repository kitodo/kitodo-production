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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.derivation.Derivation;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.derivation.ProcessIndexDerivation;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * The derivations of the application, each with its {@link DerivationEngine},
 * and the rule whether changed sources are derived at once or by the
 * background job.
 *
 * <p>
 * Up to {@link #getSynchronousLimit()} changed sources are derived
 * synchronously, so that their derivation data is current when the change
 * returns. More sources, such as all processes of a renamed project, are only
 * marked as stale, and the background job derives them. For developers, the
 * method names say which of both happens.
 *
 * <p>
 * The derivations of this module are registered here; other modules register
 * theirs at startup with {@link #registerDerivation}. Saves and removals with
 * {@link BaseDAO} update the derivation data of the registered derivations, see
 * {@link DerivationChangeDetector}.
 */
public final class DerivationRegistry {
    private static final Logger logger = LogManager.getLogger(DerivationRegistry.class);

    private static final DerivationRegistry DERIVATIONS = new DerivationRegistry();

    static {
        DERIVATIONS.registerDerivation(new ProcessIndexDerivation());
    }

    /**
     * Default of {@link #getSynchronousLimit()}.
     */
    public static final int DEFAULT_SYNCHRONOUS_LIMIT = 20;

    private final Map<String, DerivationEngine<?>> enginesByName = new LinkedHashMap<>();
    private volatile int synchronousLimit = DEFAULT_SYNCHRONOUS_LIMIT;
    private volatile Consumer<DerivationEngine<?>> backgroundUpdateListener = engine -> { };
    private volatile Consumer<DerivationEngine<?>> derivationDataChangedListener = engine -> { };

    private DerivationRegistry() {
    }

    /**
     * Returns the derivations of Kitodo.
     *
     * @return the registry of the derivations
     */
    public static DerivationRegistry getDerivations() {
        return DERIVATIONS;
    }

    /**
     * Registers a derivation.
     *
     * @param <O>
     *            type of the output of the derivation for one source
     * @param derivation
     *            the derivation
     * @return the engine of the derivation
     * @throws IllegalArgumentException
     *             if a derivation of the same name is already registered
     */
    public synchronized <O> DerivationEngine<O> registerDerivation(Derivation<O> derivation) {
        String name = derivation.getType().getName();
        if (enginesByName.containsKey(name)) {
            throw new IllegalArgumentException("Derivation " + name + " is already registered");
        }
        DerivationEngine<O> engine = new DerivationEngine<>(derivation, this::notifyDerivationDataChanged);
        enginesByName.put(name, engine);
        return engine;
    }

    /**
     * Returns the engines of all registered derivations, in the order of
     * registration.
     *
     * @return the engines
     */
    public synchronized List<DerivationEngine<?>> getAllEngines() {
        return new ArrayList<>(enginesByName.values());
    }

    /**
     * Returns the engine of a derivation.
     *
     * @param derivationName
     *            name of the derivation
     * @return the engine
     * @throws IllegalArgumentException
     *             if no derivation of that name is registered
     */
    public synchronized DerivationEngine<?> getEngineByName(String derivationName) {
        DerivationEngine<?> engine = enginesByName.get(derivationName);
        if (Objects.isNull(engine)) {
            throw new IllegalArgumentException("No derivation registered with name " + derivationName);
        }
        return engine;
    }

    /**
     * Sets up to how many changed sources are derived synchronously.
     *
     * @param limit
     *            the limit; a single source is always derived synchronously
     */
    public void setSynchronousLimit(int limit) {
        synchronousLimit = Math.max(0, limit);
    }

    /**
     * Returns up to how many changed sources are derived synchronously.
     *
     * @return the limit
     */
    public int getSynchronousLimit() {
        return synchronousLimit;
    }

    /**
     * Sets who is told that sources of a derivation were marked as stale, to
     * start the background job.
     *
     * @param listener
     *            the listener, or {@code null} for none
     */
    public void setBackgroundUpdateListener(Consumer<DerivationEngine<?>> listener) {
        backgroundUpdateListener = Objects.nonNull(listener) ? listener : engine -> { };
    }

    /**
     * Sets who is told that outputs or states of a derivation have changed,
     * for example to count them again.
     *
     * @param listener
     *            the listener, or {@code null} for none
     */
    public void setDerivationDataChangedListener(Consumer<DerivationEngine<?>> listener) {
        derivationDataChangedListener = Objects.nonNull(listener) ? listener : engine -> { };
    }

    private void notifyDerivationDataChanged(DerivationEngine<?> engine) {
        try {
            derivationDataChangedListener.accept(engine);
        } catch (RuntimeException e) {
            logger.warn("Could not report changed derivation data", e);
        }
    }

    /**
     * Marks the given sources as stale and tells the background job to derive
     * them. Never fails: errors are logged.
     *
     * @param engine
     *            engine of the derivation
     * @param keys
     *            keys of the sources
     */
    public void deriveInBackground(DerivationEngine<?> engine, Collection<Integer> keys) {
        try {
            long marked = engine.markStale(keys);
            logger.debug("Marked {} sources of {} data as stale", marked, engine.getName());
            backgroundUpdateListener.accept(engine);
        } catch (DAOException | RuntimeException e) {
            logger.error("Could not mark {} sources of {} data as stale", keys.size(), engine.getName(), e);
        }
    }

    /**
     * Derives the given sources synchronously, if they are at most
     * {@link #getSynchronousLimit()}, and in the background otherwise. Never
     * fails: errors are logged.
     *
     * @param engine
     *            engine of the derivation
     * @param keys
     *            keys of the sources
     */
    public void deriveSynchronouslyOrInBackground(DerivationEngine<?> engine, Collection<Integer> keys) {
        List<Integer> distinct = keys.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return;
        }
        // a single source is always derived synchronously
        if (distinct.size() <= Math.max(1, synchronousLimit)) {
            engine.deriveAfterSave(distinct);
        } else {
            deriveInBackground(engine, distinct);
        }
    }
}
