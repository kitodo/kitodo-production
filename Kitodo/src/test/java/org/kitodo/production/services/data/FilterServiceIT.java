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

import static org.awaitility.Awaitility.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kitodo.MockDatabase;
import org.kitodo.SecurityTestUtils;
import org.kitodo.data.database.beans.Filter;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.enums.TaskStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.test.utils.ProcessTestUtils;
import org.primefaces.model.SortOrder;

/**
 * Integration tests for FilterService.
 */
public class FilterServiceIT {

    private static final FilterService filterService = ServiceManager.getFilterService();

    private static final String filterValue = "\"id:1\"";

    private static final String TEST_METADATA_FILE = "testMetadataFileServiceTest.xml";

    @BeforeAll
    public static void prepareDatabase() throws Exception {
        MockDatabase.insertProcessesFull();
        MockDatabase.setUpAwaitility();
        SecurityTestUtils.addUserDataToSecurityContext(ServiceManager.getUserService().getById(1), 1);
        given().ignoreExceptions().await().until(() -> Objects.nonNull(filterService.getById(1)));
    }

    @AfterAll
    public static void cleanDatabase() throws Exception {
        MockDatabase.cleanDatabase();
        SecurityTestUtils.cleanSecurityContext();
    }

    @Test
    public void shouldCountAllFilters() throws DAOException {
        assertEquals(Long.valueOf(2), filterService.count(), "Filters were not counted correctly!");
    }

    @Test
    public void shouldCountAllDatabaseRowsForFilters() throws Exception {
        Long amount = filterService.count();
        assertEquals(Long.valueOf(2), amount, "Filters were not counted correctly!");
    }

    @Test
    public void shouldGetFilterById() throws Exception {
        Filter filter = filterService.getById(1);
        String actual = filter.getValue();
        assertEquals(filterValue, actual, "Filter was not found in database!");
    }

    @Test
    public void shouldGetAllFilters() throws Exception {
        List<Filter> filters = filterService.getAll();
        assertEquals(2, filters.size(), "Not all filters were found in database!");
    }

    @Test
    public void shouldGetAllFiltersInGivenRange() throws Exception {
        List<Filter> filters = filterService.getAll(1, 10);
        assertEquals(1, filters.size(), "Not all filters were found in database!");
    }

    @Test
    public void shouldFindAllProcessesWithEmptyFilter() throws Exception {
        assertEquals(List.of("DBConnectionTest", "First process", "Second process"), findProcesses(""));
    }

    @Test
    public void shouldHideClosedProcessesByDefault() throws Exception {
        List<Process> processes = ServiceManager.getProcessService().loadData(0, 100, "title",
            SortOrder.ASCENDING, Collections.emptyMap(), false, false);
        assertEquals(List.of("First process", "Second process"), processes.stream().map(Process::getTitle).toList());
    }

    @Test
    public void shouldFindProcessesByProcessId() throws Exception {
        assertEquals(List.of("First process"), findProcesses("id:1"));
        assertEquals(List.of("First process", "Second process"), findProcesses("\"id:1-2\""));
    }

    @Test
    public void shouldFindProcessesByProjectTitle() throws Exception {
        assertEquals(List.of("First process", "Second process"), findProcesses("\"project:First project\""));
        assertEquals(Collections.emptyList(), findProcesses("project:First"));
    }

    @Test
    public void shouldFindProcessesByBeginningAndEndOfTitleWords() throws Exception {
        assertEquals(List.of("First process"), findProcesses("process:First"));
        assertEquals(List.of("Second process"), findProcesses("process:Sec"));
        assertEquals(List.of("Second process"), findProcesses("process:econd"));
    }

    @Test
    public void shouldFindProcessesByTaskTitle() throws Exception {
        assertEquals(List.of("Second process"), findProcesses("step:Additional"));
    }

    @Test
    public void shouldFindProcessesByTaskStatus() throws Exception {
        assertEquals(List.of("First process"), findProcesses("steplocked:Locked"));
        assertEquals(List.of("Second process"), findProcesses("\"stepopen:Next Open\""));
        assertEquals(List.of("First process"), findProcesses("stepinwork:Progress"));
        assertEquals(List.of("First process"), findProcesses("stepdone:Finished"));
    }

    @Test
    public void shouldFindProcessesByBatch() throws Exception {
        assertEquals(List.of("First process"), findProcesses("\"batch:First batch\""));
        assertEquals(List.of("First process", "Second process"), findProcesses("\"batch:Third batch\""));
        assertEquals(List.of("First process", "Second process"), findProcesses("batch:3"));
    }

    @Test
    public void shouldFindProcessesByFreeWords() throws Exception {
        // a task title of the second process
        assertEquals(List.of("Second process"), findProcesses("Additional"));
        // the title of the first process, and the project title of both
        assertEquals(List.of("First process", "Second process"), findProcesses("First"));
        // the compound of the project title "First project"
        assertEquals(List.of("First process", "Second process"), findProcesses("firstproject"));
    }

    @Test
    public void shouldExcludeProcessesWithNegation() throws Exception {
        assertEquals(List.of("DBConnectionTest", "First process"), findProcesses("-Additional"));
        assertEquals(List.of("DBConnectionTest", "First process"), findProcesses("-search:Additional"));
        assertEquals(List.of("DBConnectionTest", "Second process"), findProcesses("-id:1"));
    }

    @Test
    public void shouldCombineConditionsOfDifferentFields() throws Exception {
        assertEquals(List.of("Second process"), findProcesses("\"project:First project\" -id:1"));
    }

    @Test
    public void shouldCombineAlternativesOfTheSameField() throws Exception {
        assertEquals(List.of("DBConnectionTest", "First process"), findProcesses("\"id:1|id:3\""));
    }

    @Test
    public void shouldCombineRepeatedFulltextFieldsAsAlternatives() throws Exception {
        assertEquals(List.of("First process", "Second process"), findProcesses("\"process:First|process:Second\""));
        assertEquals(List.of("First process", "Second process"), findProcesses("process:First process:Second"));
    }

    @Test
    public void shouldRequireAllWordsOfOneFilter() throws Exception {
        assertEquals(List.of("First process"), findProcesses("\"process:First process\""));
        assertEquals(Collections.emptyList(), findProcesses("\"process:First Second\""));
    }

    @Test
    public void shouldFindWordsConnectedByPunctuationJoinedOrSeparately() throws Exception {
        // found by the separate words "first" and "project" of the project title
        assertEquals(List.of("First process", "Second process"), findProcesses("First-project"));
        // not found as "firstadditional", but "Additional" is a task of the second process
        assertEquals(List.of("Second process"), findProcesses("First/Additional"));
        assertEquals(Collections.emptyList(), findProcesses("First-unknown"));
    }

    @Test
    public void shouldRequireAllFreeWords() throws Exception {
        // "First" is in the project title of both, "Additional" a task of the second process
        assertEquals(List.of("Second process"), findProcesses("First Additional"));
    }

    @Test
    public void shouldExcludeEachNegatedFilterOfTheSameField() throws Exception {
        assertEquals(List.of("DBConnectionTest"), findProcesses("-id:1 -id:2"));
        assertEquals(List.of("DBConnectionTest"), findProcesses("-process:First -process:Second"));
    }

    @Test
    public void shouldFindTasksByProcessIdAndTitle() throws Exception {
        List<String> tasksOfSecondProcess = List.of("Additional", "Next Open", "Processed and Some");
        assertEquals(tasksOfSecondProcess, findTasks("id:2", null));
        assertEquals(tasksOfSecondProcess, findTasks("process:Second", null));
    }

    @Test
    public void shouldFindTasksByFreeWords() throws Exception {
        assertEquals(List.of("Additional", "Next Open", "Processed and Some"), findTasks("Additional", null));
    }

    @Test
    public void shouldFindProcessesByMetadataContent() throws Exception {
        int processId = insertProcessWithMetadata("Process with metadata");
        try {
            // a value of the metadata TitleDocMainShort in meta.xml
            assertEquals(List.of("Process with metadata"), findProcesses("SecondMetaShort"));
            assertEquals(List.of("Process with metadata"), findProcesses("TitleDocMainShort:SecondMetaShort"));
            assertEquals(Collections.emptyList(), findProcesses("TitleDocMain:SecondMetaShort"));
        } finally {
            ProcessTestUtils.removeTestProcess(processId);
        }
    }

    @Test
    public void shouldFindProcessesByMetadataGroupContent() throws Exception {
        int processId = insertProcessWithMetadata("Process with metadata group");
        try {
            // a value of the metadata PersonalName in the metadata group Person in meta.xml
            assertEquals(List.of("Process with metadata group"), findProcesses("August"));
            assertEquals(List.of("Process with metadata group"), findProcesses("PersonalName:August"));
        } finally {
            ProcessTestUtils.removeTestProcess(processId);
        }
    }

    @Test
    public void shouldNotFindProcessesByUnknownWord() throws Exception {
        assertEquals(Collections.emptyList(), findProcesses("Nope"));
    }

    @Test
    public void shouldNotFindProcessesByMetadataKeyThatCannotBeSearched() throws Exception {
        // too short to be found without a value
        assertEquals(Collections.emptyList(), findProcesses("ab:"));
        // no key at all; must not search title parts
        assertEquals(Collections.emptyList(), findProcesses(":First"));
    }

    @Test
    public void shouldFindProcessesByTitleWithHyphenAndUnderscore() throws Exception {
        int processId = MockDatabase.insertTestProcess("Title-with-hyphen_and_underscore", 1, 1, 1);
        try {
            // "ith" is the end of the title word "with", "hyphen" a whole title word, "an" is too short and ignored
            assertEquals(List.of("Title-with-hyphen_and_underscore"), findProcesses("ith-hyphen_an"));
            assertEquals(List.of("Title-with-hyphen_and_underscore"), findProcesses("process:ith-hyphen_an"));
        } finally {
            ProcessTestUtils.removeTestProcess(processId);
        }
    }

    @Test
    public void shouldFindTasksByMultipleConditions() throws Exception {
        assertEquals(List.of("Additional", "Next Open", "Processed and Some"),
            findTasks("\"project:First project\" -id:1", null));
    }

    @Test
    public void shouldFindTasksByStatus() throws Exception {
        assertEquals(List.of("Locked"), findTasks("", TaskStatus.LOCKED));
        assertEquals(List.of("Next Open", "Open"), findTasks("", TaskStatus.OPEN));
        assertEquals(List.of("Processed and Some", "Progress"), findTasks("", TaskStatus.INWORK));
        assertEquals(List.of("Additional", "Closed", "Finished"), findTasks("", TaskStatus.DONE));
    }

    /**
     * Inserts a process into the first project and copies a meta.xml file into
     * its directory. Saving the process again derives its search data, now
     * including the metadata.
     */
    private static int insertProcessWithMetadata(String title) throws Exception {
        int processId = MockDatabase.insertTestProcess(title, 1, 1, 1);
        ProcessTestUtils.copyTestMetadataFile(processId, TEST_METADATA_FILE);
        return processId;
    }

    /**
     * Returns the titles of the processes that the filter finds.
     */
    private static List<String> findProcesses(String filter) throws DAOException {
        List<Process> processes = ServiceManager.getProcessService().loadData(0, 100, "title", SortOrder.ASCENDING,
            Map.of("filter", filter), true, true);
        return processes.stream().map(Process::getTitle).toList();
    }

    /**
     * Returns the titles of the tasks that the filter finds, optionally only
     * those with the given status.
     */
    private static List<String> findTasks(String filter, TaskStatus taskStatus) throws DAOException {
        List<TaskStatus> taskStatuses = Objects.nonNull(taskStatus) ? List.of(taskStatus) : null;
        List<Task> tasks = ServiceManager.getTaskService().loadData(0, 100, "title", SortOrder.ASCENDING,
            Map.of("filter", filter), false, false, true, taskStatuses);
        return tasks.stream().map(Task::getTitle).toList();
    }
}
