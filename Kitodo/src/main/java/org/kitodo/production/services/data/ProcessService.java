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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.kitodo.data.database.enums.CorrectionComments.NO_CORRECTION_COMMENTS;
import static org.kitodo.data.database.enums.CorrectionComments.NO_OPEN_CORRECTION_COMMENTS;
import static org.kitodo.data.database.enums.CorrectionComments.OPEN_CORRECTION_COMMENTS;

import com.itextpdf.text.DocumentException;

import java.io.File;
import java.io.FileInputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;

import jakarta.faces.context.ExternalContext;
import jakarta.faces.context.FacesContext;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.kitodo.api.dataeditor.rulesetmanagement.FunctionalDivision;
import org.kitodo.api.dataformat.LogicalDivision;
import org.kitodo.api.dataformat.PhysicalDivision;
import org.kitodo.api.dataformat.Workpiece;
import org.kitodo.api.docket.DocketData;
import org.kitodo.api.docket.DocketInterface;
import org.kitodo.api.filemanagement.ProcessSubType;
import org.kitodo.api.filemanagement.filters.FileNameBeginsAndEndsWithFilter;
import org.kitodo.api.filemanagement.filters.FileNameEndsAndDoesNotBeginWithFilter;
import org.kitodo.config.ConfigCore;
import org.kitodo.config.enums.ParameterCore;
import org.kitodo.data.database.beans.Batch;
import org.kitodo.data.database.beans.Comment;
import org.kitodo.data.database.beans.Folder;
import org.kitodo.data.database.beans.ImportConfiguration;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Project;
import org.kitodo.data.database.beans.Property;
import org.kitodo.data.database.beans.Role;
import org.kitodo.data.database.beans.Ruleset;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.beans.User;
import org.kitodo.data.database.enums.CommentType;
import org.kitodo.data.database.enums.CorrectionComments;
import org.kitodo.data.database.enums.TaskStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.BaseDAO;
import org.kitodo.data.database.persistence.ProcessDAO;
import org.kitodo.exceptions.ConfigurationException;
import org.kitodo.exceptions.FileStructureValidationException;
import org.kitodo.exceptions.InvalidImagesException;
import org.kitodo.export.ExportMets;
import org.kitodo.production.dto.ProcessExportDTO;
import org.kitodo.production.enums.ExportFormat;
import org.kitodo.production.enums.ProcessState;
import org.kitodo.production.helper.Helper;
import org.kitodo.production.helper.SearchResultGeneration;
import org.kitodo.production.helper.WebDav;
import org.kitodo.production.helper.metadata.ImageHelper;
import org.kitodo.production.helper.metadata.MetadataHelper;
import org.kitodo.production.helper.metadata.legacytypeimplementations.LegacyDocStructHelperInterface;
import org.kitodo.production.helper.metadata.legacytypeimplementations.LegacyMetadataTypeHelper;
import org.kitodo.production.helper.metadata.legacytypeimplementations.LegacyMetsModsDigitalDocumentHelper;
import org.kitodo.production.helper.metadata.legacytypeimplementations.LegacyPrefsHelper;
import org.kitodo.production.metadata.MetadataEditor;
import org.kitodo.production.metadata.copier.CopierData;
import org.kitodo.production.metadata.copier.DataCopier;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.production.services.dataformat.MetsService;
import org.kitodo.production.services.file.FileService;
import org.kitodo.production.services.workflow.WorkflowControllerService;
import org.kitodo.production.workflow.KitodoNamespaceContext;
import org.kitodo.serviceloader.KitodoServiceLoader;
import org.kitodo.utils.XMLSecurity;
import org.primefaces.model.SortOrder;
import org.primefaces.model.charts.ChartData;
import org.primefaces.model.charts.axes.cartesian.linear.CartesianLinearAxes;
import org.primefaces.model.charts.bar.BarChartOptions;
import org.primefaces.model.charts.hbar.HorizontalBarChartDataSet;
import org.primefaces.model.charts.hbar.HorizontalBarChartModel;
import org.primefaces.model.charts.optionconfig.tooltip.Tooltip;
import org.primefaces.model.charts.pie.PieChartDataSet;
import org.primefaces.model.charts.pie.PieChartModel;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

public class ProcessService extends BaseBeanService<Process, ProcessDAO> {

    private static final Map<String, String> SORT_FIELD_MAPPING;
    private static final String FIELD_ID = "id";

    static {
        SORT_FIELD_MAPPING = new HashMap<>();
        SORT_FIELD_MAPPING.put("id", "id");
        SORT_FIELD_MAPPING.put("title", "title");
        SORT_FIELD_MAPPING.put("progressCombined", "sortHelperStatus");
        SORT_FIELD_MAPPING.put("lastEditingUser", "lastTask.processingUser.surname");
        SORT_FIELD_MAPPING.put("processingBeginLastTask", "lastTask.processingBegin");
        SORT_FIELD_MAPPING.put("processingEndLastTask", "lastTask.processingEnd");
        SORT_FIELD_MAPPING.put("correctionCommentStatus", "CASE WHEN (SELECT COUNT(comment) FROM Comment comment WHERE"
                + " comment.process = process AND comment.type = 'ERROR' AND comment.corrected = false) > 0 THEN 2 WHEN"
                + " (SELECT COUNT(comment) FROM Comment comment WHERE comment.process = process AND comment.type = "
                + "'ERROR') > 0 THEN 1 ELSE 0 END");
        SORT_FIELD_MAPPING.put("project.title", "project.title");
        SORT_FIELD_MAPPING.put("creationDate", "creationDate");
    }

    private static final FileService fileService = ServiceManager.getFileService();
    private static final Logger logger = LogManager.getLogger(ProcessService.class);
    private static volatile ProcessService instance = null;
    private static final String DIRECTORY_PREFIX = ConfigCore.getParameter(ParameterCore.DIRECTORY_PREFIX, "orig");
    private static final String DIRECTORY_SUFFIX = ConfigCore.getParameter(ParameterCore.DIRECTORY_SUFFIX, "tif");
    private static final String SUFFIX = ConfigCore.getParameter(ParameterCore.METS_EDITOR_DEFAULT_SUFFIX, "");
    private static final String PROCESS_TITLE = "(processtitle)";
    private static final String METADATA_FILE_NAME = "meta.xml";
    private static final String NEW_LINE_ENTITY = "\n";
    private static final Pattern TYPE_PATTERN = Pattern.compile("structMap TYPE=\"LOGICAL\">.*?TYPE=\"([^\"]+)\"", Pattern.DOTALL);
    private static final boolean USE_ORIG_FOLDER = ConfigCore
            .getBooleanParameterOrDefaultValue(ParameterCore.USE_ORIG_FOLDER);
    private static final Map<Integer, Collection<String>> RULESET_CACHE_FOR_CREATE_FROM_CALENDAR = new HashMap<>();
    private static final Map<Integer, Collection<String>> RULESET_CACHE_FOR_CREATE_CHILD_FROM_PARENT = new HashMap<>();
    private static final List<String> BG_COLORS = Arrays
            .asList(ConfigCore.getParameterOrDefaultValue(ParameterCore.ISSUE_COLOURS).split(";"));

    /**
     * Constructor with Searcher and Indexer assigning.
     */
    private ProcessService() {
        super(new ProcessDAO());
    }

    /**
     * Return singleton variable of type ProcessService.
     *
     * @return unique instance of ProcessService
     */
    public static ProcessService getInstance() {
        ProcessService localReference = instance;
        if (Objects.isNull(localReference)) {
            synchronized (ProcessService.class) {
                localReference = instance;
                if (Objects.isNull(localReference)) {
                    localReference = new ProcessService();
                    instance = localReference;
                }
            }
        }
        return localReference;
    }

    /**
     * Emptys the cache generated from ruleset, so changes in Ruleset are recognized in new session.
     */
    public static void emptyCache() {
        RULESET_CACHE_FOR_CREATE_CHILD_FROM_PARENT.clear();
        RULESET_CACHE_FOR_CREATE_FROM_CALENDAR.clear();
    }

    /**
     * Checks if an imported Process should be created with Tasks and removes them if not,
     * depending on the configuration of the doctype.
     * @param process the process to check.
     * @param docType the doctype to check in the ruleset.
     */
    public static void checkTasks(Process process, String docType) throws IOException {
        // remove tasks from process, if doctype is configured not to use a workflow
        Collection<String> divisionsWithNoWorkflow = ServiceManager.getRulesetService()
                .openRuleset(process.getRuleset()).getDivisionsWithNoWorkflow();
        if (divisionsWithNoWorkflow.contains(docType)) {
            process.getTasks().clear();
        }
    }

    @Override
    public Long count() throws DAOException {
        return count("SELECT COUNT(*) FROM Process WHERE " + BaseDAO.getDateFilter("creationDate"));
    }

    @Override
    public Long countResults(Map filters) throws DAOException {
        return countResults(filters, false, false);
    }

    /**
     * Returns the number of objects of the implementing type that the filter
     * matches.
     * 
     * <p>
     * <b>API Note:</b><br>
     * This function counts the data records for the client, for which the
     * logged-in user is currently working.
     * 
     * <p>
     * <b>Implementation Requirements:</b><br>
     * This function requires that the thread is assigned to a logged-in user.
     *
     * <!-- Here, an additional function countResults() is specified with
     * additional parameters, and the generally specified function from
     * SearchDatabaseServiceInterface is not used. However, in
     * DatabaseTemplateServiceInterface, a value is set that affects the
     * generally specified functions countResults() and loadData() in
     * SearchDatabaseServiceInterface. This could be equalized at some point in
     * the future. -->
     *
     * @param filters
     *            a map with exactly one entry, only the value is important, in
     *            which the content of the filter field is passed
     * @param showClosedProcesses
     *            whether completed processes should be displayed (usually not)
     * @param showInactiveProjects
     *            whether processes of deactivated projects should be displayed
     *            (usually not)
     * @return the number of matching objects
     * @throws DAOException
     *             that can be caused by Hibernate
     */
    public Long countResults(Map<?, String> filters, boolean showClosedProcesses, boolean showInactiveProjects)
            throws DAOException {

        BeanQuery query = createProcessQuery(filters, showClosedProcesses, showInactiveProjects);
        return count(query.formCountQuery(), query.getQueryParameters());
    }

    private BeanQuery createProcessQuery(Map<?, String> filters, boolean showClosedProcesses,
            boolean showInactiveProjects) {

        BeanQuery query = new BeanQuery(Process.class);
        query.restrictToClient(ServiceManager.getUserService().getSessionClientId());
        if (Objects.nonNull(filters)) {
            Iterator<? extends Entry<?, String>> filtersIterator = filters.entrySet().iterator();
            if (filtersIterator.hasNext()) {
                String filterString = filtersIterator.next().getValue();
                if (StringUtils.isNotBlank(filterString)) {
                    query.restrictWithUserFilterString(filterString);
                }
            }
        }
        if (!showClosedProcesses) {
            query.restrictToNotCompletedProcesses();
        }
        Collection<Integer> projectIDs = ServiceManager.getUserService()
                .getCurrentUser()
                .getProjects().stream()
                .map(Project::getId)
                .collect(Collectors.toList());

        query.restrictToProjects(projectIDs);

        if (!showInactiveProjects) {
            query.addBooleanRestriction("project.active", Boolean.TRUE);
        }
        query.applyFulltextRestriction(FIELD_ID);
        return query;
    }

    @Override
    public void save(Process process) throws DAOException {
        WorkflowControllerService.updateProcessSortHelperStatus(process);

        // do not update if process was not saved yet
        if (Objects.nonNull(process) && Objects.nonNull(process.getId())) {
            this.updateAmountOfInternalMetaInformation(process, false);
        }

        // save parent processes if they are new and do not have an id yet
        List<Process> parents = findParentProcesses(process);
        for (Process parent: parents) {
            if (Objects.isNull(parent.getId())) {
                super.save(parent);
            }
        }
        super.save(process);
    }

    /**
     * Find all parent processes for a process ordered such that the root parent comes first.
     * 
     * @param process the process whose parents are to be found
     * @return the list of parent processes (direct parents and grandparents, and more)
     */
    public List<Process> findParentProcesses(Process process) {
        List<Process> parents = new ArrayList<>();
        Process current = process;
        while (Objects.nonNull(current.getParent())) {
            current = current.getParent();
            parents.add(current);
        }
        Collections.reverse(parents);
        return parents;
    }

    /**
     * MetadataType aus Preferences eines Prozesses ermitteln.
     *
     * @param inProzess
     *            Process object
     * @param inName
     *            String
     * @return MetadataType
     */
    @Deprecated
    public static LegacyMetadataTypeHelper getMetadataType(Process inProzess, String inName) {
        LegacyPrefsHelper myPrefs = ServiceManager.getRulesetService().getPreferences(inProzess.getRuleset());
        return LegacyPrefsHelper.getMetadataType(myPrefs, inName);
    }

    @Override
    public List<Process> loadData(int first, int pageSize, String sortField,
            org.primefaces.model.SortOrder sortOrder, Map<?, String> filters) throws DAOException {
        return loadData(first, pageSize, sortField, sortOrder, filters, false, false);
    }

    /**
     * Provides a window onto the process objects. This makes it possible to
     * navigate through the processes page by page, without having to load all
     * objects into memory.
     *
     * <p>
     * <b>API Note:</b><br>
     * This function filters the data according to the client, for which the
     * logged-in user is currently working.
     *
     * <p>
     * <b>Implementation Requirements:</b><br>
     * This function requires that the thread is assigned to a logged-in user.
     *
     * <!-- Here, an additional function loadData() is specified with additional
     * parameters, and the generally specified function from
     * SearchDatabaseServiceInterface is not used. However, in
     * DatabaseTemplateServiceInterface, a value is set that affects the
     * generally specified functions countResults() and loadData() in
     * SearchDatabaseServiceInterface. This could be equalized at some point in
     * the future. -->
     *
     * @param offset
     *            number of objects to be skipped at the list head
     * @param limit
     *            maximum number of objects to return
     * @param sortField
     *            by which column the data should be sorted. Must not be
     *            {@code null} or empty.<br>
     *            One of:<br>
     *            <ul>
     *            <li>"id": ID</li>
     *            <li>"title.keyword": Process title</li>
     *            <li>"progressCombined": Status</li>
     *            <li>"lastEditingUser": Last editing user</li>
     *            <li>"processingBeginLastTask": Processing begin of last
     *            task</li>
     *            <li>"processingEndLastTask": Processing end of last task</li>
     *            <li>"correctionCommentStatus": Comments</li>
     *            <li>"project.title.keyword": Project</li>
     *            <li>"creationDate": Duration [sic!]</li>
     *            </ul>
     * @param sortOrder
     *            sort ascending or descending?
     * @param filters
     *            a map with exactly one entry, only the value is important, in
     *            which the content of the filter field is passed. May be
     *            {@code null} if there is no filter input, like on dashboard.
     * @param showClosedProcesses
     *            whether completed processes should be displayed (usually not)
     * @param showInactiveProjects
     *            whether processes of deactivated projects should be displayed
     *            (usually not)
     * @return the data objects to be displayed
     * @throws DAOException
     *             if processes cannot be loaded from search index
     */
    public List<Process> loadData(int offset, int limit, String sortField, SortOrder sortOrder, Map<?, String> filters,
            boolean showClosedProcesses, boolean showInactiveProjects) throws DAOException {

        BeanQuery query = createProcessQuery(filters, showClosedProcesses, showInactiveProjects);
        query.defineSorting(SORT_FIELD_MAPPING.get(sortField), sortOrder);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters(), offset, limit);
    }

    /**
     * Saves multiple processes in the database.
     * 
     * <p>
     * <b>Implementation Note:</b><br>
     * Each object is stored in its own database transaction.
     *
     * @param list
     *            processes to save
     */
    public void saveList(List<Process> list) throws DAOException {
        dao.saveList(list);
    }

    @Override
    public void refresh(Process process) {
        dao.refresh(process);
    }

    /**
     * Finds all processes with specific metadata entries.
     *
     * <!-- Used in the import service to locate parent processes. The map
     * contains exactly one entry: a metadata key which is
     * use="recordIdentifier", and as value the remote ID of the parent process
     * (for example its PPN). exactMatch is always true here. -->
     *
     * @param metadata
     *            metadata entries that the process must have
     * @param exactMatch
     *            whether all metadata entries must be found in the process,
     *            otherwise at least one
     * @return all found processes
     * @throws DAOException
     *             if there was an error during the search, or if the metadata
     *             is not indexed
     */
    public List<Process> findByMetadata(Map<String, String> metadata, boolean exactMatch) throws DAOException {
        BeanQuery query = new BeanQuery(Process.class);
        if (!exactMatch) {
            query.setFulltextFiltersAsAlternatives();
        }
        query.restrictToClient(ServiceManager.getUserService().getSessionClientId());
        Collection<Integer> projectIDs = ServiceManager.getUserService().getCurrentUser().getProjects().stream().filter(
            Project::isActive).map(Project::getId).collect(Collectors.toList());
        query.restrictToProjects(projectIDs);
        query.restrictWithUserFilterString(metadata.entrySet().stream().map(entry -> '"' + entry.getKey() + ':' + entry
                .getValue() + '"').collect(Collectors.joining(" ")));
        query.setUnordered();
        query.applyFulltextRestriction(FIELD_ID);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters());
    }

    /**
     * Find processes by metadata. Matches do not need to be exact.
     *
     * @param metadata
     *            key is metadata tag and value is metadata content
     * @return list of Process objects with processes for specific metadata tag
     */
    public List<Process> findByMetadata(Map<String, String> metadata) throws DAOException {
        return findByMetadata(metadata, false);
    }

    /**
     * Find processes by metadata across all projects of the current client.
     *
     * @param metadata
     *            key is metadata tag and value is metadata content
     * @return list of ProcessDTO objects with processes for specific metadata tag
     */
    public List<Process> findByMetadataInAllProjects(Map<String, String> metadata, boolean exactMatch) {
        BeanQuery query = new BeanQuery(Process.class);
        if (!exactMatch) {
            query.setFulltextFiltersAsAlternatives();
        }
        query.restrictToClient(ServiceManager.getUserService().getSessionClientId());
        query.restrictWithUserFilterString(metadata.entrySet().stream().map(entry -> '"' + entry.getKey() + ':' + entry
                .getValue() + '"').collect(Collectors.joining(" ")));
        query.setUnordered();
        query.applyFulltextRestriction(FIELD_ID);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters());
    }

    /**
     * Finds all processes with the specified name.
     * 
     * <!-- Only used in NewspaperProcessesGenerator and only checked there on
     * .isEmpty(), to see if a process title already exists. -->
     *
     * @param title
     *            process name to search for
     * @return all processes with the specified name
     * @throws DAOException
     *             when there is an error on conversation
     */
    public Collection<Process> findByTitle(String title) throws DAOException {
        BeanQuery query = new BeanQuery(Process.class);
        query.addStringRestriction("title", title);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters());
    }

    /**
     * Determines all processes with a specific docket.
     *
     * <!-- Used in DocketListView to find out whether a docket is used in a
     * process. (Then it may not be deleted.) Is only checked for isEmpty(). -->
     *
     * @param docketId
     *            record number of the docket
     * @return list that is not empty if something was found, otherwise empty
     *         list
     */
    public Collection<?> findByDocket(int docketId) throws DAOException {
        BeanQuery query = new BeanQuery(Process.class);
        query.addIntegerRestriction("docket.id", docketId);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters(), 0, 1);
    }

    /**
     * Determines all processes with a specific ruleset.
     *
     * <!-- Used in RulesetListView to find out whether a ruleset is used in a
     * process. (Then it may not be deleted.) Is only checked for isEmpty(). -->
     *
     * @param rulesetId
     *            record number of the ruleset
     * @return list that is not empty if something was found, otherwise empty
     *         list
     */
    public Collection<?> findByRuleset(int rulesetId) throws DAOException {
        BeanQuery query = new BeanQuery(Process.class);
        query.addIntegerRestriction("ruleset.id", rulesetId);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters(), 0, 1);
    }

    /**
     * Searches for linkable processes based on user input. A process can be
     * linked if it has the samerule set, belongs to the same client, and the
     * topmost element of the logical outline below the selected parent element
     * is an allowed child.
     * 
     * <p>
     * <b>Implementation Note:</b><br>
     * For the latter, the data file must be read at the moment. This will be
     * aborted after a timeout so that the user gets an answer (which may be
     * incomplete) in finite time.
     *
     * @param searchInput
     *            user input
     * @param rulesetId
     *            the id of the allowed ruleset
     * @param allowedStructuralElementTypes
     *            allowed topmost logical structural elements
     * @return found processes
     * @throws DAOException
     *             if the search engine fails
     */
    public List<Process> findLinkableChildProcesses(String searchInput, int rulesetId,
            Collection<String> allowedStructuralElementTypes) throws DAOException {

        BeanQuery query = new BeanQuery(Process.class);
        query.restrictToClient(ServiceManager.getUserService().getSessionClientId());
        query.addNullRestriction("parent.id");
        query.addIntegerRestriction("ruleset.id", rulesetId);
        query.forIdOrInTitle(searchInput);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters());
    }

    /**
     * Searches for linkable processes based on user input. A process can be
     * linked if it belongs to the same project and has the same ruleset.
     *
     * @param searchInput
     *            user input
     * @param rulesetId
     *            the id of the allowed ruleset
     * @return found processes
     * @throws DAOException
     *             if the search engine fails
     * @throws DAOException when loading ruleset from database fails
     * @throws IOException when opening ruleset file fails
     */
    public List<Process> findLinkableParentProcesses(String searchInput, int rulesetId) throws DAOException,
            IOException {
        BeanQuery query = new BeanQuery(Process.class);
        query.restrictToClient(ServiceManager.getUserService().getSessionClientId());
        query.addIntegerRestriction("ruleset.id", rulesetId);
        query.forIdOrInTitle(searchInput);
        List<Process> filteredProcesses = new ArrayList<>();
        for (Process process : getByQuery(query.formQueryForAll(), query.getQueryParameters())) {
            if (ProcessService.canCreateChildProcess(process) || ProcessService.canCreateProcessWithCalendar(process)) {
                filteredProcesses.add(process);
            }
        }
        return filteredProcesses;
    }

    /**
     * Returns all selected processes. This refers to when a user has ticked
     * "select all", and then optionally deselected individual processes. The
     * function then returns a list of all <i>remaining</i> processes.
     * 
     * <p>
     * <b>API Note:</b><br>
     * This function counts the data records for the client, for which the
     * logged-in user is currently working. <b>Use it with caution, only if the
     * number of objects is manageable.</b>
     * 
     * <p>
     * <b>Implementation Requirements:</b><br>
     * This function requires that the thread is assigned to a logged-in user.
     * 
     * 
     * @param showClosedProcesses
     *            whether completed processes should also be displayed (usually
     *            not)
     * @param showInactiveProjects
     *            whether processes from projects that are no longer active
     *            should also be displayed (usually not)
     * @param filter
     *            user input in the filter input field
     * @param excludedProcessIds
     *            IDs of processes individually deselected after "select all"
     * @return the processes found
     * @throws DAOException
     *             if an error occurs
     */
    public List<Process> findSelectedProcesses(boolean showClosedProcesses, boolean showInactiveProjects,
            String filter, Collection<Integer> excludedProcessIds) throws DAOException {
        BeanQuery query = new BeanQuery(Process.class);
        query.restrictToClient(ServiceManager.getUserService().getSessionClientId());
        if (!excludedProcessIds.isEmpty()) {
            query.addNotInCollectionRestriction("id", excludedProcessIds);
        }
        if (StringUtils.isNotBlank(filter)) {
            query.restrictWithUserFilterString(filter);
        }
        if (!showClosedProcesses) {
            query.restrictToNotCompletedProcesses();
        }
        Collection<Integer> projectIDs = ServiceManager.getUserService().getCurrentUser().getProjects().stream()
                .filter(project -> showInactiveProjects || project.isActive()).map(Project::getId)
                .collect(Collectors.toList());
        query.restrictToProjects(projectIDs);
        query.applyFulltextRestriction(FIELD_ID);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters());
    }

    /**
     * Check if process is assigned only to one batch.
     *
     * @param list
     *            list of batches for checkout
     * @return true or false
     */
    boolean isProcessAssignedToOnlyOneBatch(List<Batch> list) {
        return list.size() == 1;
    }

    /**
     * Get directory for TIFF images.
     *
     * @param useFallBack
     *            add description
     * @param processId
     *            id of process object
     * @param processTitle
     *            title of process object
     * @param processBaseURI
     *            base URI of process object
     * @return tif directory
     */
    public URI getImagesTifDirectory(boolean useFallBack, Integer processId, String processTitle, URI processBaseURI) {
        URI dir = fileService.getProcessSubTypeURI(processId, processTitle, processBaseURI, ProcessSubType.IMAGE, null);

        /* nur die _tif-Ordner anzeigen, die nicht mir orig_ anfangen */
        FilenameFilter filterDirectory = new FileNameEndsAndDoesNotBeginWithFilter(DIRECTORY_PREFIX + "_",
                "_" + DIRECTORY_SUFFIX);
        URI tifDirectory = null;
        List<URI> directories = fileService.getSubUris(filterDirectory, dir);
        for (URI directory : directories) {
            tifDirectory = directory;
        }

        if (Objects.isNull(tifDirectory) && useFallBack && !SUFFIX.isEmpty()) {
            List<URI> folderList = fileService.getSubUrisForProcess(null, processId, processTitle, processBaseURI,
                ProcessSubType.IMAGE, "");
            for (URI folder : folderList) {
                if (folder.toString().endsWith(SUFFIX)) {
                    tifDirectory = folder;
                    break;
                }
            }
        }

        tifDirectory = getImageDirectory(useFallBack, dir, tifDirectory);

        URI result = fileService.getProcessSubTypeURI(processId, processTitle, processBaseURI, ProcessSubType.IMAGE,
            null);

        if (Objects.isNull(tifDirectory)) {
            tifDirectory = URI
                    .create(result.getRawPath() + Helper.getNormalizedTitle(processTitle) + "_" + DIRECTORY_SUFFIX);
        }

        return tifDirectory;
    }

    /**
     * Get images origin directory.
     *
     * @param useFallBack
     *            as boolean
     * @param process
     *            object
     * @return path
     */
    public URI getImagesOriginDirectory(boolean useFallBack, Process process) {
        if (USE_ORIG_FOLDER) {
            URI dir = fileService.getProcessSubTypeURI(process, ProcessSubType.IMAGE, null);

            /* nur die _tif-Ordner anzeigen, die mit orig_ anfangen */
            FilenameFilter filterDirectory = new FileNameBeginsAndEndsWithFilter(DIRECTORY_PREFIX + "_",
                    "_" + DIRECTORY_SUFFIX);
            URI origDirectory = null;
            List<URI> directories = fileService.getSubUris(filterDirectory, dir);
            for (URI directory : directories) {
                origDirectory = directory;
            }

            if (Objects.isNull(origDirectory) && useFallBack && !SUFFIX.isEmpty()) {
                List<URI> folderList = fileService.getSubUris(dir);
                for (URI folder : folderList) {
                    if (folder.toString().endsWith(SUFFIX)) {
                        origDirectory = folder;
                        break;
                    }
                }
            }

            origDirectory = getImageDirectory(useFallBack, dir, origDirectory);

            URI result = fileService.getProcessSubTypeURI(process, ProcessSubType.IMAGE, null);

            if (Objects.isNull(origDirectory)) {
                origDirectory = URI.create(result.toString() + DIRECTORY_PREFIX + "_"
                        + Helper.getNormalizedTitle(process.getTitle()) + "_" + DIRECTORY_SUFFIX);
            }

            return origDirectory;
        } else {
            return getImagesTifDirectory(useFallBack, process.getId(), process.getTitle(), process.getProcessBaseUri());
        }
    }

    private URI getImageDirectory(boolean useFallBack, URI directory, URI imageDirectory) {
        if (Objects.nonNull(imageDirectory) && useFallBack && !SUFFIX.isEmpty()) {
            URI tif = imageDirectory;
            List<URI> files = fileService.getSubUris(tif);
            if (files.isEmpty()) {
                List<URI> folderList = fileService.getSubUris(directory);
                for (URI folder : folderList) {
                    if (folder.toString().endsWith(SUFFIX) && !folder.getPath().startsWith(DIRECTORY_PREFIX)) {
                        imageDirectory = folder;
                        break;
                    }
                }
            }
        }
        return imageDirectory;
    }

    /**
     * Returns the URI of the metadata file of a process.
     *
     * @param process
     *            object
     * @return URI
     */
    public URI getMetadataFileUri(Process process) {
        URI workPathUri = ServiceManager.getFileService().getProcessBaseUriForExistingProcess(process);
        String workDirectoryPath = workPathUri.getPath();
        try {
            return new URI(workPathUri.getScheme(), workPathUri.getUserInfo(), workPathUri.getHost(),
                    workPathUri.getPort(),
                workDirectoryPath.endsWith("/") ? workDirectoryPath.concat(METADATA_FILE_NAME)
                        : workDirectoryPath + '/' + METADATA_FILE_NAME,
                    workPathUri.getQuery(), null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /**
     * Sets [sic!] the record number of the process into the processBaseUri
     * field. Can also save the process.
     *
     * @param process
     *            process for which the data record number should be placed in
     *            the processBaseUri field
     * @param forIndexingAll
     *            whether the process should <b>not</b> be saved
     * @return the record number in a URI object
     *
     * @see "https://github.com/kitodo/kitodo-production/issues/5856"
     */
    public URI getProcessDataDirectory(Process process, boolean forIndexingAll) {
        if (Objects.isNull(process.getProcessBaseUri())) {
            process.setProcessBaseUri(fileService.getProcessBaseUriForExistingProcess(process));
            if (!forIndexingAll) {
                try {
                    save(process);
                } catch (DAOException e) {
                    logger.error(e.getMessage(), e);
                    return URI.create("");
                }
            }
        }
        return process.getProcessBaseUri();
    }

    /**
     * Sets [!] the record number of the process into the processBase field and
     * saves the process.
     *
     * @param process
     *            process for which the data record number should be placed in
     *            the processBase field
     * @return the record number
     */
    public URI getProcessDataDirectory(Process process) {
        return getProcessDataDirectory(process, false);
    }

    /**
     * Returns a URI that identifies the process. The URI has the form
     * {@code mysql://?process.id=42}, where {@code 42} is the process ID.
     *
     * @param process
     *            process for which a URI is to be formed that identifies it
     * @return a URI that identifies the process
     */
    public URI getProcessURI(Process process) {
        return getProcessURI(process.getId());
    }

    /**
     * Returns a URI that identifies the process. The URI has the form
     * {@code database://?process.id=42}, where {@code 42} is the process ID.
     *
     * @param processId
     *            process ID for which a URI is to be formed that identifies it
     * @return a URI that identifies the process
     */
    public URI getProcessURI(Integer processId) {
        try {
            return new URI("database", null, "//", "process.id=" + processId, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /**
     * Get current tasks.
     *
     * @param process
     *            object
     * @return current tasks
     */
    public List<Task> getCurrentTasks(Process process) {
        List<Task> currentTasks = new ArrayList<>();
        for (Task task : process.getTasks()) {
            if (task.getProcessingStatus().equals(TaskStatus.OPEN)
                    || task.getProcessingStatus().equals(TaskStatus.INWORK)) {
                currentTasks.add(task);
            }
        }
        return currentTasks;
    }

    private List<Task> getOpenTasks(Process process) {
        return process.getTasks().stream()
                .filter(t -> TaskStatus.OPEN.equals(t.getProcessingStatus())).collect(Collectors.toList());
    }

    private List<Task> getTasksInWork(Process process) {
        return process.getTasks().stream()
                .filter(t -> TaskStatus.INWORK.equals(t.getProcessingStatus())).collect(Collectors.toList());
    }

    /**
     * Updates the sort helper status of the process with the given ID directly in the database.
     *
     * @param processId ID of the process to update
     * @param sortHelperStatus new sort helper status, may be {@code null}
     */
    public void updateSortHelperStatus(Integer processId, String sortHelperStatus)
        throws DAOException {
        dao.updateSortHelperStatus(processId, sortHelperStatus);
    }

    /**
     * Create and return String used as progress tooltip for a given process. Tooltip contains OPEN tasks and tasks
     * INWORK.
     *
     * @param process
     *          process for which the tooltop is created
     * @return String containing the progress tooltip for the given process
     */
    public String createProgressTooltip(Process process) {
        String openTasks = getOpenTasks(process).stream()
                .map(t -> " - " + Helper.getTranslation(t.getTitle())).collect(Collectors.joining(NEW_LINE_ENTITY));
        if (!openTasks.isEmpty()) {
            openTasks = Helper.getTranslation(TaskStatus.OPEN.getTitle()) + ":" + NEW_LINE_ENTITY + openTasks;
        }
        String tasksInWork = getTasksInWork(process).stream()
                .map(t -> " - " + Helper.getTranslation(t.getTitle())).collect(Collectors.joining(NEW_LINE_ENTITY));
        if (!tasksInWork.isEmpty()) {
            tasksInWork = Helper.getTranslation(TaskStatus.INWORK.getTitle()) + ":" + NEW_LINE_ENTITY + tasksInWork;
        }
        if (openTasks.isEmpty() && tasksInWork.isEmpty()) {
            return "";
        } else if (openTasks.isEmpty()) {
            return tasksInWork;
        } else if (tasksInWork.isEmpty()) {
            return openTasks;
        } else {
            return openTasks + NEW_LINE_ENTITY + tasksInWork;
        }
    }

    /**
     * Get current task.
     *
     * @param process
     *            Interfaceobject
     * @return current task
     */
    public Task getCurrentTask(Process process) {
        for (Task task : process.getTasks()) {
            if (task.getProcessingStatus().equals(TaskStatus.OPEN)
                    || task.getProcessingStatus().equals(TaskStatus.INWORK)) {
                return task;
            }
        }
        return null;
    }

    /**
     * Read metadata file.
     *
     * @param process
     *            object
     * @return filer format
     * @throws IOException
     *            when retrieving metadata file type fails
     * @throws SAXException
     *            when schema definition for metadata file validation contains invalid XML syntax
     * @throws FileStructureValidationException
     *            when validating the metadata file fails
     */
    public LegacyMetsModsDigitalDocumentHelper readMetadataFile(Process process) throws IOException, SAXException,
            FileStructureValidationException {
        URI metadataFileUri = ServiceManager.getFileService().getMetadataFilePath(process);

        // check the format of the metadata - METS, XStream or RDF
        String type = MetadataHelper.getMetaFileType(metadataFileUri);
        logger.debug("current meta.xml file type for id {}: {}", process.getId(), type);

        LegacyMetsModsDigitalDocumentHelper ff = determineFileFormat(type, process);
        try {
            ff.read(ServiceManager.getFileService().getFile(metadataFileUri).toString());
        } catch (IOException | SAXException e) {
            if (e.getMessage().startsWith("Parse error at line -1")) {
                Helper.setErrorMessage("metadataCorrupt", logger, e);
            } else {
                throw e;
            }
        }
        return ff;
    }

    /**
     * Reads the metadata File.
     *
     * @param metadataFile
     *            The given metadataFile.
     * @param prefs
     *            The Preferences
     * @return The fileFormat.
     * @throws IOException
     *            when retrieving metadata file type fails
     * @throws SAXException
     *            when schema definition for metadata file validation contains invalid XML syntax
     * @throws FileStructureValidationException
     *            when validating the metadata file fails
     */
    public LegacyMetsModsDigitalDocumentHelper readMetadataFile(URI metadataFile, LegacyPrefsHelper prefs)
            throws IOException, SAXException, FileStructureValidationException {
        String type = MetadataHelper.getMetaFileType(metadataFile);
        LegacyMetsModsDigitalDocumentHelper fileFormat = determineFileFormat(type, prefs);
        fileFormat.read(ConfigCore.getKitodoDataDirectory() + metadataFile.getPath());
        return fileFormat;
    }

    private LegacyMetsModsDigitalDocumentHelper determineFileFormat(String type, Process process) {
        RulesetService rulesetService = ServiceManager.getRulesetService();
        return determineFileFormat(type, rulesetService.getPreferences(process.getRuleset()));
    }

    private LegacyMetsModsDigitalDocumentHelper determineFileFormat(String type, LegacyPrefsHelper prefs) {
        LegacyMetsModsDigitalDocumentHelper fileFormat;

        if ("metsmods".equals(type) || "mets".equals(type)) {
            fileFormat = new LegacyMetsModsDigitalDocumentHelper(prefs.getRuleset());
        } else {
            throw new UnsupportedOperationException("Dead code pending removal");
        }
        return fileFormat;
    }

    /**
     * Read metadata as template file.
     *
     * @param process
     *            object
     * @return file format
     * @throws IOException
     *            when retrieving metadata file type fails
     * @throws SAXException
     *            when schema definition for metadata file validation contains invalid XML syntax
     * @throws FileStructureValidationException
     *            when validating the metadata file fails
     */
    public LegacyMetsModsDigitalDocumentHelper readMetadataAsTemplateFile(Process process) throws IOException, SAXException,
            FileStructureValidationException {
        URI processSubTypeURI = fileService.getProcessSubTypeURI(process, ProcessSubType.TEMPLATE, null);
        if (fileService.fileExist(processSubTypeURI)) {
            String type = MetadataHelper.getMetaFileType(processSubTypeURI);
            logger.debug("current template.xml file type: {}", type);
            LegacyMetsModsDigitalDocumentHelper ff = determineFileFormat(type, process);
            String processSubTypePath = fileService.getFile(processSubTypeURI).getAbsolutePath();
            ff.read(processSubTypePath);
            return ff;
        } else {
            throw new IOException("File does not exist: " + processSubTypeURI);
        }
    }

    /**
     * Check if there is one task in edit mode, where the user has the rights to
     * write to image folder.
     *
     * @param process
     *            bean object
     * @return true or false
     */
    public boolean isImageFolderInUse(Process process) {
        for (Task task : process.getTasks()) {
            if (task.getProcessingStatus() == TaskStatus.INWORK && task.isTypeImagesWrite()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get user of task in edit mode with rights to write to image folder.
     */
    public User getImageFolderInUseUser(Process process) {
        for (Task task : process.getTasks()) {
            if (task.getProcessingStatus() == TaskStatus.INWORK && task.isTypeImagesWrite()) {
                return task.getProcessingUser();
            }
        }
        return null;
    }

    /**
     * Download docket for given process.
     *
     * @param process
     *            object
     * @throws IOException
     *             when xslt file could not be loaded, or write to output failed
     */
    public void downloadDocket(Process process) throws IOException {
        logger.debug("generate docket for process with id {}", process.getId());
        URI rootPath = Paths.get(ConfigCore.getParameter(ParameterCore.DIR_XSLT)).toUri();
        URI xsltFile;
        if (Objects.nonNull(process.getDocket())) {
            xsltFile = ServiceManager.getFileService().createResource(rootPath, process.getDocket().getFile());
            if (!fileService.fileExist(xsltFile)) {
                Helper.setErrorMessage("docketMissing");
            }
        } else {
            xsltFile = ServiceManager.getFileService().createResource(rootPath, "docket.xsl");
        }
        FacesContext facesContext = FacesContext.getCurrentInstance();
        if (!facesContext.getResponseComplete()) {
            // write run note to servlet output stream
            DocketInterface module = initialiseDocketModule();

            File file = module.generateDocket(getDocketData(process), xsltFile);
            writeToOutputStream(facesContext, file, Helper.getNormalizedTitle(process.getTitle()) + ".pdf");
            Files.deleteIfExists(file.toPath());
        }
    }

    /**
     * Writes a multi page docket for a list of processes to an output stream.
     *
     * @param processes
     *            The list of processes
     * @throws IOException
     *             when xslt file could not be loaded, or write to output failed
     */
    public void downloadDocket(List<Process> processes) throws IOException {
        logger.debug("generate docket for processes {}", processes);
        URI rootPath = Paths.get(ConfigCore.getParameter(ParameterCore.DIR_XSLT)).toUri();
        URI xsltFile = ServiceManager.getFileService().createResource(rootPath, "docket_multipage.xsl");
        FacesContext facesContext = FacesContext.getCurrentInstance();
        if (!facesContext.getResponseComplete()) {
            DocketInterface module = initialiseDocketModule();
            File file = module.generateMultipleDockets(getDocketData(processes),
                xsltFile);

            writeToOutputStream(facesContext, file, "batch_docket.pdf");
            Files.deleteIfExists(file.toPath());
        }
    }

    /**
     * Exports selected processes matching the given filter to the specified format
     * (CSV, Excel, or PDF) and writes the result to the HTTP response.
     * Selection is controlled via allSelected, selectedProcessIds, and excludedProcessIds.
     * @param filter
     *            optional user-defined filter string used to restrict processes
     * @param showClosedProcesses
     *            whether completed processes should be included in the export
     * @param showInactiveProjects
     *            whether processes from inactive projects should be included
     * @param format
     *            export format (CSV, Excel, or PDF)
     * @param allSelected
     *            true if all matching processes are selected,
     *            false if only explicitly selected processes are exported
     * @param selectedProcessIds
     *            IDs of processes explicitly selected
     * @param excludedProcessIds
     *            IDs of processes explicitly excluded
     */
    public void export(String filter, boolean showClosedProcesses, boolean showInactiveProjects, ExportFormat format,
                       boolean allSelected, Collection<Integer> selectedProcessIds, Collection<Integer> excludedProcessIds)
            throws IOException, DocumentException {
        FacesContext facesContext = FacesContext.getCurrentInstance();
        if (!facesContext.getResponseComplete()) {
            List<ProcessExportDTO> results =
                    getProcessesForExport(
                            filter,
                            showClosedProcesses,
                            showInactiveProjects,
                            ServiceManager.getUserService().getSessionClientId(),
                            allSelected,
                            selectedProcessIds,
                            excludedProcessIds
                    );
            if (results.isEmpty()) {
                return;
            }
            ExternalContext response = prepareHeaderInformation(facesContext, format.getFilename());
            try (OutputStream out = response.getResponseOutputStream()) {
                SearchResultGeneration sr = new SearchResultGeneration(results, filter);
                switch (format) {
                    case CSV -> sr.writeCsv(out);
                    case EXCEL -> sr.writeExcel(out);
                    case PDF -> sr.writePdf(out);
                    default -> throw new IllegalArgumentException("Unsupported export format: " + format);
                }
                facesContext.responseComplete();
                out.flush();
            }
        }
    }

    /**
     * Good explanation how it should be implemented:
     * https://stackoverflow.com/a/9394237/2701807.
     *
     * @param facesContext
     *            context
     * @param file
     *            temporal file which contains content to save
     * @param fileName
     *            name of the new docket file
     */
    private void writeToOutputStream(FacesContext facesContext, File file, String fileName) throws IOException {
        ExternalContext externalContext = prepareHeaderInformation(facesContext, fileName);

        try (OutputStream outputStream = externalContext.getResponseOutputStream();
                FileInputStream fileInputStream = new FileInputStream(file)) {
            byte[] bytes = IOUtils.toByteArray(fileInputStream);
            outputStream.write(bytes);
            outputStream.flush();
        }
        facesContext.responseComplete();
    }

    private ExternalContext prepareHeaderInformation(FacesContext facesContext, String outputFileName) {
        ExternalContext externalContext = facesContext.getExternalContext();
        externalContext.responseReset();

        String contentType = externalContext.getMimeType(outputFileName);
        externalContext.setResponseContentType(contentType);
        externalContext.setResponseHeader("Content-Disposition", "attachment;filename=\"" + outputFileName + "\"");

        return externalContext;
    }

    private static DocketInterface initialiseDocketModule() {
        KitodoServiceLoader<DocketInterface> loader = new KitodoServiceLoader<>(DocketInterface.class);
        return loader.loadModule();
    }

    /**
     * Returns the digital act of this process.
     *
     * @return the digital act of this process
     * @throws IOException
     *             if creating the process directory or reading the meta data file
     *             fails
     * @throws SAXException
     *            when schema definition for metadata file validation contains invalid XML syntax
     * @throws FileStructureValidationException
     *            when validating the metadata file fails
     */
    public LegacyMetsModsDigitalDocumentHelper getDigitalDocument(Process process) throws IOException, SAXException,
            FileStructureValidationException {
        return readMetadataFile(process).getDigitalDocument();
    }

    /**
     * Returns the type of the top element of the logical structure, and thus the
     * type of the workpiece of the process.
     *
     * @param process
     *            process whose root type is to be determined
     * @return the type of the logical structure of the workpiece, "" if unreadable
     */
    public static String getBaseType(Process process) {
        try {
            URI metadataFilePath = ServiceManager.getFileService().getMetadataFilePath(process);
            return ServiceManager.getMetsService().getBaseType(metadataFilePath);
        } catch (IOException | IllegalArgumentException | SAXException | FileStructureValidationException e) {
            logger.info("Could not determine base type for process {}: {}", process, e.getMessage());
            return "";
        }
    }

    /**
     * Returns the type of the top element of the logical structure, and thus the
     * type of the workpiece of the process.
     *
     * @param workpiece
     *            workpiece whose root type is to be determined
     * @return the type of the logical structure of the workpiece, "" if unreadable
     */
    public String getBaseType(Workpiece workpiece) {
        try {
            return ServiceManager.getMetsService().getBaseType(workpiece);
        } catch (IllegalArgumentException e) {
            logger.info("Could not determine base type for process {}: {}", workpiece.getId(), e.getMessage());
            return "";
        }
    }

    /**
     * Returns the type of the top element of the logical structure, and thus
     * the type of the workpiece of the process.
     *
     * @param processId
     *            id of the process whose root type is to be determined
     * @return the type of root element of the logical structure of the
     *         workpiece
     * @throws DAOException
     *             if the type cannot be found in the index (e.g. because the
     *             process cannot be found in the index)
     */
    public String getBaseType(int processId) throws DAOException {
        Process process = getById(processId);
        if (Objects.nonNull(process)) {
            return process.getBaseType();
        }
        return "";
    }

    /**
     * Retrieves a mapping of process IDs to their corresponding base types.
     *
     * @param processIds
     *            list of document IDs to retrieve and process.
     * @return a map where the keys are document IDs and the values are their
     *         associated base types
     */
    public Map<Integer, String> getIdBaseTypeMap(List<Integer> processIds) {
        File metadata = new File(ConfigCore.getKitodoDataDirectory());
        return processIds.parallelStream().map(processId -> {
            File metafile = new File(new File(metadata, processId.toString()), "meta.xml");
            try {
                String content = FileUtils.readFileToString(metafile, UTF_8);
                Matcher type = TYPE_PATTERN.matcher(content);
                return Pair.of(processId, type.find() ? type.group(1) : "");
            } catch (IOException e) {
                logger.catching(Level.ERROR, e);
                return Pair.of(processId, e.getClass().getSimpleName());
            }
        }).collect(Collectors.toMap(Pair::getKey, Pair::getValue));
    }

    /**
     * Returns the titles of processes.
     *
     * @param processIds
     *            IDs of the processes
     * @return the title of each process that exists, by ID
     */
    public Map<Integer, String> getTitles(Collection<Integer> processIds) {
        if (processIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, String> titles = new HashMap<>();
        for (Object[] row : dao.getProjectionByQuery("SELECT p.id, p.title FROM Process p WHERE p.id IN (:ids)",
            Map.of("ids", processIds))) {
            titles.put((Integer) row[0], (String) row[1]);
        }
        return titles;
    }

    /**
     * Determines how many processes have a specific identifier.
     *
     * <p>
     * <b>API Note:</b><br>
     * This function counts the data records for the client, for which the
     * logged-in user is currently working.
     * 
     * <p>
     * <b>Implementation Requirements:</b><br>
     * This function requires that the thread is assigned to a logged-in user.
     *
     * <!-- Used to check whether a process identifier is already in use. In
     * both places, the result is only checked for > 0. -->
     *
     * @param title
     *            process name to be searched for
     * @return number of processes with this title
     */
    public Long findNumberOfProcessesWithTitle(String title) throws DAOException {
        BeanQuery query = new BeanQuery(Process.class);
        int sessionClientId = ServiceManager.getUserService().getSessionClientId();
        query.restrictToClient(sessionClientId);
        query.addStringRestriction("title", title);
        return count(query.formCountQuery(), query.getQueryParameters());
    }

    /**
     * Sanitizes a possibly dirty reference URI and extracts from it the
     * operation ID of the referenced process. In case of error, a speaking
     * exception is thrown.
     *
     * @param uri
     *            URI of the reference to the process number
     * @return process number
     * @throws SecurityException
     *             if the URI names a forbidden protocol or column
     * @throws IllegalArgumentException
     *             if the URI tries to reference a foreign database or if the
     *             query has a wrong format
     * @throws ClassCastException
     *             if the URI references a wrong class / table
     */
    public int processIdFromUri(URI uri) {
        if (!"database".equals(uri.getScheme())) {
            throw new SecurityException("Protocol not allowed: " + uri.getScheme());
        }
        if (Objects.nonNull(uri.getAuthority()) || Objects.nonNull(uri.getPath()) && !uri.getPath().isEmpty()) {
            throw new IllegalArgumentException("Linking across databases is not supported");
        }
        if (Objects.isNull(uri.getQuery())) {
            throw new IllegalArgumentException("No query in database request");
        }
        String[] queryArguments = uri.getQuery().split("&");
        String[] key = queryArguments[0].split("=", 2);
        String[] keySegments = key[0].split("\\.");
        if (queryArguments.length > 1 || keySegments.length > 2) {
            throw new IllegalArgumentException("Complex queries is not supported");
        }
        if (keySegments.length > 1 && !"id".equals(keySegments[1])) {
            throw new SecurityException("Filtering on '" + keySegments[1] + "' is not allowed");
        }
        if (!"process".equals(keySegments[0])) {
            throw new ClassCastException("'" + keySegments[0] + "' cannot be cast to 'process'");
        }
        return Integer.parseInt(key[1]);
    }

    /**
     * Method for avoiding redundant code for exception handling. //TODO: should
     * this exceptions be handled that way?
     *
     * @param newFile
     *            as Fileformat
     * @param process
     *            as Process object
     * @return false if no exception appeared
     */
    public boolean handleExceptionsForConfiguration(LegacyMetsModsDigitalDocumentHelper newFile, Process process) {
        Optional<String> rules = ConfigCore.getOptionalString(ParameterCore.COPY_DATA_ON_EXPORT);
        if (rules.isPresent()) {
            try {
                new DataCopier(rules.get()).process(new CopierData(newFile, process));
            } catch (ConfigurationException e) {
                Helper.setErrorMessage("dataCopier.syntaxError", logger, e);
                return true;
            }
        }
        return false;
    }

    /**
     * Download images.
     *
     * @param process
     *            process object
     * @param userHome
     *            save file
     * @param atsPpnBand
     *            String
     * @param directorySuffix
     *            String
     */
    public void downloadImages(Process process, URI userHome, String atsPpnBand, final String directorySuffix)
            throws IOException {

        // determine the output path
        URI tifDirectory = getImagesTifDirectory(true, process.getId(), process.getTitle(),
            process.getProcessBaseUri());

        // copy the source folder to the destination folder
        if (fileService.fileExist(tifDirectory) && !fileService.getSubUris(tifDirectory).isEmpty()) {
            URI destination = userHome.resolve(File.separator + atsPpnBand + directorySuffix);

            // with Agora import simply create the folder
            if (!fileService.fileExist(destination)) {
                fileService.createDirectory(userHome, atsPpnBand + directorySuffix);
            }
            copyProcessFiles(tifDirectory, destination, ImageHelper.dataFilter);
        }
    }

    private void copyProcessFiles(URI source, URI destination, FilenameFilter filter) throws IOException {
        List<URI> files = fileService.getSubUris(filter, source);

        for (URI file : files) {
            if (fileService.isFile(file)) {
                URI target = destination.resolve(File.separator + fileService.getFileNameWithExtension(file));
                fileService.copyFile(file, target);
            }
        }
    }

    /**
     * write MetsFile to given Path.
     *
     * @param process
     *            the Process to use
     * @param targetFileName
     *            the filename where the metsfile should be written
     * @param gdzfile
     *            the FileFormat-Object to use for Mets-Writing
     */
    protected boolean writeMetsFile(Process process, String targetFileName, LegacyMetsModsDigitalDocumentHelper gdzfile)
            throws IOException {
        LegacyPrefsHelper preferences = ServiceManager.getRulesetService().getPreferences(process.getRuleset());
        LegacyMetsModsDigitalDocumentHelper mm = new LegacyMetsModsDigitalDocumentHelper(preferences.getRuleset());
        // before creating mets file, change relative path to absolute -
        LegacyMetsModsDigitalDocumentHelper dd = gdzfile.getDigitalDocument();
        if (Objects.isNull(dd.getFileSet())) {
            Helper.setErrorMessage(process.getTitle() + ": digital document does not contain images; aborting");
            return false;
        }

        //get the topstruct element of the digital document depending on anchor property
        LegacyDocStructHelperInterface topElement = dd.getLogicalDocStruct();

        //if the top element does not have any image related, set them all
        if (topElement.getAllToReferences("logical_physical").isEmpty()) {
            if (Objects.nonNull(dd.getPhysicalDocStruct()) && dd.getPhysicalDocStruct().getAllChildren().isEmpty()) {
                Helper.setMessage(process.getTitle()
                        + ": topstruct element does not have any referenced images yet; temporarily adding them "
                        + "for mets file creation");
                for (LegacyDocStructHelperInterface mySeitenDocStruct : dd.getPhysicalDocStruct().getAllChildren()) {
                    topElement.addReferenceTo(mySeitenDocStruct, "logical_physical");
                }
            } else {
                Helper.setErrorMessage(process.getTitle() + ": could not find any referenced images, export aborted");
                return false;
            }
        }

        mm.setDigitalDocument(dd);
        mm.write(targetFileName);
        Helper.setMessage(process.getTitle() + ": ", "exportFinished");
        return true;
    }

    /**
     * Get data files.
     *
     * @return String
     */
    public List<URI> getDataFiles(Process process) throws InvalidImagesException {
        URI dir;
        try {
            dir = getImagesTifDirectory(true, process.getId(), process.getTitle(), process.getProcessBaseUri());
        } catch (RuntimeException e) {
            throw new InvalidImagesException(e);
        }

        List<URI> dataList = new ArrayList<>();
        List<URI> files = fileService.getSubUris(ImageHelper.dataFilter, dir);
        if (!files.isEmpty()) {
            dataList.addAll(files);
            Collections.sort(dataList);
        }
        return dataList;
    }

    /**
     * Creates a List of Docket data for the given processes.
     *
     * @param processes
     *            the process to create the docket data for.
     * @return A List of DocketData objects
     */
    private List<DocketData> getDocketData(List<Process> processes) throws IOException {
        List<DocketData> docketData = new ArrayList<>();
        for (Process process : processes) {
            docketData.add(getDocketData(process));
        }
        return docketData;
    }

    /**
     * Creates the DocketData for a given Process.
     *
     * @param process
     *            The process to create the docket data for.
     * @return The DocketData for the process.
     */
    private static DocketData getDocketData(Process process) throws IOException {
        DocketData docketdata = new DocketData();

        docketdata.setCreationDate(process.getCreationDate().toString());
        URI metadataFilePath = fileService.getMetadataFilePath(process);
        docketdata.setMetadataFile(fileService.getFile(metadataFilePath).toURI());
        if (Objects.nonNull(process.getParent())) {
            docketdata.setParent(getDocketData(process.getParent()));
        }
        docketdata.setProcessId(process.getId().toString());
        docketdata.setProcessName(process.getTitle());
        docketdata.setProjectName(process.getProject().getTitle());
        docketdata.setRulesetName(process.getRuleset().getTitle());
        docketdata.setComments(getDocketDataForComments(process.getComments()));

        if (!process.getTemplates().isEmpty()) {
            docketdata.setTemplateProperties(getDocketDataForProperties(process.getTemplates()));
        }
        if (!process.getWorkpieces().isEmpty()) {
            docketdata.setWorkpieceProperties(getDocketDataForProperties(process.getWorkpieces()));
        }
        docketdata.setProcessProperties(getDocketDataForProperties(process.getProperties()));

        return docketdata;
    }

    private static ArrayList<org.kitodo.api.docket.Property> getDocketDataForProperties(List<Property> properties) {
        ArrayList<org.kitodo.api.docket.Property> propertiesForDocket = new ArrayList<>();
        for (Property property : properties) {
            org.kitodo.api.docket.Property propertyForDocket = new org.kitodo.api.docket.Property();
            propertyForDocket.setId(property.getId());
            propertyForDocket.setTitle(property.getTitle());
            propertyForDocket.setValue(property.getValue());

            propertiesForDocket.add(propertyForDocket);

        }

        return propertiesForDocket;
    }

    private static List<String> getDocketDataForComments(List<Comment> comments) {
        List<String> commentsForDocket = new ArrayList<>();
        DateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        for (Comment comment : comments) {
            String commentString = dateFormat.format(comment.getCreationDate()) + " "
                    + comment.getAuthor().getFullName() + ": " + comment.getMessage();
            commentsForDocket.add(commentString);
        }
        return commentsForDocket;
    }

    private Map<String, Object> iterateOverJsonObject(JSONObject xmlJSONObject) {
        Iterator<String> keys = xmlJSONObject.keys();
        Map<String, Object> json = new HashMap<>();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = xmlJSONObject.get(key);
            if (value instanceof String || value instanceof Integer) {
                json.put(prepareKey(key), value);
            } else if (value instanceof Long || value instanceof BigInteger) {
                json.put(prepareKey(key), value.toString());
            } else if (value instanceof JSONObject jsonObject) {
                Map<String, Object> map = iterateOverJsonObject(jsonObject);
                json.put(prepareKey(key), map);
            } else if (value instanceof JSONArray) {
                json.put(prepareKey(key), iterateOverJsonArray((JSONArray) value));
            }
        }
        return json;
    }

    private Object iterateOverJsonArray(JSONArray jsonArray) {
        int jsonArraySize = jsonArray.length();
        List<Object> json = new ArrayList<>(jsonArraySize);
        for (int i = 0; i < jsonArraySize; i++) {
            Object value = jsonArray.get(i);
            if (value instanceof JSONObject) {
                json.add(iterateOverJsonObject((JSONObject) value));
            } else if (value instanceof String) {
                json.add(value);
            } else if (value instanceof JSONArray) {
                json.add(iterateOverJsonArray((JSONArray) value));
            }
        }
        return json;
    }

    private String prepareKey(String key) {
        if (key.contains(":")) {
            return key.substring(key.indexOf(':') + 1);
        }
        return key;
    }

    /**
     * Retrieve and return process property value of property with given name
     * 'propertyName' from given Process 'process'.
     *
     * @param process
     *            the Process object from which the property value is retrieved
     * @param propertyName
     *            name of the property for the property value is retrieved
     * @return property value if process has property with name 'propertyName',
     *         empty String otherwise
     */
    public static String getPropertyValue(Process process, String propertyName) {
        // metadata is saved to workpiece properties since Kitodo 3.9
        for (Property workpieceProperty : process.getWorkpieces()) {
            if (workpieceProperty.getTitle().equals(propertyName)) {
                return workpieceProperty.getValue();
            }
        }
        // metadata was saved to general properties before Kitodo 3.9
        for (Property property : process.getProperties()) {
            if (property.getTitle().equals(propertyName)) {
                return property.getValue();
            }
        }
        // arbitrary data can also be saved to template properties manually; this is not a standard use case, but it is possible
        for (Property templateProperty : process.getTemplates()) {
            if (templateProperty.getTitle().equals(propertyName)) {
                return templateProperty.getValue();
            }
        }
        return "";
    }

    /**
     * Calculate and return duration/age of given process as a String.
     *
     * @param process
     *            Process object for which duration/age is calculated
     * @return process age of given process
     */
    public static String getProcessDuration(Process process) {
        LocalDateTime createLocalDate = process.getCreationDate().toInstant().atZone(ZoneId.systemDefault())
                .toLocalDateTime();
        Duration duration = Duration.between(createLocalDate, LocalDateTime.now());
        return String.format("%sd; %sh", duration.toDays(),
            duration.toHours() - TimeUnit.DAYS.toHours(duration.toDays()));
    }

    /**
     * Updates the children linked in the database to those specified in the
     * logical structure. Processes linked in the logical structure are linked
     * in the database. For processes that are not linked in the logical
     * structure, the link in the database is removed.
     *
     * @param process
     *            parent process
     * @param logicalStructure
     *            the current state of the logical structure
     * @throws DAOException
     *             if a process is referenced with a URI whose ID does not
     *             appear in the database
     * @throws DAOException
     *             if the process cannot be saved
     */
    public void updateChildrenFromLogicalStructure(Process process, LogicalDivision logicalStructure)
            throws DAOException {
        removeLinksFromNoLongerLinkedProcesses(process, logicalStructure);
        addNewLinks(process, logicalStructure);
    }

    private void removeLinksFromNoLongerLinkedProcesses(Process process, LogicalDivision logicalStructure)
            throws DAOException {
        ArrayList<Process> childrenToRemove = new ArrayList<>(process.getChildren());
        childrenToRemove.removeAll(getProcessesLinkedInLogicalDivision(logicalStructure));
        for (Process childToRemove : childrenToRemove) {
            childToRemove.setParent(null);
            process.getChildren().remove(childToRemove);
            save(childToRemove);
        }
        if (!childrenToRemove.isEmpty()) {
            save(process);
        }
    }

    private void addNewLinks(Process process, LogicalDivision logicalStructure)
            throws DAOException {
        HashSet<Process> childrenToAdd = getProcessesLinkedInLogicalDivision(logicalStructure);
        process.getChildren().forEach(childrenToAdd::remove);
        for (Process childToAdd : childrenToAdd) {
            childToAdd.setParent(process);
            process.getChildren().add(childToAdd);
            save(childToAdd);
        }
        if (!childrenToAdd.isEmpty()) {
            save(process);
        }
    }

    private HashSet<Process> getProcessesLinkedInLogicalDivision(
            LogicalDivision logicalDivision) throws DAOException {
        HashSet<Process> processesLinkedInLogicalDivision = new HashSet<>();
        if (Objects.nonNull(logicalDivision.getLink())) {
            int processId = processIdFromUri(logicalDivision.getLink().getUri());
            processesLinkedInLogicalDivision.add(getById(processId));
        }
        for (LogicalDivision child : logicalDivision.getChildren()) {
            processesLinkedInLogicalDivision.addAll(getProcessesLinkedInLogicalDivision(child));
        }
        return processesLinkedInLogicalDivision;
    }

    /**
     * Set given Process "parentProcess" as parent of given Process "childProcess" and Process "childProcess" as child
     * of given Process "parentProcess".
     * @param parentProcess
     *          parentProcess of given childProcess
     * @param childProcess
     *          childProcess of given parentProcess
     */
    public static void setParentRelations(Process parentProcess, Process childProcess) {
        childProcess.setParent(parentProcess);
        parentProcess.getChildren().add(childProcess);
    }

    /**
     * Get all parent processes of given Process recursively.
     * @param process the Process to get the parent process for
     * @return List of parent Processes
     */
    public static List<Process> getAllParentProcesses(Process process) {
        List<Process> parents = new ArrayList<>();
        while (Objects.nonNull(process.getParent())) {
            parents.addFirst(process.getParent());
            process = process.getParent();
        }
        return parents;
    }

    /**
     * Gets the number of immediate children of the given process.
     * 
     * @param processId
     *            id of the process
     * @return number of immediate children
     * @throws DAOException
     *             when query to database fails
     */
    public int getNumberOfChildren(int processId) throws DAOException {
        return Math.toIntExact(count("SELECT COUNT(*) FROM Process WHERE parent.id = " + processId));
    }

    /**
     * Checks whether the given parent process has any child processes
     * that are not in a completed state.
     *
     * @param parentProcess
     *            the parent process whose child processes are being checked
     * @return true if there is at least one incomplete child process,
     *         false if all children are completed
     */
    public boolean hasIncompleteChildren(Process parentProcess) {
        String hql = "FROM Process p WHERE p.parent = :parent "
                + "AND (p.sortHelperStatus NOT IN (:completedStates) OR p.sortHelperStatus IS NULL)";
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("parent", parentProcess);
        parameters.put("completedStates", List.of(
                ProcessState.COMPLETED20.getValue(),
                ProcessState.COMPLETED.getValue()
        ));
        try {
            return dao.has(hql, parameters);
        } catch (DAOException e) {
            logger.error(e.getMessage(), e);
            return true;
        }
    }

    /**
     * Delete process by ID.
     *
     * @param processID
     *          ID of process to delete
     * @throws DAOException
     *          when loading or deleting process fails
     * @throws IOException
     *          when deleting process fails
     * @throws SAXException
     *          when an error occurs during XML validation of potential parent processes' workpiece during during removal
     *          of process links due to schema invalid parent process metadata files
     * @throws FileStructureValidationException
     *          when deleting process fails during removal of process links from potential parent process due to schema invalid
     *          parent process metadata files
     */
    public static void deleteProcess(int processID) throws DAOException, IOException, SAXException,
            FileStructureValidationException {
        Process process = ServiceManager.getProcessService().getById(processID);
        deleteProcess(process);
    }

    /**
     * Delete given process.
     *
     * @param processToDelete
     *          process to delete
     * @throws DAOException
     *          when updating or deleting process fails
     * @throws IOException
     *          when removing link to potential parent process fails
     * @throws SAXException
     *          when an error occurs during XML validation of potential parent processes' workpiece during during removal
     *          of process links due to schema invalid parent process metadata files
     * @throws FileStructureValidationException
     *          when deleting process fails during removal of process links from potential parent process due to schema invalid
     *          parent process metadata files
     */
    public static void deleteProcess(Process processToDelete) throws DAOException, IOException, SAXException,
            FileStructureValidationException {
        deleteMetadataDirectory(processToDelete);

        processToDelete.setProject(null);
        processToDelete.setTemplate(null);
        processToDelete.getBatches().clear();
        processToDelete.getTemplates().clear();

        List<Property> propertiesToDelete = new ArrayList<>(processToDelete.getWorkpieces());
        processToDelete.getWorkpieces().clear();
        ProcessService processService = ServiceManager.getProcessService();
        processService.save(processToDelete);
        for (Property property : propertiesToDelete) {
            ServiceManager.getPropertyService().remove(property);
        }
        Process parent = processToDelete.getParent();
        if (Objects.nonNull(parent)) {
            MetadataEditor.removeLink(parent, processToDelete.getId());
        }
        processService.remove(processToDelete);
    }

    private static void deleteMetadataDirectory(Process process) {
        for (Task task : process.getTasks()) {
            deleteSymlinksFromUserHomes(task);
        }
        try {
            FileService fileService = ServiceManager.getFileService();
            fileService.delete(ServiceManager.getProcessService().getProcessDataDirectory(process));
            URI ocrDirectory = fileService.getOcrDirectory(process);
            if (fileService.fileExist(ocrDirectory)) {
                fileService.delete(ocrDirectory);
            }
        } catch (IOException | RuntimeException e) {
            Helper.setErrorMessage("errorDirectoryDeleting", new Object[] {Helper.getTranslation("metadata") }, logger,
                    e);
        }
    }

    /**
     * Delete symlinks from user home directories.
     *
     * @param task Task for which symlinks are removed
     */
    public static void deleteSymlinksFromUserHomes(Task task) {
        if (Objects.nonNull(task.getProcessingUser()) && (task.isTypeImagesRead() || task.isTypeImagesWrite())) {
            WebDav webDav = new WebDav();
            try {
                webDav.uploadFromHome(task.getProcessingUser(), task.getProcess());
            } catch (RuntimeException e) {
                Helper.setErrorMessage(e.getLocalizedMessage(), logger, e);
            }
        }
    }

    /**
     * Get the node list from metadata file by the xpath.
     *
     * @param process
     *            The process for which the metadata file is searched for
     * @param xpath
     *            The xpath to get to the node list
     * @return The node list of process by the of xpath
     */
    public NodeList getNodeListFromMetadataFile(Process process, String xpath) throws IOException {
        try (InputStream fileInputStream = ServiceManager.getFileService().readMetadataFile(process)) {
            DocumentBuilderFactory builderFactory = XMLSecurity.newDocumentBuilderFactory();
            builderFactory.setNamespaceAware(true);
            DocumentBuilder builder = builderFactory.newDocumentBuilder();
            org.w3c.dom.Document xmlDocument = builder.parse(fileInputStream);

            XPath xPath = XPathFactory.newInstance().newXPath();
            xPath.setNamespaceContext(new KitodoNamespaceContext());
            return (NodeList) xPath.compile(xpath).evaluate(xmlDocument, XPathConstants.NODESET);
        } catch (ParserConfigurationException | SAXException | XPathExpressionException e) {
            logger.error(e.getMessage(), e);
            throw new IOException(e);
        }
    }

    /**
     * Export Mets.
     *
     * @param processId
     *            Id of which process should be exported
     * @throws DAOException
     *             Thrown on database error
     * @throws DAOException
     *             Thrown on index error
     * @throws IOException
     *             Thrown on I/O error
     * @throws SAXException
     *             When starting the export fails
     * @throws FileStructureValidationException
     *             when XML validation of process metadata file fails during export
     */
    public static void exportMets(int processId) throws DAOException, IOException, SAXException, FileStructureValidationException {
        Process process = ServiceManager.getProcessService().getById(processId);
        ExportMets export = new ExportMets();
        export.startExport(process);
    }

    /**
     * Link a list of given processes to user home directory.
     *
     * @param processes List of processes
     * @throws DAOException Thrown on database like error
     */
    public static void downloadToHome(List<Process> processes) throws DAOException {
        WebDav webDav = new WebDav();
        for (Process processForDownload : processes) {
            downloadToHome(webDav, processForDownload.getId());
        }
    }

    /**
     * Download to home for single process. First check if this volume is currently
     * being edited by another user and placed in his home directory, otherwise
     * download.
     *
     * @param webDav
     *            for download
     * @param processId
     *            ID of process for which download is going to be performed
     */
    public static void downloadToHome(WebDav webDav, int processId) throws DAOException {
        Process process = ServiceManager.getProcessService().getById(processId);
        if (Objects.nonNull(process)) {
            if (ServiceManager.getProcessService().isImageFolderInUse(process)) {
                Helper.setMessage(
                        Helper.getTranslation("directory ") + " " + process.getTitle() + " "
                                + Helper.getTranslation("isInUse"),
                        ServiceManager.getUserService()
                                .getFullName(ServiceManager.getProcessService().getImageFolderInUseUser(process)));
                webDav.downloadToHome(process, true);
            } else {
                webDav.downloadToHome(process, false);
            }
        }
    }

    /** 
     * Upload from home for list of processes for current user. 
     * Deletes symlinks in home directory of current user.
     * 
     * @param processes the list of processes
     */
    public static void uploadFromHome(List<Process> processes) {
        WebDav webDav = new WebDav();
        User currentUser = ServiceManager.getUserService().getCurrentUser();
        for (Process process : processes) {
            try {
                webDav.uploadFromHome(currentUser, process);
            } catch (RuntimeException e) {
                Helper.setErrorMessage(e.getLocalizedMessage(), logger, e);
            }
        }
    }

    /**
     * Check and return whether the process with the ID 'processId' has any correction comments or not.
     *
     * @param processID
     *          ID of process to check
     * @return CorrectionComment status of process
     */
    public static CorrectionComments hasCorrectionComment(int processID) throws DAOException {
        Process process = ServiceManager.getProcessService().getById(processID);
        List<Comment> correctionComments = ServiceManager.getCommentService().getAllCommentsByProcess(process)
                .stream().filter(c -> CommentType.ERROR.equals(c.getType())).toList();
        if (correctionComments.isEmpty()) {
            return NO_CORRECTION_COMMENTS;
        } else if (correctionComments.stream().anyMatch(c -> !c.isCorrected())) {
            return OPEN_CORRECTION_COMMENTS;
        } else {
            return NO_OPEN_CORRECTION_COMMENTS;
        }
    }

    /**
     * Retrieve comments for the given process.
     *
     * @param process
     *          process for which the tooltip is created
     * @return List containing comments of given process
     *
     * @throws DAOException thrown when process cannot be loaded from database
     */
    public List<Comment> getComments(Process process) throws DAOException {
        return ServiceManager.getCommentService().getAllCommentsByProcess(process);
    }

    /**
     * Check and return if child process for given Process process can be created via calendar or not.
     *
     * @param process Process for which child processes may be created via calendar
     * @return whether child processes for the given Process can be created via the calendar or not
     * @throws DAOException if process could not be loaded from database
     * @throws IOException if ruleset file could not be read
     */
    public static boolean canCreateProcessWithCalendar(Process process)
            throws DAOException, IOException {
        Collection<String> functionalDivisions;
        if (Objects.isNull(process.getRuleset())) {
            return false;
        }
        Integer rulesetId = process.getRuleset().getId();
        if (RULESET_CACHE_FOR_CREATE_FROM_CALENDAR.containsKey(rulesetId)) {
            functionalDivisions = RULESET_CACHE_FOR_CREATE_FROM_CALENDAR.get(rulesetId);
        } else {
            Ruleset ruleset = ServiceManager.getRulesetService().getById(rulesetId);
            functionalDivisions = ServiceManager.getRulesetService().openRuleset(ruleset)
                    .getFunctionalDivisions(FunctionalDivision.CREATE_CHILDREN_WITH_CALENDAR);
            RULESET_CACHE_FOR_CREATE_FROM_CALENDAR.put(rulesetId, functionalDivisions);
        }
        return functionalDivisions.contains(process.getBaseType());
    }

    /**
     * Check and return if child process for given Process process can be created or not.
     *
     * @param process Process for which child processes may be created
     * @return whether child processes for the given Process can be created via the calendar or not
     * @throws DAOException if process could not be loaded from database
     * @throws IOException if ruleset file could not be read
     */
    public static boolean canCreateChildProcess(Process process) throws DAOException,
            IOException {
        Collection<String> functionalDivisions;
        if (Objects.isNull(process.getRuleset())) {
            return false;
        }
        Integer rulesetId = process.getRuleset().getId();
        if (RULESET_CACHE_FOR_CREATE_CHILD_FROM_PARENT.containsKey(rulesetId)) {
            functionalDivisions = RULESET_CACHE_FOR_CREATE_CHILD_FROM_PARENT.get(rulesetId);
        } else {
            Ruleset ruleset = ServiceManager.getRulesetService().getById(rulesetId);
            functionalDivisions = ServiceManager.getRulesetService().openRuleset(ruleset)
                    .getFunctionalDivisions(FunctionalDivision.CREATE_CHILDREN_FROM_PARENT);
            RULESET_CACHE_FOR_CREATE_CHILD_FROM_PARENT.put(rulesetId, functionalDivisions);
        }
        String baseType = process.getBaseType();
        if (Objects.isNull(baseType)) {
            baseType = getBaseType(process);
            process.setBaseType(baseType);
        }
        return functionalDivisions.contains(baseType);
    }

    /**
     * Starts generation of xml logfile for current process.
     */
    public static void createXML(Process process, User user) throws IOException {
        DocketInterface xmlExport = initialiseDocketModule();
        String directory = new File(ServiceManager.getUserService().getHomeDirectory(user)).getPath();
        String destination = directory + "/" + Helper.getNormalizedTitle(process.getTitle()) + "_log.xml";
        xmlExport.exportXmlLog(getDocketData(process), destination);
    }

    /**
     * Renames a process.
     * 
     * @param process
     *            process to be renamed
     * @param newProcessTitle
     *            new process name
     * @throws IOException
     *             if an error occurs while accessing the file system
     */
    public void renameProcess(Process process, String newProcessTitle) throws IOException {
        renamePropertiesValuesForProcessTitle(process.getProperties(), process.getTitle(), newProcessTitle);
        renamePropertiesValuesForProcessTitle(process.getTemplates(), process.getTitle(), newProcessTitle);
        removePropertiesWithEmptyTitle(process.getWorkpieces(), process);

        renameImageDirectories(process, newProcessTitle);
        renameOcrDirectories(process, newProcessTitle);
        renameDefinedDirectories(process, newProcessTitle);

        process.setTitle(newProcessTitle);
    }

    private void renamePropertiesValuesForProcessTitle(List<Property> properties, String processTitle, String newProcessTitle) {
        for (Property property : properties) {
            if (Objects.nonNull(property.getValue()) && property.getValue().contains(processTitle)) {
                property.setValue(property.getValue().replaceAll(processTitle, newProcessTitle));
            }
        }
    }

    /**
     * Removes properties with empty title.
     * 
     * <p>
     * TODO: Is it really a case that title is empty?
     * 
     * @param properties
     *            property list to be checked
     * @param process
     *            process from which the properties are to be deleted
     */
    public void removePropertiesWithEmptyTitle(List<Property> properties, Process process) {
        for (Property processProperty : properties) {
            if (Objects.isNull(processProperty.getTitle()) || processProperty.getTitle().isEmpty()) {
                processProperty.getProcesses().clear();
                process.getProperties().remove(processProperty);
            }
        }
    }

    private void renameImageDirectories(Process process, String newProcessTitle) throws IOException {
        URI imageDirectory = fileService.getImagesDirectory(process);
        renameDirectories(imageDirectory, process, newProcessTitle);
    }

    private void renameOcrDirectories(Process process, String newProcessTitle) throws IOException {
        URI ocrDirectory = fileService.getOcrDirectory(process);
        renameDirectories(ocrDirectory, process, newProcessTitle);
    }

    private void renameDirectories(URI directory, Process process, String newProcessTitle) throws IOException {
        if (fileService.isDirectory(directory)) {
            List<URI> subDirs = fileService.getSubUris(directory);
            for (URI imageDir : subDirs) {
                if (fileService.isDirectory(imageDir)) {
                    fileService.renameFile(imageDir, imageDir.toString().replace(process.getTitle(), newProcessTitle));
                }
            }
        }
    }

    private void renameDefinedDirectories(Process process, String newProcessTitle) {
        String[] processDirs = ConfigCore.getStringArrayParameter(ParameterCore.PROCESS_DIRS);
        for (String processDir : processDirs) {
            // TODO: check it out
            URI processDirAbsolute = ServiceManager.getProcessService().getProcessDataDirectory(process)
                    .resolve(processDir.replace("(processtitle)", process.getTitle()));

            File dir = new File(processDirAbsolute);
            boolean renamed;
            if (dir.isDirectory()) {
                renamed = dir.renameTo(new File(dir.getAbsolutePath().replace(process.getTitle(), newProcessTitle)));
                if (!renamed) {
                    Helper.setErrorMessage("errorRenaming", new Object[] {dir.getName() });
                }
            }
        }
    }

    /**
     * Create and return PieChartModel for given process values.
     *
     * @param processValues Map containing process values
     * @return PieChartModel
     */
    public PieChartModel getPieChardModel(Map<String, Integer> processValues) {

        PieChartDataSet dataSet = new PieChartDataSet();
        List<Number> values = new ArrayList<>(processValues.values());
        dataSet.setData(values);

        dataSet.setBackgroundColor(BG_COLORS);

        ChartData data = new ChartData();
        data.addChartDataSet(dataSet);
        ArrayList<String> labels = new ArrayList<>();
        for (Map.Entry<String, Integer> processValueEntry : processValues.entrySet()) {
            labels.add(processValueEntry.getKey().concat(" ").concat(processValueEntry.getValue().toString()));
        }
        data.setLabels(labels);

        PieChartModel pieModel = new PieChartModel();
        pieModel.setData(data);
        return pieModel;
    }

    /**
     * Create and return HorizontalBarChartModel for given processes.
     *
     * @param processes List of processes
     * @return HorizontalBarChartModel
     */
    public HorizontalBarChartModel getBarChartModel(List<Process> processes) {
        LinkedHashMap<String, LinkedHashMap<String,Integer>> durationOfTasks = new LinkedHashMap<>();
        for (Process selectedProcess : processes) {
            LinkedHashMap<String,Integer> taskValues = new LinkedHashMap<>();
            for (Task task  : selectedProcess.getTasks()) {
                long durationInDays = ServiceManager.getTaskService().getDurationInDays(task);
                taskValues.put(task.getTitle(), Math.toIntExact(durationInDays));
            }
            durationOfTasks.put(selectedProcess.getTitle(), taskValues);
        }
        ChartData data = new ChartData();
        boolean isTask;
        int i = 0;
        while (true) {
            isTask = false;
            HorizontalBarChartDataSet barDataSet = new HorizontalBarChartDataSet();
            List<Number> taskDurations = new ArrayList<>();
            for (String processTitle : durationOfTasks.keySet()) {
                LinkedHashMap<String, Integer> tasksForProcess = durationOfTasks.get(processTitle);
                ArrayList<Integer> durations = new ArrayList<>(tasksForProcess.values());
                Integer taskDuration = 0;
                if (durations.size() > i) {
                    barDataSet.setLabel(new ArrayList<>(tasksForProcess.keySet()).get(i));
                    taskDuration = durations.get(i);
                    isTask = true;
                }
                taskDurations.add(taskDuration);
            }
            if (isTask) {
                barDataSet.setStack("Stack 0");
                barDataSet.setBackgroundColor(BG_COLORS.get(i % BG_COLORS.size()));
                barDataSet.setData(taskDurations);
                data.addChartDataSet(barDataSet);
                i++;
            } else {
                break;
            }
        }
        List<String> labels = new ArrayList<>(durationOfTasks.keySet());
        data.setLabels(labels);

        HorizontalBarChartModel horizontalBarChartModel = new HorizontalBarChartModel();
        horizontalBarChartModel.setData(data);
        horizontalBarChartModel.setOptions(getBarChartOptions());
        return horizontalBarChartModel;
    }

    private BarChartOptions getBarChartOptions() {
        CartesianLinearAxes linearAxes = new CartesianLinearAxes();
        linearAxes.setStacked(true);
        BarChartOptions options = new BarChartOptions();

        Tooltip tooltip = new Tooltip();
        tooltip.setMode("index");
        tooltip.setIntersect(false);
        options.setTooltip(tooltip);
        return options;
    }

    /**
     * Aggregate and return statistical data about task status of given processes.
     *
     * @param processes List of processes for which statistical data is aggregated.
     * @return statistical data about tasks status of given processes
     */
    public Map<String, Integer> getProcessTaskStates(List<Process> processes) {
        Map<String, Integer> processTaskStates = new LinkedHashMap<>();
        for (Process process : processes) {
            Task currentTask = ServiceManager.getProcessService().getCurrentTask(process);
            if (Objects.nonNull(currentTask)) {
                String currentTaskTitle = currentTask.getTitle();
                if (processTaskStates.containsKey(currentTaskTitle)) {
                    processTaskStates.put(currentTaskTitle, Math.addExact(processTaskStates.get(currentTaskTitle), 1));
                } else {
                    processTaskStates.put(currentTaskTitle, 1);
                }
            }
        }
        return processTaskStates;
    }

    /**
     * Get all tasks of given process which should be visible to the user.
     * @param process process as Process object
     * @param user user to filter the tasks for
     * @return List of filtered tasks as Interface objects
     */
    public List<Task> getCurrentTasksForUser(Process process, User user) {
        Set<Integer> userRoles = user.getRoles().stream()
                .map(Role::getId)
                .collect(Collectors.toSet());
        return process.getTasks().stream()
                .filter(task -> TaskStatus.OPEN.equals(task.getProcessingStatus()) || TaskStatus.INWORK.equals(task.getProcessingStatus()))
                .filter(task -> !task.getRoleIds().stream()
                        .filter(userRoles::contains)
                        .collect(Collectors.toSet()).isEmpty())
                .collect(Collectors.toList());
    }

    /**
     * Finds all process IDs that have at least one child process.
     *
     * @param processIds process IDs to check
     * @return IDs of processes that have children
     */
    public Set<Integer> findProcessIdsWithChildren(Collection<Integer> processIds) throws DAOException {
        if (Objects.isNull(processIds) || processIds.isEmpty()) {
            return Collections.emptySet();
        }
        String hql = "SELECT DISTINCT p.parent.id "
                        + "FROM Process p "
                        + "WHERE p.parent.id IN (:ids)";

        Map<String, Object> parameters = Map.of("ids", processIds);
        List<Object[]> rows = dao.getProjectionByQuery(hql, parameters);
        return rows.stream()
                .map(row -> (Integer) row[0])
                .collect(Collectors.toSet());
    }

    /**
     * Finds all process IDs that have at least one visible task
     * for the given roles.
     *
     * @param processIds process IDs to check
     * @param roleIds role IDs used to determine task visibility
     * @return IDs of processes that have visible tasks
     */
    public Set<Integer> findProcessIdsWithVisibleTasks(
            Collection<Integer> processIds,
            Collection<Integer> roleIds) throws DAOException {
        String hql =
                "SELECT DISTINCT t.process.id "
                        + "FROM Task t "
                        + "JOIN t.roles r "
                        + "WHERE t.process.id IN (:processIds) "
                        + "AND t.processingStatus IN (:statuses) "
                        + "AND r.id IN (:roleIds)";

        Map<String, Object> params = Map.of(
                "processIds", processIds,
                "roleIds", roleIds,
                "statuses", List.of(TaskStatus.OPEN, TaskStatus.INWORK)
        );
        List<Object[]> rows = dao.getProjectionByQuery(hql, params);
        return rows.stream()
                .map(row -> (Integer) row[0])
                .collect(Collectors.toSet());
    }

    /**
     * Checks and returns whether the process with the given ID 'processId' can be exported or not.
     * @param process the process
     * @return whether process can be exported or not
     */
    public static boolean canBeExported(Process process) throws DAOException {
        Folder generatorSource = process.getProject().getGeneratorSource();
        // processes without a generator source should be exportable because they may contain multimedia files
        // that are not used as generator sources
        if (Objects.isNull(generatorSource)) {
            return true;
        }
        return FileService.hasImages(process, generatorSource);
    }

    /**
     * Returns processes to be offered as templates in the selection list,
     * sorted by title. If a user wants to create a larger number of processes
     * that are the same in many metadata, they can create one sample process
     * and then create copies of it.
     * 
     * @return processes to be offered in the choice list
     */
    public List<Process> getTemplateProcesses() throws DAOException {
        BeanQuery query = new BeanQuery(Process.class);
        query.restrictToClient(ServiceManager.getUserService().getSessionClientId());
        Collection<Integer> projectIDs = ServiceManager.getUserService().getCurrentUser().getProjects().stream().filter(
            Project::isActive).map(Project::getId).collect(Collectors.toList());
        query.restrictToProjects(projectIDs);
        query.addBooleanRestriction("inChoiceListShown", true);
        query.defineSorting("title", SortOrder.ASCENDING);
        return getByQuery(query.formQueryForAll(), query.getQueryParameters());
    }


    /**
     * Set import configuration of given processes.
     * @param processes list of processes for which import configuration is set
     * @param configurationId ID of import configuration to assign to processes
     * @return name of ImportConfiguration
     * @throws DAOException when loading import configuration by ID or saving updated processes fails
     */
    public String setImportConfigurationForMultipleProcesses(
            List<Process> processes, int configurationId) throws DAOException {

        ImportConfiguration importConfiguration =  ServiceManager.getImportConfigurationService().getById(configurationId);
        dao.setImportConfigurationForProcesses(
            processes.stream()
                .map(Process::getId)
                .toList(),
            importConfiguration);
        return importConfiguration.getTitle();
    }

    private int getNumberOfImagesForIndex(Workpiece workpiece) {
        return Math.toIntExact(Workpiece.treeStream(workpiece.getPhysicalStructure())
                .filter(physicalDivision -> Objects.equals(physicalDivision.getType(), PhysicalDivision.TYPE_PAGE)).count());
    }

    private int getNumberOfMetadata(Workpiece workpiece) {
        return Math.toIntExact(MetsService.countLogicalMetadata(workpiece));
    }

    private int getNumberOfStructures(Workpiece workpiece) {
        return Math.toIntExact(Workpiece.treeStream(workpiece.getLogicalStructure()).count());
    }

    /**
     * Update amount of referenced files, document structure elements and metadata fields in database.
     * @param process Process to update
     * @param save Save process in method call itself or not.
     * @throws DAOException Thrown if storing of process data in database is not possible
     */
    public void updateAmountOfInternalMetaInformation(Process process, boolean save) throws DAOException {
        if (Objects.isNull(process) || Objects.isNull(process.getId())) {
            logger.debug("Process was not saved yet so no meta information are available.");
            return;
        }

        URI metadataFileUri = ServiceManager.getProcessService().getMetadataFileUri(process);
        try {
            Workpiece workpiece = ServiceManager.getMetsService().loadWorkpiece(metadataFileUri, false);
            process.setSortHelperImages(getNumberOfImagesForIndex(workpiece));
            process.setSortHelperDocstructs(getNumberOfStructures(workpiece));
            process.setSortHelperMetadata(getNumberOfMetadata(workpiece));
            if (save) {
                super.save(process);
            }
        } catch (IOException | SAXException | FileStructureValidationException e) {
            logger.debug("Could not load meta file {} for gathering meta information!", metadataFileUri.toString());
        }
    }

    /**
     * Retrieves a list of processes prepared for export, applying the given filters.
     * Instead of returning full entities, it projects the data into {@link ProcessExportDTO}
     * objects suitable for use in reports or export (e.g., Excel, CSV).
     *
     * @param filter               optional user-defined filter string
     * @param includeClosed         whether to include closed processes
     * @param includeInactiveProjects whether to include inactive projects
     * @param sessionClientId       client ID to restrict the query
     * @param allSelected whether all matching processes are selected
     * @param selectedProcessIds IDs of explicitly selected processes if not all are selected
     * @param excludedProcessIds IDs of explicitly excluded processes if all are selected
     * @return list of processes as export-ready DTOs
     */
    public List<ProcessExportDTO> getProcessesForExport(
            String filter,
            boolean includeClosed,
            boolean includeInactiveProjects,
            int sessionClientId,
            boolean allSelected,
            Collection<Integer> selectedProcessIds,
            Collection<Integer> excludedProcessIds) {

        if (!allSelected && (Objects.isNull(selectedProcessIds) || selectedProcessIds.isEmpty())) {
            return Collections.emptyList();
        }

        BeanQuery query = createExportQuery(
                filter,
                includeClosed,
                includeInactiveProjects,
                sessionClientId,
                allSelected,
                selectedProcessIds,
                excludedProcessIds
        );

        String hql = "SELECT process.id, process.title, process.creationDate, "
                + "process.sortHelperImages, process.sortHelperDocstructs, process.sortHelperMetadata, "
                + "proj.title, process.sortHelperStatus "
                + query.formQueryWithoutSelect();

        List<Object[]> rows = dao.getProjectionByQuery(hql, query.getQueryParameters());

        List<ProcessExportDTO> result = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            result.add(new ProcessExportDTO(
                    (Integer) row[0],        // id
                    (String) row[1],         // title
                    (Date) row[2],           // creationDate
                    (Integer) row[3],        // sortHelperImages
                    (Integer) row[4],        // sortHelperDocstructs
                    (Integer) row[5],        // sortHelperMetadata
                    (String) row[6],         // projectTitle
                    (String) row[7]          // status
            ));
        }
        return result;
    }

    private BeanQuery createExportQuery(
            String filter,
            boolean includeClosed,
            boolean includeInactiveProjects,
            int sessionClientId,
            boolean allSelected,
            Collection<Integer> selectedProcessIds,
            Collection<Integer> excludedProcessIds) {

        BeanQuery query = new BeanQuery(Process.class);

        if (StringUtils.isNotBlank(filter)) {
            query.restrictWithUserFilterString(filter);
        }
        if (!includeClosed) {
            query.restrictToNotCompletedProcesses();
        }
        if (allSelected) {
            if (Objects.nonNull(excludedProcessIds) && !excludedProcessIds.isEmpty()) {
                query.addNotInCollectionRestriction("id", excludedProcessIds);
            }
        } else {
            query.addInCollectionRestriction("id", selectedProcessIds);
        }

        query.restrictToClient(sessionClientId);

        Collection<Integer> projectIDs = ServiceManager.getUserService().getCurrentUser().getProjects().stream()
                .filter(project -> includeInactiveProjects || project.isActive()).map(project -> project.getId())
                .collect(Collectors.toList());
        query.restrictToProjects(projectIDs);
        query.applyFulltextRestriction(FIELD_ID);
        query.addInnerJoin("project proj");
        query.defineSorting("id", SortOrder.ASCENDING);

        return query;
    }
}
