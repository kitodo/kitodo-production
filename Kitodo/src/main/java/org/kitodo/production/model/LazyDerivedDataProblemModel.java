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

package org.kitodo.production.model;

import static java.lang.Math.toIntExact;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.beans.DerivedBean;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derived.DerivedProblemRow;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.kitodo.data.database.persistence.DerivedDataRegistry;
import org.kitodo.production.forms.DerivedDataFormProblem;
import org.kitodo.production.services.ServiceManager;
import org.primefaces.model.FilterMeta;
import org.primefaces.model.LazyDataModel;
import org.primefaces.model.SortMeta;

/**
 * Loads the rows with problems (errors or warnings) of a table of derived data
 * page by page, so that
 * thousands of them can be listed without reading them all at once. The rows
 * are always in ascending order of the IDs; sorting and filtering are not
 * supported.
 *
 * <p>
 * The page shown is kept, and the database is read only when another page is
 * requested. The tab is re-rendered by polling every few seconds, and reading
 * the rows each time would load the database for nothing. A new model is
 * created when the counts are read again; it takes over the position of the
 * old one, so that the user stays on the page.
 *
 * <p>
 * {@link LazyBeanModel} is not used, as it reads through a bean service with
 * filter strings, which the derived tables do not have.
 */
public class LazyDerivedDataProblemModel extends LazyDataModel<DerivedDataFormProblem> {
    private static final Logger logger = LogManager.getLogger(LazyDerivedDataProblemModel.class);

    /**
     * The bean class of the derived table. The DAO itself is looked up when
     * needed, as it cannot be serialized with the view.
     */
    private final Class<? extends DerivedBean> derivedBeanClass;

    /**
     * Number of rows with problems, as counted together with the
     * other counts of the table.
     */
    private final int total;

    private int first;
    private List<DerivedDataFormProblem> loadedPage;
    private int pageFirst = -1;
    private int pageSize = -1;

    /**
     * Creates a model for the rows with problems of a derived table.
     *
     * @param beanClass
     *            bean class of the derived table
     * @param total
     *            number of rows with problems
     * @param previous
     *            model shown before, whose position is taken over, or
     *            {@code null}
     */
    public LazyDerivedDataProblemModel(Class<? extends DerivedBean> beanClass, long total,
            LazyDerivedDataProblemModel previous) {
        this.derivedBeanClass = beanClass;
        this.total = toIntExact(total);
        if (Objects.nonNull(previous) && previous.first < this.total) {
            this.first = previous.first;
        }
    }

    /**
     * Returns the index of the first row of the page shown, so that the table
     * stays on its page when it is rendered again.
     *
     * @return index of the first row
     */
    public int getFirst() {
        return first;
    }

    /**
     * Sets the index of the first row of the page shown. Called by the table.
     *
     * @param first
     *            index of the first row
     */
    public void setFirst(int first) {
        this.first = first;
    }

    @Override
    public int count(Map<String, FilterMeta> filterBy) {
        return total;
    }

    @Override
    public List<DerivedDataFormProblem> load(int first, int pageSize, Map<String, SortMeta> sortBy,
            Map<String, FilterMeta> filterBy) {
        this.first = first;
        if (Objects.isNull(loadedPage) || first != pageFirst || pageSize != this.pageSize) {
            loadedPage = loadPage(first, pageSize);
            pageFirst = first;
            this.pageSize = pageSize;
        }
        return loadedPage;
    }

    /**
     * Loads a page of rows with problems, with the titles of their
     * processes. Errors are logged and give an empty page.
     */
    private List<DerivedDataFormProblem> loadPage(int first, int pageSize) {
        try {
            DerivedDAO<?> dao = DerivedDataRegistry.getDao(derivedBeanClass);
            List<DerivedProblemRow> rows = dao.getRowsWithProblems(first, pageSize);
            Map<Integer, String> titles = Map.of();
            if (dao.getDerivation().getSourceClass().equals(Process.class)) {
                titles = ServiceManager.getProcessService()
                        .getTitlesByProcessId(rows.stream().map(DerivedProblemRow::id).toList());
            }
            List<DerivedDataFormProblem> problems = new ArrayList<>(rows.size());
            for (DerivedProblemRow row : rows) {
                String description = Stream.of(row.derivedError(), row.derivedWarning())
                        .filter(Objects::nonNull).collect(Collectors.joining("\n"));
                problems.add(new DerivedDataFormProblem(row.id(), titles.getOrDefault(row.id(), ""),
                        row.derivedStatus(), description));
            }
            return problems;
        } catch (DAOException | RuntimeException e) {
            logger.error("Cannot load the rows with problems of {}", derivedBeanClass.getSimpleName(), e);
            return List.of();
        }
    }

    @Override
    public String getRowKey(DerivedDataFormProblem problem) {
        return String.valueOf(problem.getId());
    }

    @Override
    public DerivedDataFormProblem getRowData(String rowKey) {
        if (Objects.isNull(loadedPage)) {
            return null;
        }
        return loadedPage.stream().filter(problem -> Objects.equals(String.valueOf(problem.getId()), rowKey))
                .findFirst().orElse(null);
    }

}
