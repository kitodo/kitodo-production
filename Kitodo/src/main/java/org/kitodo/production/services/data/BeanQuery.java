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

package org.kitodo.production.services.data;

import java.text.CharacterIterator;
import java.text.StringCharacterIterator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.kitodo.data.database.beans.BaseBean;
import org.kitodo.data.database.beans.DerivationProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Role;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.derivation.ProcessTokens;
import org.kitodo.data.database.fulltext.FulltextFunctionContributor;
import org.kitodo.production.enums.ProcessState;
import org.kitodo.production.services.ServiceManager;
import org.primefaces.model.SortOrder;

/**
 * Provides programmatic composition of Hibernate queries.
 */
public class BeanQuery {
    private static final Pattern EXPLICIT_ID_SEARCH = Pattern.compile("id:(\\d+)");
    private static final String FULLTEXT_ALIAS = "derivationProcess";
    private static final String JOIN_LAST_TASK = "process.tasks lastTask WITH "
            + "(lastTask.processingBegin IS NOT NULL OR lastTask.processingEnd IS NOT NULL) "
            + "AND (CASE WHEN lastTask.processingBegin IS NOT NULL AND lastTask.processingEnd IS NOT NULL "
            + "THEN CASE WHEN lastTask.processingBegin > lastTask.processingEnd THEN lastTask.processingBegin ELSE lastTask.processingEnd "
            + "END WHEN lastTask.processingBegin IS NOT NULL THEN lastTask.processingBegin "
            + "ELSE lastTask.processingEnd END) = (SELECT MAX(CASE "
            + "WHEN task.processingBegin IS NOT NULL AND task.processingEnd IS NOT NULL "
            + "THEN CASE WHEN task.processingBegin > task.processingEnd THEN task.processingBegin ELSE task.processingEnd END "
            + "WHEN task.processingBegin IS NOT NULL THEN task.processingBegin "
            + "ELSE task.processingEnd END) FROM Task task WHERE task.process = process "
            + "AND (task.processingBegin IS NOT NULL OR task.processingEnd IS NOT NULL))";
    private final FilterService filterService = ServiceManager.getFilterService();
    private final Class<? extends BaseBean> beanClass;
    private final String className;
    private final String varName;
    private final Collection<String> innerJoins = new ArrayList<>();
    private final Collection<String> leftJoins = new ArrayList<>();
    private final Collection<String> restrictions = new ArrayList<>();
    private final List<String> restrictionAlternatives = new ArrayList<>();
    private Pair<String, String> sorting;
    private final List<FulltextQueryPart> fulltextQueries = new ArrayList<>();
    private final Map<String, Object> parameters = new HashMap<>();

    /**
     * Constructor. Creates a new query builder instance.
     * 
     * @param beanClass
     *            class of beans to search for
     */
    public BeanQuery(Class<? extends BaseBean> beanClass) {
        this.beanClass = beanClass;
        className = beanClass.getSimpleName();
        varName = className.toLowerCase();
        sorting = Pair.of(varName + ".id", "ASC");
    }

    private String uniqueParameterName(String field) {
        String baseName = varName(field);
        String parameterName = baseName;
        int count = 2;

        while (parameters.containsKey(parameterName)) {
            parameterName = baseName + count++;
        }

        return parameterName;
    }

    /**
     * Requires that the hits in a specific field must have a specific value.
     * 
     * @param fieldName
     *            class field that must have the specified value
     * @param value
     *            value that the field must have
     */
    public void addBooleanRestriction(String fieldName, Boolean value) {
        String joker = varName(fieldName);
        restrictions.add(varName + '.' + fieldName + " = :" + joker);
        parameters.put(joker, value);
    }

    /**
     * Add an explicit inner join to the query.
     * Example: query.addInnerJoin("p.project proj");
     */
    public void addInnerJoin(String join) {
        innerJoins.add(varName + "." + join);
    }

    /**
     * Requires that the hits must correspond to any of the specified values in
     * the specified class field.
     * 
     * @param fieldName
     *            class field in which the value must be
     * @param values
     *            value that the class field must accept one of
     */
    public void addInCollectionRestriction(String fieldName, Collection<?> values) {
        String parameterName = uniqueParameterName(fieldName);
        restrictions.add(varName + '.' + fieldName + " IN (:" + parameterName + ')');
        parameters.put(parameterName, values);
    }

    /**
     * Requires that the hits in a specific field must have a specific value.
     * 
     * @param field
     *            field that must have the specified value
     * @param value
     *            value that the field must have
     */
    public void addIntegerRestriction(String field, int value) {
        String parameterName = varName(field);
        restrictions.add(varName + '.' + field + " = :" + parameterName);
        parameters.put(parameterName, value);
    }

    /**
     * Requires that the hits do not correspond to any of the specified values
     * in the specified database field ​​(exclusion).
     * 
     * @param field
     *            field in which the value must not be
     * @param values
     *            value that the field must not accept
     */
    public void addNotInCollectionRestriction(String field, Collection<Integer> values) {
        String parameterName = uniqueParameterName(field);
        restrictions.add(varName + '.' + field + " NOT IN (:" + parameterName + ')');
        parameters.put(parameterName, values);
    }

    /**
     * Requires that the value in the given field is {@code null}.
     * 
     * @param field
     *            field that should be {@code null}
     */
    public void addNullRestriction(String field) {
        restrictions.add(varName + '.' + field + " IS NULL");
    }

    /**
     * Requires that the value in the given field is not {@code null}.
     *
     * @param field field that should be not {@code null}
     */
    public void addNotNullRestriction(String field) {
        restrictions.add(varName + '.' + field + " IS NOT NULL");
    }

    /**
     * Requires that hits in a specific field must contain specific string.
     * 
     * @param field
     *            field that must have the specified string
     * @param value
     *            string that must be contained in the field
     */
    public void addStringRestriction(String field, String value) {
        String parameterName = varName(field);
        restrictions.add(varName + '.' + field + " = :" + parameterName);
        parameters.put(parameterName, value);
    }

    /**
     * Requires that a member with the given ID is in the {@code @ManyToMany}
     * relationship.
     * 
     * @param xField
     *            name of {@code @ManyToMany}-mapped field
     * @param id
     *            ID of required member
     */
    public void addXIdRestriction(String xField, Integer id) {
        String otherName = varName(xField).replaceFirst("s$", "");
        String joker = otherName.concat("Id");
        innerJoins.add(varName + "." + xField + " AS " + otherName + " WITH " + otherName + ".id = :" + joker);
        parameters.put(joker, id);
    }

    /**
     * Requires that the search only finds objects where the user input either
     * matches the record number or is part of the <i>title</i>. Title here
     * means the label. If the input is not a number, the first option is
     * omitted.
     * 
     * @param searchInput
     *            single line input by the user
     */
    public void forIdOrInTitle(String searchInput) {
        if (searchInput.startsWith("\"") && searchInput.endsWith("\"")) {
            searchInput = searchInput.substring(1, searchInput.length() - 1);
        }
        String searchInputAnywhere = '%' + searchInput + '%';
        try {
            Matcher idSearchInput = EXPLICIT_ID_SEARCH.matcher(searchInput);
            if (idSearchInput.matches()) {
                Integer expectedId = Integer.valueOf(idSearchInput.group(1));
                if (className.equals("Task")) {
                    restrictions.add(varName + ".process.id = :id");
                } else {
                    restrictions.add(varName + ".id = :id");
                }
                parameters.put("id", expectedId);
            } else {
                Integer possibleId = Integer.valueOf(searchInput);
                restrictions.add('(' + varName + ".id = :possibleId OR " + varName + ".title LIKE :searchInput)");
                parameters.put("possibleId", possibleId);
                parameters.put("searchInput", searchInputAnywhere);
            }
        } catch (NumberFormatException e) {
            restrictions.add(varName + ".title LIKE :searchInput");
            parameters.put("searchInput", searchInputAnywhere);
        }
    }

    /**
     * Applies the fulltext filters entered by the user. The query is joined with
     * the derived table {@code derivation_process}, and the filters become one
     * fulltext query in boolean mode on its fulltext column. Processes that do
     * not have a row in that table yet are not found by a fulltext search; the
     * rows are created when a process is saved and by the background job.
     *
     * <p>
     * Filters for the same field, for example {@code "process:First"} and
     * {@code "process:Second"}, or the same metadata key, are alternatives: one
     * of them must match. All other filters must match: free words, filters for
     * different fields, and negated filters.
     *
     * <p>
     * If there are no fulltext filters, nothing is added. If a filter that must
     * match cannot be expressed, for example a metadata filter with a too short
     * key and no value, nothing is found.
     *
     * @param field
     *            the field of the queried bean that holds the process ID, for
     *            example "id" for processes or "process.id" for tasks
     */
    public void applyFulltextRestriction(String field) {
        List<FulltextQueryPart> parts = new ArrayList<>(fulltextQueries);
        fulltextQueries.clear();
        if (requiresFilterThatMatchesNothing(parts)) {
            restrictions.add(DatabaseQueryPart.SQL_FALSE);
            return;
        }
        String query = buildFulltextQuery(parts);
        if (Objects.isNull(query)) {
            return;
        }
        innerJoins.add(
            DerivationProcess.class.getSimpleName() 
            + ' ' + FULLTEXT_ALIAS 
            + " ON " + FULLTEXT_ALIAS
            + ".id = " + varName 
            + '.' + field
        );
        restrictions.add(FulltextFunctionContributor.getFulltextMatchHql(FULLTEXT_ALIAS + ".tokens", query));
    }

    /**
     * Returns whether a filter that must match cannot match any process, so
     * that nothing can be found. An alternative that matches nothing does not
     * matter if another alternative of the same field can match, and a negated
     * filter that matches nothing excludes nothing.
     *
     * @param parts
     *            the fulltext filters entered by the user
     * @return whether nothing can be found
     */
    private static boolean requiresFilterThatMatchesNothing(List<FulltextQueryPart> parts) {
        Map<String, Boolean> groupCanMatch = new HashMap<>();
        for (FulltextQueryPart part : parts) {
            String group = part.getAlternativesGroup();
            if (Objects.nonNull(group)) {
                groupCanMatch.merge(group, !part.matchesNothing(), Boolean::logicalOr);
            }
        }
        return groupCanMatch.containsValue(Boolean.FALSE);
    }

    /**
     * Combines the fulltext filters into one fulltext query in boolean mode, for
     * example {@code "process:Map|process:Atlas" Berlin -Hamburg} into
     *
     * <pre>
     * +(berlin _berlin* __nilreb*) +((_map* __pam*) (_atlas* __salta*)) -(hamburg _hamburg* __grubmah*)
     * </pre>
     *
     * <p>
     * If all filters are negated, the token that every row has is required
     * instead, see {@link ProcessTokens#getAllRowsToken()}, as a query with only excluded terms finds nothing.
     *
     * @param parts
     *            the fulltext filters entered by the user
     * @return the query, or {@code null} if there is nothing to search for, for
     *         example because all words are too short
     */
    private static String buildFulltextQuery(List<FulltextQueryPart> parts) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        List<String> negated = new ArrayList<>();
        for (FulltextQueryPart part : parts) {
            String query = part.buildQuery();
            if (Objects.isNull(query)) {
                continue;
            }
            if (part.isNegated()) {
                negated.add(query);
            } else {
                String group = Objects.requireNonNullElse(part.getAlternativesGroup(), "#" + groups.size());
                groups.computeIfAbsent(group, unused -> new ArrayList<>()).add(query);
            }
        }
        List<String> positive = new ArrayList<>();
        for (List<String> alternatives : groups.values()) {
            positive.add(alternatives.size() == 1 ? alternatives.getFirst()
                    : '(' + String.join(" ", alternatives) + ')');
        }
        if (positive.isEmpty() && negated.isEmpty()) {
            return null;
        }
        List<String> required = positive.isEmpty() ? List.of(ProcessTokens.getAllRowsToken()) : positive;
        return Stream.concat(
                required.stream().map(query -> "+" + query),
                negated.stream().map(query -> "-" + query)
            ).collect(Collectors.joining(" "));
    }

    /**
     * Requires that the query only find objects owned by the specified client.
     * 
     * @param sessionClientId
     *            client record number
     */
    public void restrictToClient(int sessionClientId) {
        switch (className) {
            case "Docket":
            case "Project":
            case "Ruleset":
            case "Template":
            case "Workflow":
                restrictions.add(varName + ".client.id = :sessionClientId");
                break;
            case "Process":
                restrictions.add(varName + ".project.client.id = :sessionClientId");
                break;
            case "Task":
                restrictions.add(varName + ".process.project.client.id = :sessionClientId");
                break;
            default:
                throw new IllegalStateException("BeanQuery.restrictToClient() not yet implemented for ".concat(
                    className));
        }
        parameters.put("sessionClientId", sessionClientId);
    }

    /**
     * Requires that the search only finds processes that are not yet completed.
     */
    public void restrictToNotCompletedProcesses() {
        restrictions.add('(' + varName + ".sortHelperStatus IS NULL OR " + varName
                + ".sortHelperStatus != :completedState)");
        parameters.put("completedState", ProcessState.COMPLETED.getValue());
    }

    /**
     * Requires that the search only find items that belong to one of the
     * specified projects.
     * 
     * @param projectIDs
     *            record numbers of the projects to which the hits may belong
     */
    public void restrictToProjects(Collection<Integer> projectIDs) {
        switch (className) {
            case "Process":
                restrictions.add(varName + ".project.id IN (:projectIDs)");
                break;
            case "Task":
                restrictions.add(varName + ".process.project.id IN (:projectIDs)");
                break;
            default:
                throw new IllegalStateException("BeanQuery.restrictToProjects() not yet implemented for ".concat(
                    className));
        }
        parameters.put("projectIDs", projectIDs);
    }

    /**
     * Requires that the search only finds tasks that are allowed to be
     * processed by one of the specified roles.
     * 
     * @param roles
     *            roles of the user
     */
    public void restrictToRoles(List<Role> roles) {
        restrictions.add("EXISTS (SELECT 1 FROM task.roles r WHERE r IN (:userRoles))");
        parameters.put("userRoles", roles);
    }

    /**
     * Adds search restrictions entered by the user in the filter input.
     * 
     * @param filterString
     *            user input
     * @see "https://github.com/kitodo/kitodo-production/wiki/Suche-und-Filter"
     */
    public void restrictWithUserFilterString(String filterString) {
        int userFilterCount = 0;
        boolean indexed = beanClass.isAssignableFrom(Process.class) || beanClass.isAssignableFrom(Task.class);
        for (var groupFilter : filterService.parse(filterString, indexed)
                .entrySet()) {
            List<String> groupFilters = new ArrayList<>();
            for (UserSpecifiedFilter searchFilter : groupFilter.getValue()) {
                userFilterCount++;
                String parameterName = "userFilter".concat(Integer.toString(userFilterCount));
                if (searchFilter instanceof DatabaseQueryPart databaseSearchQueryPart) {
                    String query = databaseSearchQueryPart.getDatabaseQuery(className, varName, parameterName);
                    if (query.contains(" AS ")) {
                        innerJoins.add(query);
                    } else if (databaseSearchQueryPart.isOperand()) {
                        groupFilters.add(query);
                    } else {
                        // each negated filter excludes its hits, also if the field is repeated
                        restrictions.add(query);
                    }
                    if (!Objects.equals(query, DatabaseQueryPart.SQL_FALSE)) {
                        databaseSearchQueryPart.addParameters(parameterName, parameters);
                    }
                } else {
                    fulltextQueries.add((FulltextQueryPart) searchFilter);
                }
            }
            if (groupFilters.size() == 1) {
                restrictions.add(groupFilters.getFirst());
            } else if (groupFilters.size() > 1) {
                restrictions.add("( " + String.join(" OR ", groupFilters) + " )");
            }
        }
    }

    /**
     * Define sorting using given sortField and sortOrder.
     * @param sortField field to sort by
     * @param sortOrder ascending or descending
     */
    public void defineSorting(String sortField, SortOrder sortOrder) {
        if (StringUtils.isNotBlank(sortField) && Objects.nonNull(sortOrder)) {
            sorting = Pair.of(sortField.startsWith("lastTask") || sortField.startsWith("CASE") ? sortField
                    : varName + '.' + sortField, SortOrder.DESCENDING.equals(sortOrder) ? "DESC" : "ASC");
        }
    }

    /**
     * Disables the sort order of the query. This can speed up the check whether
     * there is <i>any</i> object for a specific search query. However, you no
     * longer have a reliable order when navigating the result list, and should
     * therefore only be used in special cases.
     */
    public void setUnordered() {
        sorting = null;
    }

    /**
     * Forms and returns a query to count all objects.
     * 
     * @return a query to count all objects
     */
    public String formCountQuery() {
        StringBuilder query = new StringBuilder(512);
        query.append("SELECT COUNT(*) ");
        innerFormQuery(query);
        return query.toString();
    }

    /**
     * Forms and returns a query for all objects.
     * 
     * @return a query for all objects
     */
    public String formQueryForAll() {
        boolean sorted = Objects.nonNull(sorting);
        StringBuilder query = new StringBuilder(512);
        if (!innerJoins.isEmpty()) {
            query.append("SELECT ").append(varName).append(' ');
        }
        if (sorted && sorting.getKey().startsWith("lastTask")) {
            leftJoins.add(JOIN_LAST_TASK);
        }
        innerFormQuery(query);
        if (sorted) {
            query.append(" ORDER BY ").append(sorting.getKey()).append(' ').append(sorting.getValue());
        }
        return query.toString();
    }

    /**
     * Forms and returns a query without a SELECT clause.
     *
     * @return the query starting with FROM
     */
    public String formQueryWithoutSelect() {
        StringBuilder query = new StringBuilder(512);
        innerFormQuery(query);
        if (Objects.nonNull(sorting)) {
            query.append(" ORDER BY ").append(sorting.getKey())
                    .append(' ').append(sorting.getValue());
        }
        return query.toString();
    }

    /**
     * Forms and returns a query for a unique collection of strings.
     * 
     * @param field
     *            field of the bean being queried
     * @param sorted
     *            whether the list should be sorted
     */
    public String formQueryForDistinct(String field, boolean sorted) {
        StringBuilder query = new StringBuilder(512);
        query.append("SELECT DISTINCT ").append(varName).append('.').append(field).append(' ');
        innerFormQuery(query);
        if (sorted) {
            query.append(" ORDER BY ").append(varName).append('.').append(field).append(" ASC");
        }
        return query.toString();
    }

    private void innerFormQuery(StringBuilder query) {
        query.append("FROM ").append(className).append(" AS ").append(varName);
        for (String innerJoin : innerJoins) {
            query.append(" INNER JOIN ").append(innerJoin);
        }
        for (String leftJoin : leftJoins) {
            query.append(" LEFT JOIN ").append(leftJoin);
        }
        if (restrictionAlternatives.size() == 1) {
            restrictions.add(restrictionAlternatives.getFirst());
        } else if (restrictionAlternatives.size() > 1) {
            restrictions.add(restrictionAlternatives.stream().collect(Collectors.joining(" OR ", "(", ")")));
        }
        restrictionAlternatives.clear();
        if (!restrictions.isEmpty()) {
            boolean first = true;
            for (String restriction : restrictions) {
                query.append(first ? " WHERE " : " AND ").append(restriction);
                first = false;
            }
        }
    }

    /**
     * Returns the query parameters.
     * 
     * @return the query parameters
     * @throws IllegalStateException
     *             if fulltext filters were entered, but not applied with
     *             {@link #applyFulltextRestriction(String)}
     */
    public Map<String, Object> getQueryParameters() {
        if (!fulltextQueries.isEmpty()) {
            throw new IllegalStateException("fulltext filters not yet applied");
        }
        return parameters;
    }

    private String varName(String input) {
        StringBuilder result = new StringBuilder();
        CharacterIterator inputIterator = new StringCharacterIterator(input);
        boolean upperCase = false;
        while (inputIterator.current() != CharacterIterator.DONE) {
            char currentChar = inputIterator.current();
            if (currentChar < '0' || (currentChar > '9' && currentChar < 'A') || (currentChar > 'Z'
                    && currentChar < 'a') || currentChar > 'z') {
                upperCase = true;
            } else {
                result.append(upperCase ? Character.toUpperCase(currentChar) : Character.toLowerCase(currentChar));
                upperCase = false;
            }
            inputIterator.next();
        }
        return result.toString();
    }

    /**
     * Add additional parameter to the sorting.
     *
     * @param field field name to sort by
     * @param sortOrder sort order to apply
     */
    public void addSorting(String field, SortOrder sortOrder) {
        if (Objects.nonNull(sorting)) {
            sorting = Pair.of(sorting.getKey(), sorting.getValue() + ", " + varName + '.' + field
                    + (SortOrder.DESCENDING.equals(sortOrder) ? " DESC" : " ASC"));
        }
    }
}
