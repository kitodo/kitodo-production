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

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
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
        assertThat("should construct HQL query for process", processQuery.formQueryForAll(), startsWith(
            "FROM Process "));

        BeanQuery taskQuery = new BeanQuery(Task.class);
        assertThat("should construct HQL query for task", taskQuery.formQueryForAll(), startsWith("FROM Task "));

        BeanQuery rulesetQuery = new BeanQuery(Ruleset.class);
        assertThat("should construct HQL query for ruleset", rulesetQuery.formQueryForAll(), startsWith(
            "FROM Ruleset "));
    }

    @Test
    public void shouldAddBooleanRestriction() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addBooleanRestriction("project.active", Boolean.TRUE);
        assertThat("should construct HQL query with boolean restriction", beanQuery.formQueryForAll(), containsString(
            "WHERE process.project.active = :projectActive"));
        assertThat("should define projectActive as TRUE", beanQuery.getQueryParameters().get("projectActive"), is(
            Boolean.TRUE));
    }

    @Test
    public void shouldAddInCollectionRestriction() {
        List<TaskStatus> taskStatus = Arrays.asList(TaskStatus.OPEN, TaskStatus.INWORK);

        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addInCollectionRestriction("processingStatus", taskStatus);
        assertThat("should construct HQL query with in collection restriction", beanQuery.formQueryForAll(),
            containsString("WHERE process.processingStatus IN (:processingstatus)"));
        assertThat("should define processingstatus as List<TaskStatus>", beanQuery.getQueryParameters().get(
            "processingstatus"), is(equalTo(taskStatus)));
    }

    @Test
    public void shouldAddIntegerRestriction() {
        BeanQuery beanQuery = new BeanQuery(Task.class);
        beanQuery.addIntegerRestriction("processingUser.id", 42);
        assertThat("should construct HQL query with integer restriction", beanQuery.formQueryForAll(), containsString(
            "WHERE task.processingUser.id = :processinguserId"));
        assertThat("should define processinguserId as 42", beanQuery.getQueryParameters().get("processinguserId"), is(
            equalTo(42)));
    }

    @Test
    public void shouldAddNotInCollectionRestriction() {
        Collection<Integer> excludedProcessIds = Arrays.asList(2, 3, 5, 7, 11, 13, 17, 19, 23);

        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addNotInCollectionRestriction("id", excludedProcessIds);
        assertThat("should construct HQL query with not in collection restriction", beanQuery.formQueryForAll(),
            containsString("WHERE process.id NOT IN (:id)"));
        assertThat("should define id as Collection<Integer>", beanQuery.getQueryParameters().get("id"), is(equalTo(
            excludedProcessIds)));
    }

    @Test
    public void shouldUseUniqueParameterNamesForCollectionRestrictions() {
        Collection<Integer> selectedIds = Arrays.asList(2, 3, 5);
        Collection<Integer> excludedIds = Arrays.asList(3);

        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addInCollectionRestriction("id", selectedIds);
        beanQuery.addNotInCollectionRestriction("id", excludedIds);

        assertThat(beanQuery.formQueryForAll(),
            containsString("process.id IN (:id)"));
        assertThat(beanQuery.formQueryForAll(),
            containsString("process.id NOT IN (:id2)"));

        assertThat(beanQuery.getQueryParameters().get("id"), is(equalTo(selectedIds)));
        assertThat(beanQuery.getQueryParameters().get("id2"), is(equalTo(excludedIds)));
    }

    @Test
    public void shouldAddNullRestriction() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.addNullRestriction("parent.id");
        assertThat("should construct HQL query with null restriction", beanQuery.formQueryForAll(), containsString(
            "WHERE process.parent.id IS NULL"));
        assertThat("should return no parameters", beanQuery.getQueryParameters().size(), is(equalTo(0)));
    }

    @Test
    public void shouldAddStringRestriction() {
        BeanQuery beanQuery = new BeanQuery(Ruleset.class);
        beanQuery.addStringRestriction("title", "Ruleset_Test");
        assertThat("should construct HQL query with string restriction", beanQuery.formQueryForAll(), startsWith(
            "FROM Ruleset AS ruleset WHERE ruleset.title = :title"));
        assertThat("should define title as Ruleset_Test", beanQuery.getQueryParameters().get("title"), is(equalTo(
            "Ruleset_Test")));
    }

    @Test
    public void shouldAddXIdRestriction() {
        BeanQuery beanQuery = new BeanQuery(Project.class);
        beanQuery.addXIdRestriction("users", 42);
        assertThat("should construct HQL query with id restriction on many-to-many relationship", beanQuery
                .formQueryForAll(), startsWith(
                    "SELECT project FROM Project AS project INNER JOIN project.users AS user WITH user.id = :userId"));
        assertThat("should define userId as 42", beanQuery.getQueryParameters().get("userId"), is(equalTo(42)));
    }

    @Test
    public void shouldSearchForIdOrInTitle() {
        BeanQuery numberQuery = new BeanQuery(Process.class);
        numberQuery.forIdOrInTitle("42");
        assertThat("should construct HQL query with 42 as ID or in title", numberQuery.formQueryForAll(),
            containsString("WHERE (process.id = :possibleId OR process.title LIKE :searchInput)"));
        Map<String, Object> queryParameters = numberQuery.getQueryParameters();
        assertThat("should define possibleId as 42", queryParameters.get("possibleId"), is(equalTo(42)));
        assertThat("should define searchInput as '%42%'", queryParameters.get("searchInput"), is(equalTo("%42%")));

        BeanQuery textQuery = new BeanQuery(Process.class);
        textQuery.forIdOrInTitle("LoremIpsum");
        assertThat("should construct HQL query with LoremIpsum in title", textQuery.formQueryForAll(), containsString(
            "WHERE process.title LIKE :searchInput"));
        assertThat("should define searchInput as '%LoremIpsum%'", textQuery.getQueryParameters().get("searchInput"),
            is(equalTo("%LoremIpsum%")));
    }

    @Test
    public void shouldRestrictToClient() {
        BeanQuery processQuery = new BeanQuery(Process.class);
        processQuery.restrictToClient(1);
        assertThat("should construct HQL query for client", processQuery.formQueryForAll(), containsString(
            "WHERE process.project.client.id = :sessionClientId"));
        assertThat("should define sessionClientId as 1", processQuery.getQueryParameters().get("sessionClientId"), is(
            equalTo(1)));

        BeanQuery taskQuery = new BeanQuery(Task.class);
        taskQuery.restrictToClient(1);
        assertThat("should construct HQL query for client", taskQuery.formQueryForAll(), containsString(
            "WHERE task.process.project.client.id = :sessionClientId"));
    }

    @Test
    public void shouldRestrictToNotCompletedProcesses() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictToNotCompletedProcesses();
        assertThat("should construct HQL query for not completed processes", beanQuery.formQueryForAll(),
            containsString("WHERE (process.sortHelperStatus IS NULL OR process.sortHelperStatus != :completedState)"));
        assertThat("should define completedState", beanQuery.getQueryParameters().get("completedState"), is(equalTo(
            ProcessState.COMPLETED.getValue())));
    }

    @Test
    public void shouldRestrictToProjects() {
        Collection<Integer> projectIDs = Arrays.asList(1, 2, 3);
        BeanQuery processQuery = new BeanQuery(Process.class);
        processQuery.restrictToProjects(projectIDs);
        assertThat("should construct HQL query for projects", processQuery.formQueryForAll(), containsString(
            "WHERE process.project.id IN (:projectIDs)"));
        assertThat("should define projectIDs as Collection<Integer>", processQuery.getQueryParameters().get(
            "projectIDs"), is(equalTo(projectIDs)));

        BeanQuery taskQuery = new BeanQuery(Task.class);
        taskQuery.restrictToProjects(projectIDs);
        assertThat("should construct HQL query for projects", taskQuery.formQueryForAll(), containsString(
            "WHERE task.process.project.id IN (:projectIDs)"));
    }

    @Test
    public void shouldRestrictToRoles() {
        List<Role> roles = Arrays.asList(new Role());

        BeanQuery beanQuery = new BeanQuery(Task.class);
        beanQuery.restrictToRoles(roles);
        assertThat("should construct HQL query for roles", beanQuery.formQueryForAll(), startsWith(
            "FROM Task AS task WHERE EXISTS (SELECT 1 FROM task.roles r WHERE r IN (:userRoles))"));
        assertThat("should define userRoles as Collection<Role>", beanQuery.getQueryParameters().get("userRoles"),
            is(equalTo(roles)));
    }

    @Test
    public void shouldDefineSorting() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        assertThat("should construct HQL query sorting by ID", beanQuery.formQueryForAll(), containsString(
            "ORDER BY process.id ASC"));
        beanQuery.defineSorting("title", SortOrder.DESCENDING);
        assertThat("should construct HQL query sorting by title descending", beanQuery.formQueryForAll(),
            containsString("ORDER BY process.title DESC"));
    }

    @Test
    public void shouldSetUnordered() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        assertThat("should construct HQL query sorting by ID", beanQuery.formQueryForAll(), containsString(
            "ORDER BY process.id ASC"));
        beanQuery.setUnordered();
        assertThat("should construct HQL query without sorting", beanQuery.formQueryForAll(), not(containsString(
            "ORDER BY")));
    }

    @Test
    public void shouldFormCountQuery() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        String countQuery = beanQuery.formCountQuery();
        assertThat("should construct HQL count query", countQuery, startsWith("SELECT COUNT(*) FROM Process"));
        assertThat("count query should not define sorting", countQuery, not(containsString("ORDER BY")));
    }

    @Test
    public void shouldFormQueryForDistinct() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        assertThat("should construct HQL distinct query", beanQuery.formQueryForDistinct("title", false), is(equalTo(
            "SELECT DISTINCT process.title FROM Process AS process")));
    }

    @Test
    public void shouldApplyFulltextFreeSearch() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("Berlin");
        beanQuery.applyFulltextRestriction("id");
        String query = beanQuery.formQueryForAll();
        assertThat("should join the derived table", query, containsString(
            "INNER JOIN DerivationProcess derivationProcess ON derivationProcess.id = process.id"));
        assertThat("should search word, title prefix and title suffix", query, containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+(berlin _berlin* __nilreb*)')"));
        assertThat("should not need parameters", beanQuery.getQueryParameters().isEmpty(), is(true));
    }

    @Test
    public void shouldApplyNegatedFulltextTitleSearchToTasks() {
        BeanQuery beanQuery = new BeanQuery(Task.class);
        beanQuery.restrictWithUserFilterString("-process:Berlin");
        beanQuery.applyFulltextRestriction("process.id");
        String query = beanQuery.formQueryForAll();
        assertThat("should join the derived table", query, containsString(
            "INNER JOIN DerivationProcess derivationProcess ON derivationProcess.id = task.process.id"));
        assertThat("should exclude title prefix and title suffix from all rows", query, containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+___ -(_berlin* __nilreb*)')"));
        assertThat("should not use NOT, which cannot use the index", query, not(containsString("NOT ")));
    }

    @Test
    public void shouldApplyNegatedFieldSearch() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("-search:Berlin");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should exclude the word", beanQuery.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+___ -(berlin _berlin* __nilreb*)')"));
    }

    @Test
    public void shouldSearchWordsConnectedByPunctuationJoinedOrSeparately() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("Rare-Books");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should search the joined form, or both words", beanQuery.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+((rarebooks _rarebooks* __skooberar*)"
                    + " (+(rare _rare* __erar*) +(books _books* __skoob*)))')"));
    }

    @Test
    public void shouldSearchOnlyJoinedFormIfWordsAreTooShort() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("AT&T");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should not search for words that are too short to be found", beanQuery.formQueryForAll(),
            containsString("WHERE fulltext_match(derivationProcess.tokens, '+(att _att* __tta*)')"));
    }

    @Test
    public void shouldIgnoreTooShortWordsConnectedByPunctuation() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("O'Brien");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should search the joined form, or the word that is long enough", beanQuery.formQueryForAll(),
            containsString("WHERE fulltext_match(derivationProcess.tokens,"
                    + " '+((obrien _obrien* __neirbo*) (brien _brien* __neirb*))')"));
    }

    @Test
    public void shouldSearchMetadataWordsConnectedByPunctuationJoinedOrSeparately() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("Publisher:AT&T");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should search the joined pseudoword, or the pseudowords of both words",
            beanQuery.formQueryForAll(), containsString(
                "WHERE fulltext_match(derivationProcess.tokens, '+(publisher_att (+publisher_at +publisher_t))')"));
    }

    @Test
    public void shouldSplitTitleSearchAtPunctuation() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("process:Rare-Books");
        beanQuery.applyFulltextRestriction("id");
        assertThat("title parts are not joined", beanQuery.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+(+(_rare* __erar*) +(_books* __skoob*))')"));
    }

    @Test
    public void shouldApplyFulltextMetadataSearch() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("\"TitleDocMain:Berlin 2\"");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should require all words of the value, also short ones", beanQuery.formQueryForAll(),
            containsString("WHERE fulltext_match(derivationProcess.tokens, '+(+titledocmain_berlin +titledocmain_2)')"));
    }

    @Test
    public void shouldCombineRepeatedFulltextFieldsAsAlternatives() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("\"TitleDocMain:Berlin\" \"titledocmain:Hamburg\" process:Map");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should OR the same key and AND the other field", beanQuery.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens,"
                    + " '+(titledocmain_berlin titledocmain_hamburg) +(_map* __pam*)')"));
    }

    @Test
    public void shouldSplitAlternativesInTheLastFilter() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("\"process:Map|process:Atlas\"");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should OR both titles", beanQuery.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+((_map* __pam*) (_atlas* __salta*))')"));
    }

    @Test
    public void shouldRequireAllFreeWordsAndAllNegatedFilters() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("\"process:Map|process:Atlas\" -process:Berlin -process:Hamburg");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should OR the titles and exclude each negated title", beanQuery.formQueryForAll(),
            containsString("WHERE fulltext_match(derivationProcess.tokens, '+((_map* __pam*) (_atlas* __salta*))"
                    + " -(_berlin* __nilreb*) -(_hamburg* __grubmah*)')"));

        BeanQuery freeWords = new BeanQuery(Process.class);
        freeWords.restrictWithUserFilterString("Berlin Hamburg");
        freeWords.applyFulltextRestriction("id");
        assertThat("should require both free words", freeWords.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens,"
                    + " '+(berlin _berlin* __nilreb*) +(hamburg _hamburg* __grubmah*)')"));
    }

    @Test
    public void shouldExcludeAnyOfSeveralNegatedFilters() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("-process:Berlin \"-TitleDocMain:Hamburg Map\"");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should exclude processes found by any negated filter", beanQuery.formQueryForAll(),
            containsString("WHERE fulltext_match(derivationProcess.tokens,"
                    + " '+___ -(+titledocmain_hamburg +titledocmain_map) -(_berlin* __nilreb*)')"));
    }

    @Test
    public void shouldPutAllFulltextFiltersIntoOneMatch() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("Berlin process:Map \"TitleDocMain:Atlas\" -Hamburg");
        beanQuery.applyFulltextRestriction("id");
        String query = beanQuery.formQueryForAll();
        assertThat("should call the function once", StringUtils.countMatches(query, "fulltext_match("), is(1));
        assertThat("should not use OR", query, not(containsString(" OR ")));
    }

    @Test
    public void shouldExcludeEachNegatedDatabaseFilter() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("-id:1 -id:2");
        assertThat("should not OR negated filters", beanQuery.formQueryForAll(), not(containsString(" OR ")));
    }

    @Test
    public void shouldIgnoreTooShortFulltextWords() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("ab");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should not join the derived table", beanQuery.formQueryForAll(), is(equalTo(
            "FROM Process AS process ORDER BY process.id ASC")));
    }

    @Test
    public void shouldFindNothingForTooShortMetadataKeyWithoutValue() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("ab:");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should find nothing", beanQuery.formQueryForAll(), is(equalTo(
            "FROM Process AS process WHERE 1 != 1 ORDER BY process.id ASC")));
    }

    @Test
    public void shouldFindNothingForMetadataKeyWithoutLettersOrDigits() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString(":foo");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should not search title parts", beanQuery.formQueryForAll(), is(equalTo(
            "FROM Process AS process WHERE 1 != 1 ORDER BY process.id ASC")));
    }

    @Test
    public void shouldSearchTooShortMetadataKeyWithValue() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("ab:Berlin");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should search the pseudoword", beanQuery.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+ab_berlin')"));
    }

    @Test
    public void shouldUseOtherAlternativeIfOneMatchesNothing() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("ab: ab:Berlin");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should search the other alternative", beanQuery.formQueryForAll(), containsString(
            "WHERE fulltext_match(derivationProcess.tokens, '+ab_berlin')"));
    }

    @Test
    public void shouldExcludeNothingForNegatedFilterThatMatchesNothing() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("-ab:");
        beanQuery.applyFulltextRestriction("id");
        assertThat("should not restrict", beanQuery.formQueryForAll(), is(equalTo(
            "FROM Process AS process ORDER BY process.id ASC")));
    }

    @Test
    public void shouldRequireFulltextRestrictionToBeApplied() {
        BeanQuery beanQuery = new BeanQuery(Process.class);
        beanQuery.restrictWithUserFilterString("Berlin");
        assertThrows(IllegalStateException.class, beanQuery::getQueryParameters);
    }
}
