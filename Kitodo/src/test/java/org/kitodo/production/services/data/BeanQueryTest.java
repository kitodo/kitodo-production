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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.apache.commons.collections4.CollectionUtils;
import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Project;
import org.kitodo.data.database.beans.Role;
import org.kitodo.data.database.beans.Ruleset;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.enums.TaskStatus;
import org.kitodo.production.enums.ProcessState;
import org.primefaces.model.SortOrder;

public class BeanQueryTest {
    @Test
    public void shouldConstructBeanQuery() {
        BeanQuery processQuery = new BeanQuery(Process.class);
        assertTrue(processQuery.formQueryForAll().startsWith("FROM Process "), "should construct HQL query for process");

        BeanQuery taskQuery = new BeanQuery(Task.class);
        assertTrue(taskQuery.formQueryForAll().startsWith("FROM Task "), "should construct HQL query for task");

        BeanQuery rulesetQuery = new BeanQuery(Ruleset.class);
        assertTrue(rulesetQuery.formQueryForAll().startsWith("FROM Ruleset "), "should construct HQL query for ruleset");
    }

    @Test
    public void shouldAddBooleanRestriction() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addBooleanRestriction("project.active", Boolean.TRUE);
        assertTrue(beanQuery.formQueryForAll().contains("WHERE process.project.active = :projectActive"),
            "should construct HQL query with boolean restriction");
        assertEquals(Boolean.TRUE, beanQuery.getQueryParameters().get("projectActive"),
            "should define projectActive as TRUE");
    }

    @Test
    public void shouldAddInCollectionRestriction() {
        List<TaskStatus> taskStatus = Arrays.asList(TaskStatus.OPEN, TaskStatus.INWORK);

        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addInCollectionRestriction("processingStatus", taskStatus);
        assertTrue(beanQuery.formQueryForAll().contains("WHERE process.processingStatus IN (:processingstatus)"),
            "should construct HQL query with in collection restriction");
        Collection<TaskStatus> actual = (Collection<TaskStatus>) beanQuery.getQueryParameters().get("processingstatus");
        assertTrue(CollectionUtils.isEqualCollection(taskStatus, actual), "should define processingstatus as List<TaskStatus>");
    }

    @Test
    public void shouldAddIntegerRestriction() {
        BeanQuery beanQuery = new BeanQuery(Task.class);
        beanQuery.addIntegerRestriction("processingUser.id", 42);
        assertTrue(beanQuery.formQueryForAll().contains("WHERE task.processingUser.id = :processinguserId"),
            "should construct HQL query with integer restriction");
        assertEquals(42, (Integer) beanQuery.getQueryParameters().get("processinguserId"), "should define processinguserId as 42");
    }

    @Test
    public void shouldAddNotInCollectionRestriction() {
        Collection<Integer> excludedProcessIds = Arrays.asList(2, 3, 5, 7, 11, 13, 17, 19, 23);

        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addNotInCollectionRestriction("id", excludedProcessIds);
        assertTrue(beanQuery.formQueryForAll().contains("WHERE process.id NOT IN (:id)"), "should construct HQL query with not in collection restriction");
        Collection<Integer> actual = (Collection<Integer>) beanQuery.getQueryParameters().get("id");
        assertTrue(CollectionUtils.isEqualCollection(excludedProcessIds, actual), "should define id as Collection<Integer>");
    }

    @Test
    public void shouldUseUniqueParameterNamesForCollectionRestrictions() {
        Collection<Integer> selectedIds = Arrays.asList(2, 3, 5);
        Collection<Integer> excludedIds = Arrays.asList(3);

        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addInCollectionRestriction("id", selectedIds);
        beanQuery.addNotInCollectionRestriction("id", excludedIds);

        assertTrue(beanQuery.formQueryForAll().contains("process.id IN (:id)"));
        assertTrue(beanQuery.formQueryForAll().contains("process.id NOT IN (:id2)"));

        Collection<Integer> actualOne = (Collection<Integer>) beanQuery.getQueryParameters().get("id");
        assertTrue(CollectionUtils.isEqualCollection(selectedIds, actualOne));
        Collection<Integer> actualTwo = (Collection<Integer>) beanQuery.getQueryParameters().get("id2");
        assertTrue(CollectionUtils.isEqualCollection(excludedIds, actualTwo));
    }

    @Test
    public void shouldAddNullRestriction() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addNullRestriction("parent.id");
        assertTrue(beanQuery.formQueryForAll().contains("WHERE process.parent.id IS NULL"), "should construct HQL query with null restriction");
        assertEquals(0, beanQuery.getQueryParameters().size(), "should return no parameters");
    }

    @Test
    public void shouldAddStringRestriction() {
        BeanQuery beanQuery = new BeanQuery(Ruleset.class);
        beanQuery.addStringRestriction("title", "Ruleset_Test");
        assertTrue(beanQuery.formQueryForAll().startsWith("FROM Ruleset AS ruleset WHERE ruleset.title = :title"),
            "should construct HQL query with string restriction");
        assertEquals("Ruleset_Test", beanQuery.getQueryParameters().get("title"), "should define title as Ruleset_Test");
    }

    @Test
    public void shouldAddXIdRestriction() {
        BeanQuery beanQuery = new BeanQuery(Project.class);
        beanQuery.addXIdRestriction("users", 42);
        assertTrue(beanQuery.formQueryForAll()
                .startsWith("SELECT project FROM Project AS project INNER JOIN project.users AS user WITH user.id = :userId"),
            "should construct HQL query with id restriction on many-to-many relationship");
        assertEquals(42, (Integer) beanQuery.getQueryParameters().get("userId"), "should define userId as 42");
    }

    @Test
    public void shouldSearchForIdOrInTitle() {
        BeanQuery numberQuery = new BeanQuery(Process.class);
        numberQuery.forIdOrInTitle("42");
        assertTrue(numberQuery.formQueryForAll()
                .contains("WHERE (process.id = :possibleId OR process.title LIKE :searchInput)"),
            "should construct HQL query with 42 as ID or in title");
        Map<String, Object> queryParameters = numberQuery.getQueryParameters();
        assertEquals(42, (Integer) queryParameters.get("possibleId"), "should define possibleId as 42");
        assertEquals("%42%", queryParameters.get("searchInput"), "should define searchInput as '%42%'\"");

        BeanQuery textQuery = new BeanQuery(Process.class);
        textQuery.forIdOrInTitle("LoremIpsum");
        assertTrue(textQuery.formQueryForAll().contains("WHERE process.title LIKE :searchInput"),
            "should construct HQL query with LoremIpsum in title");
        assertEquals("%LoremIpsum%", textQuery.getQueryParameters().get("searchInput"),
            "should define searchInput as '%LoremIpsum%'");
    }

    @Test
    public void shouldRestrictToClient() {
        BeanQuery processQuery = new BeanQuery(Process.class);
        processQuery.restrictToClient(1);
        assertTrue(processQuery.formQueryForAll().contains("WHERE process.project.client.id = :sessionClientId"),
            "should construct HQL query for client");
        assertEquals(1, (Integer) processQuery.getQueryParameters().get("sessionClientId"),
            "should define sessionClientId as 1");

        BeanQuery taskQuery = new BeanQuery(Task.class);
        taskQuery.restrictToClient(1);
        assertTrue(taskQuery.formQueryForAll().contains("WHERE task.process.project.client.id = :sessionClientId"),
            "should construct HQL query for client");
    }

    @Test
    public void shouldRestrictToNotCompletedProcesses() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictToNotCompletedProcesses();
        assertTrue(beanQuery.formQueryForAll()
            .contains("WHERE (process.sortHelperStatus IS NULL OR process.sortHelperStatus != :completedState)"),
            "should construct HQL query for not completed processes");
        assertEquals(ProcessState.COMPLETED.getValue(), beanQuery.getQueryParameters().get("completedState"),
            "should define completedState");
    }

    @Test
    public void shouldRestrictToProjects() {
        Collection<Integer> projectIDs = Arrays.asList(1, 2, 3);
        BeanQuery processQuery = new BeanQuery(Process.class);
        processQuery.restrictToProjects(projectIDs);
        assertTrue(processQuery.formQueryForAll().contains("WHERE process.project.id IN (:projectIDs)"),
            "should construct HQL query for projects");
        Collection<Integer> actual = (Collection<Integer>) processQuery.getQueryParameters().get("projectIDs");
        assertTrue(CollectionUtils.isEqualCollection(actual, projectIDs), "should define projectIDs as Collection<Integer>");

        BeanQuery taskQuery = new BeanQuery(Task.class);
        taskQuery.restrictToProjects(projectIDs);
        assertTrue(taskQuery.formQueryForAll().contains("WHERE task.process.project.id IN (:projectIDs)"),
            "should construct HQL query for projects");
    }

    @Test
    public void shouldRestrictToRoles() {
        List<Role> roles = Arrays.asList(new Role());

        BeanQuery beanQuery = new BeanQuery(Task.class);
        beanQuery.restrictToRoles(roles);
        assertTrue(beanQuery.formQueryForAll()
            .startsWith("FROM Task AS task WHERE EXISTS (SELECT 1 FROM task.roles r WHERE r IN (:userRoles))"),
            "should construct HQL query for roles");
        Collection<Role> actual = (Collection<Role>) beanQuery.getQueryParameters().get("userRoles");
        assertTrue(CollectionUtils.isEqualCollection(actual, roles), "should define userRoles as Collection<Role>");
    }

    @Test
    public void shouldDefineSorting() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        assertTrue(beanQuery.formQueryForAll().contains("ORDER BY process.id ASC"),
            "should construct HQL query sorting by ID");
        beanQuery.defineSorting("title", SortOrder.DESCENDING);
        assertTrue(beanQuery.formQueryForAll().contains("ORDER BY process.title DESC"),
            "should construct HQL query sorting by title descending");
    }

    @Test
    public void shouldSetUnordered() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        assertTrue(beanQuery.formQueryForAll().contains("ORDER BY process.id ASC"),
            "should construct HQL query sorting by ID");
        beanQuery.setUnordered();
        assertFalse(beanQuery.formQueryForAll().contains("ORDER BY"),
            "should construct HQL query without sorting");
    }

    @Test
    public void shouldFormCountQuery() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        String countQuery = beanQuery.formCountQuery();
        assertTrue(countQuery.startsWith("SELECT COUNT(*) FROM Process"), "should construct HQL count query");
        assertFalse(countQuery.contains("ORDER BY"), "count query should not define sorting");
    }

    @Test
    public void shouldFormQueryForDistinct() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        assertTrue(beanQuery.formQueryForDistinct("title", false)
            .contentEquals("SELECT DISTINCT process.title FROM Process AS process"),
            "should construct HQL distinct query");
    }
}
