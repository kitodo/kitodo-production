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

package org.kitodo;

import static com.xebialabs.restito.builder.stub.StubHttp.whenHttp;
import static com.xebialabs.restito.semantics.Condition.get;
import static com.xebialabs.restito.semantics.Condition.parameter;

import com.xebialabs.restito.semantics.Action;
import com.xebialabs.restito.server.StubServer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Date;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.awaitility.Awaitility;
import org.awaitility.Durations;
import org.h2.tools.Server;
import org.hibernate.Session;
import org.hibernate.Transaction;
import org.hibernate.cfg.Configuration;
import org.kitodo.api.externaldatamanagement.ImportConfigurationType;
import org.kitodo.api.externaldatamanagement.SearchInterfaceType;
import org.kitodo.api.schemaconverter.FileFormat;
import org.kitodo.api.schemaconverter.MetadataFormat;
import org.kitodo.api.validation.longtermpreservation.LtpValidationConditionOperation;
import org.kitodo.api.validation.longtermpreservation.LtpValidationConditionSeverity;
import org.kitodo.data.database.beans.Authority;
import org.kitodo.data.database.beans.Batch;
import org.kitodo.data.database.beans.Client;
import org.kitodo.data.database.beans.DataEditorSetting;
import org.kitodo.data.database.beans.Docket;
import org.kitodo.data.database.beans.Filter;
import org.kitodo.data.database.beans.Folder;
import org.kitodo.data.database.beans.ImportConfiguration;
import org.kitodo.data.database.beans.LdapGroup;
import org.kitodo.data.database.beans.LdapServer;
import org.kitodo.data.database.beans.ListColumn;
import org.kitodo.data.database.beans.LtpValidationCondition;
import org.kitodo.data.database.beans.LtpValidationConfiguration;
import org.kitodo.data.database.beans.MappingFile;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Project;
import org.kitodo.data.database.beans.Property;
import org.kitodo.data.database.beans.Role;
import org.kitodo.data.database.beans.Ruleset;
import org.kitodo.data.database.beans.SearchField;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.beans.Template;
import org.kitodo.data.database.beans.UrlParameter;
import org.kitodo.data.database.beans.User;
import org.kitodo.data.database.beans.Workflow;
import org.kitodo.data.database.enums.LinkingMode;
import org.kitodo.data.database.enums.PasswordEncryption;
import org.kitodo.data.database.enums.PropertyType;
import org.kitodo.data.database.enums.TaskEditType;
import org.kitodo.data.database.enums.TaskStatus;
import org.kitodo.data.database.enums.WorkflowStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.kitodo.data.database.persistence.DerivedDataRegistry;
import org.kitodo.data.database.persistence.HibernateUtil;
import org.kitodo.exceptions.WorkflowException;
import org.kitodo.production.enums.ObjectType;
import org.kitodo.production.enums.ProcessState;
import org.kitodo.production.process.ProcessGenerator;
import org.kitodo.production.security.password.KitodoDelegatingPasswordEncoder;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.production.services.workflow.WorkflowControllerService;
import org.kitodo.production.workflow.model.Converter;
import org.kitodo.test.utils.ProcessTestUtils;
import org.kitodo.test.utils.TestConstants;

/**
 * Insert data to test database.
 */
public class MockDatabase {

    private static final String GLOBAL_ASSIGNABLE = "_globalAssignable";
    private static final String CLIENT_ASSIGNABLE = "_clientAssignable";
    private static final String CHOICE = "choice";
    private static final String FIRST_VALUE = "first value";
    private static final Logger logger = LogManager.getLogger(MockDatabase.class);
    private static Server tcpServer;
    private static HashMap<String, Integer> removableObjectIDs;
    private static final int CUSTOM_CONFIGURATION_ID = 4;
    public static final String MEDIA_REFERENCES_TEST_PROCESS_TITLE = "Media";
    public static final String METADATA_LOCK_TEST_PROCESS_TITLE = "Metadata lock";
    public static final String MEDIA_RENAMING_TEST_PROCESS_TITLE = "Rename media";
    public static final String DRAG_N_DROP_TEST_PROCESS_TITLE = "Drag'n'drop";
    public static final String CREATE_STRUCTURE_AND_DRAG_N_DROP_TEST_PROCESS_TITLE = "Create Structure and Drag'n'drop";
    public static final String CREATE_STRUCTURE_PROCESS_TITLE = "Create_Structure_Element";
    public static final String HIERARCHY_PARENT = "HierarchyParent";
    public static final String HIERARCHY_CHILD_TO_KEEP = "HierarchyChildToKeep";
    public static final String HIERARCHY_CHILD_TO_REMOVE = "HierarchyChildToRemove";
    public static final String HIERARCHY_CHILD_TO_ADD = "HierarchyChildToAdd";
    public static final String DEFAULT_USER_PASSWORD = "test";
    public static final int PORT = 8888;

    /**
     * Makes the in-memory H2 database of the tests reachable via TCP, for the
     * Tomcat application of the selenium tests. Does nothing if the tests use
     * a database server, such as MySQL or MariaDB, which the application
     * reaches anyway.
     *
     * @throws SQLException
     *             if the TCP server cannot be started
     */
    public static void startDatabaseServer() throws SQLException {
        if (isH2()) {
            tcpServer = Server.createTcpServer().start();
        }
    }

    /**
     * Stops the TCP server of the H2 database, if it was started.
     */
    public static void stopDatabaseServer() {
        if (Objects.nonNull(tcpServer) && tcpServer.isRunning(true)) {
            tcpServer.shutdown();
        }
    }

    /**
     * Returns whether the tests use the in-memory H2 database, rather than a
     * database server such as MySQL or MariaDB.
     *
     * @return whether the database is H2
     */
    private static boolean isH2() {
        String url = new Configuration().configure().getProperty("hibernate.connection.url");
        return Objects.nonNull(url) && url.startsWith("jdbc:h2:");
    }

    /**
     * Derives all derived data, such as the search data of the processes, for
     * the data inserted so far. Data that was derived when it was saved is
     * derived again, as files like meta.xml may have been copied afterwards.
     *
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static void deriveAllData() throws DAOException {
        for (DerivedDAO<?> dao : DerivedDataRegistry.getAll()) {
            dao.markAllOutdated();
            deriveAll(dao, true);
            deriveAll(dao, false);
        }
    }

    private static void deriveAll(DerivedDAO<?> dao, boolean outdated) throws DAOException {
        int afterId = 0;
        while (true) {
            List<Integer> ids = outdated ? dao.getIdsOfOutdatedRows(afterId, 500) : dao.getIdsWithoutRow(afterId, 500);
            if (ids.isEmpty()) {
                return;
            }
            dao.derive(ids);
            afterId = ids.get(ids.size() - 1);
        }
    }

    public static void setUpAwaitility() {
        Awaitility.setDefaultPollInterval(10, TimeUnit.MILLISECONDS);
        Awaitility.setDefaultPollDelay(Duration.ZERO);
        Awaitility.setDefaultTimeout(Durations.ONE_MINUTE);
    }

    public static void insertProcessesFull() throws Exception {
        insertRolesFull();
        insertDockets();
        insertRulesets();
        insertProjects();
        insertLtpValidationConfigurations();
        insertFolders();
        insertTemplates();
        insertProcesses();
        insertBatches();
        insertProcessProperties();
        insertWorkpieceProperties();
        insertTemplateProperties();
        insertUserFilters();
        insertTasks();
        insertWorkflows();
        insertRemovableObjects();
    }

    public static void insertProcessesForWorkflowFull() throws Exception {
        insertRolesFull();
        insertDockets();
        insertRulesets();
        insertProjects();
        insertLtpValidationConfigurations();
        insertFolders();
        insertTemplates();
        insertProcesses();
        insertBatches();
        insertProcessPropertiesForWorkflow();
        insertWorkpieceProperties();
        insertTemplateProperties();
        insertUserFilters();
        insertTasks();
        insertDataForParallelTasks();
        insertDataForScriptParallelTasks();
        insertDataEditorSettings();
    }

    public static void insertRolesFull() throws DAOException {
        insertAuthorities();
        insertClients();
        insertLdapGroups();
        insertRoles();
        insertUsers();
    }

    public static void insertForAuthenticationTesting() throws Exception {
        insertAuthorities();
        insertLdapGroups();
        insertClients();
        insertRoles();
        insertUsers();
        insertProjects();
    }

    /**
     * Insert a role of the second client with client specific authorities to view roles, clients and import
     * configurations, and a user who is assigned to the second client only and holds this role. This allows testing
     * access checks for users without global authorities.
     *
     * @throws DAOException when inserting the role or the user fails
     */
    public static void insertClientSpecificAdministrator() throws DAOException {
        Client secondClient = ServiceManager.getClientService().getById(2);

        Role clientSpecificRole = new Role();
        clientSpecificRole.setTitle("Client specific administration for second client");
        clientSpecificRole.setClient(secondClient);
        List<Authority> clientSpecificAuthorities = new ArrayList<>();
        clientSpecificAuthorities.add(ServiceManager.getAuthorityService().getByTitle("viewRole" + CLIENT_ASSIGNABLE));
        clientSpecificAuthorities.add(ServiceManager.getAuthorityService().getByTitle("viewClient" + CLIENT_ASSIGNABLE));
        clientSpecificAuthorities.add(ServiceManager.getAuthorityService()
                .getByTitle("viewImportConfiguration" + CLIENT_ASSIGNABLE));
        clientSpecificRole.setAuthorities(clientSpecificAuthorities);
        ServiceManager.getRoleService().save(clientSpecificRole);

        User clientSpecificAdministrator = new User();
        clientSpecificAdministrator.setName("Client");
        clientSpecificAdministrator.setSurname("Administrator");
        clientSpecificAdministrator.setLogin("clientadmin");
        clientSpecificAdministrator.setPassword(new KitodoDelegatingPasswordEncoder().encode(DEFAULT_USER_PASSWORD));
        clientSpecificAdministrator.getClients().add(secondClient);
        clientSpecificAdministrator.getRoles().add(clientSpecificRole);
        ServiceManager.getUserService().save(clientSpecificAdministrator);
    }

    /**
     * Prepare database for tests.
     * @throws Exception when preparation fails
     */
    public static void insertForDataEditorTesting() throws Exception {
        insertRolesFull();
        insertDockets();
        insertRulesets();
        insertProjects();
        insertTemplates();
        insertDataEditorSettings();
    }

    public static void insertAuthorities() throws DAOException {
        List<Authority> authorities = new ArrayList<>();

        // Client
        authorities.add(new Authority("viewAllClients" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("viewClient" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("editClient" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("deleteClient" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("addClient" + GLOBAL_ASSIGNABLE));

        authorities.add(new Authority("viewClient" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editClient" + CLIENT_ASSIGNABLE));

        // System page
        authorities.add(new Authority("viewIndex" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("editIndex" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("viewTaskManager" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("viewTerms" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("viewMigration" + GLOBAL_ASSIGNABLE));

        // Role
        authorities.add(new Authority("viewAllRoles" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("viewRole" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("addRole" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("editRole" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("deleteRole" + GLOBAL_ASSIGNABLE));

        authorities.add(new Authority("viewRole" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllRoles" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editRole" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteRole" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addRole" + CLIENT_ASSIGNABLE));

        // User
        authorities.add(new Authority("viewAllUsers" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("viewUser" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("addUser" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("editUser" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("deleteUser" + GLOBAL_ASSIGNABLE));

        authorities.add(new Authority("viewUser" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllUsers" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editUser" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteUser" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addUser" + CLIENT_ASSIGNABLE));

        // LDAP Group
        authorities.add(new Authority("viewAllLdapGroups" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("viewLdapGroup" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("addLdapGroup" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("editLdapGroup" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("deleteLdapGroup" + GLOBAL_ASSIGNABLE));

        // Project
        authorities.add(new Authority("viewProject" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllProjects" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editProject" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteProject" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addProject" + CLIENT_ASSIGNABLE));

        // Template
        authorities.add(new Authority("viewTemplate" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllTemplates" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editTemplate" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteTemplate" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addTemplate" + CLIENT_ASSIGNABLE));

        // Workflow
        authorities.add(new Authority("viewWorkflow" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllWorkflows" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editWorkflow" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteWorkflow" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addWorkflow" + CLIENT_ASSIGNABLE));

        // Docket
        authorities.add(new Authority("viewDocket" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllDockets" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editDocket" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteDocket" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addDocket" + CLIENT_ASSIGNABLE));

        // Ruleset
        authorities.add(new Authority("viewRuleset" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllRulesets" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editRuleset" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteRuleset" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addRuleset" + CLIENT_ASSIGNABLE));

        // ImportConfigurations
        authorities.add(new Authority("addImportConfiguration" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editImportConfiguration" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewImportConfiguration" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllImportConfigurations" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteImportConfiguration" + CLIENT_ASSIGNABLE));

        // LTP validation configurations
        authorities.add(new Authority("addLtpValidationConfiguration" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editLtpValidationConfiguration" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewLtpValidationConfiguration" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllLtpValidationConfigurations" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteLtpValidationConfiguration" + CLIENT_ASSIGNABLE));

        // MappingFiles
        authorities.add(new Authority("addMappingFile" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editMappingFile" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewMappingFile" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllMappingFiles" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteMappingFile" + CLIENT_ASSIGNABLE));

        // Process
        authorities.add(new Authority("viewProcess" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllProcesses" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editProcess" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteProcess" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addProcess" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("exportProcess" + CLIENT_ASSIGNABLE));

        authorities.add(new Authority("editProcessMetaData" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editProcessStructureData" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editProcessPagination" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editProcessImages" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewProcessMetaData" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewProcessStructureData" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewProcessPagination" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewProcessImages" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("reimportMetadata" + CLIENT_ASSIGNABLE));

        // Batch
        authorities.add(new Authority("viewBatch" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllBatches" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editBatch" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteBatch" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addBatch" + CLIENT_ASSIGNABLE));

        // Task
        authorities.add(new Authority("viewTask" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("viewAllTasks" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("editTask" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("deleteTask" + CLIENT_ASSIGNABLE));
        authorities.add(new Authority("addTask" + CLIENT_ASSIGNABLE));

        // Database statistics
        authorities.add(new Authority("viewDatabaseStatistic" + GLOBAL_ASSIGNABLE));

        // Rename media files
        authorities.add(new Authority("renameMedia" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("renameMedia" + CLIENT_ASSIGNABLE));

        // Delete media files
        authorities.add(new Authority("deleteMedia" + GLOBAL_ASSIGNABLE));
        authorities.add(new Authority("deleteMedia" + CLIENT_ASSIGNABLE));

        // Assign import configurations to clients
        authorities.add(new Authority("assignImportConfigurationToClient" + GLOBAL_ASSIGNABLE));

        // Use mass import
        authorities.add(new Authority("useMassImport" + CLIENT_ASSIGNABLE));

        for (Authority authority : authorities) {
            ServiceManager.getAuthorityService().save(authority);
        }
    }

    private static void insertListColumns() throws DAOException {
        List<ListColumn> listColumns = new ArrayList<>();

        listColumns.add(new ListColumn("project.title"));
        listColumns.add(new ListColumn("project.metsRightsOwner"));
        listColumns.add(new ListColumn("project.active"));

        listColumns.add(new ListColumn("template.title"));
        listColumns.add(new ListColumn("template.ruleset"));

        listColumns.add(new ListColumn("workflow.title"));
        listColumns.add(new ListColumn("workflow.filename"));
        listColumns.add(new ListColumn("workflow.status"));

        listColumns.add(new ListColumn("docket.title"));
        listColumns.add(new ListColumn("docket.filename"));

        listColumns.add(new ListColumn("ruleset.title"));
        listColumns.add(new ListColumn("ruleset.filename"));
        listColumns.add(new ListColumn("ruleset.sorting"));

        listColumns.add(new ListColumn("task.title"));
        listColumns.add(new ListColumn("task.process"));
        listColumns.add(new ListColumn("task.project"));
        listColumns.add(new ListColumn("task.state"));

        listColumns.add(new ListColumn("process.title"));
        listColumns.add(new ListColumn("process.state"));
        listColumns.add(new ListColumn("process.project"));
        listColumns.add(new ListColumn("process.duration"));
        listColumns.add(new ListColumn("process.lastEditingUser"));

        listColumns.add(new ListColumn("user.username"));
        listColumns.add(new ListColumn("user.location"));
        listColumns.add(new ListColumn("user.roles"));
        listColumns.add(new ListColumn("user.clients"));
        listColumns.add(new ListColumn("user.projects"));
        listColumns.add(new ListColumn("user.active"));

        listColumns.add(new ListColumn("role.role"));
        listColumns.add(new ListColumn("role.client"));

        listColumns.add(new ListColumn("client.client"));

        listColumns.add(new ListColumn("ldapgroup.ldapgroup"));
        listColumns.add(new ListColumn("ldapgroup.home_directory"));
        listColumns.add(new ListColumn("ldapgroup.gidNumber"));

        for (ListColumn listColumn : listColumns) {
            ServiceManager.getListColumnService().save(listColumn);
        }
    }

    private static void insertBatches() throws DAOException {
        Batch firstBatch = new Batch();
        firstBatch.setTitle("First batch");
        firstBatch.getProcesses().add(ServiceManager.getProcessService().getById(1));
        ServiceManager.getBatchService().save(firstBatch);

        Batch secondBatch = new Batch();
        secondBatch.setTitle("Second batch");
        ServiceManager.getBatchService().save(secondBatch);

        Batch thirdBatch = new Batch();
        thirdBatch.setTitle("Third batch");
        thirdBatch.getProcesses().add(ServiceManager.getProcessService().getById(1));
        thirdBatch.getProcesses().add(ServiceManager.getProcessService().getById(2));
        ServiceManager.getBatchService().save(thirdBatch);

        Batch fourthBatch = new Batch();
        ServiceManager.getBatchService().save(fourthBatch);
    }

    private static void insertDataEditorSettings() throws DAOException {
        DataEditorSetting firstSetting = new DataEditorSetting();
        firstSetting.setUserId(1);
        firstSetting.setTaskId(1);
        firstSetting.setStructureWidth(0.2f);
        firstSetting.setMetadataWidth(0.4f);
        firstSetting.setGalleryWidth(0.4f);
        ServiceManager.getDataEditorSettingService().save(firstSetting);

        DataEditorSetting secondSetting = new DataEditorSetting();
        secondSetting.setUserId(1);
        secondSetting.setTaskId(2);
        secondSetting.setStructureWidth(0f);
        secondSetting.setMetadataWidth(0.5f);
        secondSetting.setGalleryWidth(0.5f);
        ServiceManager.getDataEditorSettingService().save(secondSetting);

        DataEditorSetting thirdSetting = new DataEditorSetting();
        thirdSetting.setUserId(1);
        thirdSetting.setTaskId(4);
        thirdSetting.setStructureWidth(1f);
        thirdSetting.setMetadataWidth(0f);
        thirdSetting.setGalleryWidth(0f);
        ServiceManager.getDataEditorSettingService().save(thirdSetting);
    }

    public static void insertDockets() throws DAOException {
        Client client = ServiceManager.getClientService().getById(1);

        Docket firstDocket = new Docket();
        firstDocket.setTitle("default");
        firstDocket.setFile("docket.xsl");
        firstDocket.setClient(client);
        ServiceManager.getDocketService().save(firstDocket);

        Docket secondDocket = new Docket();
        secondDocket.setTitle("second");
        secondDocket.setFile("MetsModsGoobi_to_MetsKitodo.xsl");
        secondDocket.setClient(client);
        ServiceManager.getDocketService().save(secondDocket);

        Docket thirdDocket = new Docket();
        thirdDocket.setTitle("third");
        thirdDocket.setFile("third_docket.xsl");
        thirdDocket.setClient(ServiceManager.getClientService().getById(2));
        ServiceManager.getDocketService().save(thirdDocket);

        Docket fourthDocket = new Docket();
        fourthDocket.setTitle("tester");
        fourthDocket.setFile("docket.xsl");
        fourthDocket.setClient(client);
        ServiceManager.getDocketService().save(fourthDocket);
    }

    private static void insertLdapServers() throws DAOException {
        LdapServer ldapServer = new LdapServer();
        ldapServer.setTitle("FirstLdapServer");
        ldapServer.setManagerLogin("LdapManager");
        ldapServer.setManagerPassword("LdapManagerPasswort");
        ldapServer.setUrl("LdapUrl");
        ldapServer.setPasswordEncryption(PasswordEncryption.SSHA);
        ldapServer.setUseSsl(false);

        ServiceManager.getLdapServerService().save(ldapServer);
    }

    public static void insertLdapGroups() throws DAOException {

        insertLdapServers();

        LdapGroup firstLdapGroup = new LdapGroup();
        firstLdapGroup.setTitle("LG");
        firstLdapGroup.setHomeDirectory("..//test_directory/");
        firstLdapGroup.setDescription("Test LDAP group");
        firstLdapGroup.setDisplayName("Name");
        firstLdapGroup.setLdapServer(ServiceManager.getLdapServerService().getById(1));

        ServiceManager.getLdapGroupService().save(firstLdapGroup);
    }

    private static void insertProcesses() throws DAOException {
        Project projectOne = ServiceManager.getProjectService().getById(1);
        Template template = ServiceManager.getTemplateService().getById(1);

        Process firstProcess = new Process();
        firstProcess.setTitle("First process");
        LocalDate localDate = LocalDate.of(2017, 1, 20);
        firstProcess.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstProcess.setSortHelperImages(30);
        firstProcess.setInChoiceListShown(true);
        firstProcess.setDocket(ServiceManager.getDocketService().getById(1));
        firstProcess.setProject(projectOne);
        firstProcess.setRuleset(ServiceManager.getRulesetService().getById(1));
        firstProcess.setTemplate(template);
        ServiceManager.getProcessService().save(firstProcess);

        Process secondProcess = new Process();
        secondProcess.setTitle("Second process");
        localDate = LocalDate.of(2017, 2, 10);
        secondProcess.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondProcess.setDocket(ServiceManager.getDocketService().getById(1));
        secondProcess.setProject(projectOne);
        secondProcess.setRuleset(ServiceManager.getRulesetService().getById(1));
        secondProcess.setTemplate(template);
        ServiceManager.getProcessService().save(secondProcess);

        Project projectTwo = ServiceManager.getProjectService().getById(2);
        Process thirdProcess = new Process();
        thirdProcess.setTitle("DBConnectionTest");
        thirdProcess.setSortHelperStatus(ProcessState.COMPLETED.getValue());
        thirdProcess.setProject(projectTwo);
        ServiceManager.getProcessService().save(thirdProcess);
    }

    /**
     * The folders up to and including number 9 in the metadata folder are
     * already in use, so here we insert placeholder processes so that the
     * newspaper’s overall process gets the number 10.
     * @param startId ID of first placeholder process to add
     * @param endId ID of last placeholder process to add
     */
    public static void insertPlaceholderProcesses(int startId, int endId) throws DAOException {
        for (int processNumber = startId; processNumber <= endId; processNumber++) {
            Process nthProcess = new Process();
            nthProcess.setTitle("Placeholder process number ".concat(Integer.toString(processNumber)));
            ServiceManager.getProcessService().save(nthProcess);
        }
    }

    /**
     * Insert process of type 'MultiVolumeWork' used to test creation of subordinate process of type 'Volume'.
     * @throws DAOException when retrieving project or ruleset from database fails
     * @throws DAOException when saving new process object fails
     */
    public static int insertMultiVolumeWork() throws DAOException {
        Process multiVolumeWork = new Process();
        multiVolumeWork.setBaseType("MultiVolumeWork");
        multiVolumeWork.setTitle("Multi volume work test process");
        Project project = ServiceManager.getProjectService().getById(1);
        multiVolumeWork.setProject(project);
        multiVolumeWork.setTemplate(project.getTemplates().getFirst());
        multiVolumeWork.setRuleset(ServiceManager.getRulesetService().getById(1));
        ServiceManager.getProcessService().save(multiVolumeWork);
        return multiVolumeWork.getId();
    }

    /**
     * Create template process of type 'Volume' and corresponding template process import configuration.
     * @throws DAOException when loading required objects from database fails
     * @throws DAOException when saving process or import configuration fails
     */
    public static void addDefaultChildProcessImportConfigurationToFirstProject() throws DAOException {

        // create template process
        Project firstProject = ServiceManager.getProjectService().getById(1);
        Process templateProcess = new Process();
        templateProcess.setBaseType("Volume");
        templateProcess.setTitle("Test volume");
        templateProcess.setProject(firstProject);
        templateProcess.setTemplate(firstProject.getTemplates().getFirst());
        templateProcess.setRuleset(ServiceManager.getRulesetService().getById(1));
        templateProcess.setInChoiceListShown(true);
        ServiceManager.getProcessService().save(templateProcess);

        // create import configuration for template process
        Process newProcess = ServiceManager.getProcessService().getById(12);
        ImportConfiguration templateProcessConfiguration = new ImportConfiguration();
        templateProcessConfiguration.setConfigurationType(ImportConfigurationType.PROCESS_TEMPLATE.name());
        templateProcessConfiguration.setDefaultTemplateProcess(newProcess);
        ServiceManager.getImportConfigurationService().save(templateProcessConfiguration);
        int numberOfConfigs = Math.toIntExact(ServiceManager.getImportConfigurationService().count());
        ImportConfiguration savedConfig = ServiceManager.getImportConfigurationService().getById(numberOfConfigs);
        firstProject.setDefaultChildProcessImportConfiguration(savedConfig);
        ServiceManager.getProjectService().save(firstProject);
        ServiceManager.getImportService().setUsingTemplates(true);
    }

    public static Map<String, Integer> insertProcessesForHierarchyTests() throws DAOException {
        Map<String, Integer> testProcesses = new HashMap<>();
        Process parentProcess = new Process();
        parentProcess.setProject(ServiceManager.getProjectService().getById(1));
        parentProcess.setRuleset(ServiceManager.getRulesetService().getById(1));
        parentProcess.setTitle(HIERARCHY_PARENT);
        ServiceManager.getProcessService().save(parentProcess);
        ProcessTestUtils.logTestProcessInfo(parentProcess);
        testProcesses.put(parentProcess.getTitle(), parentProcess.getId());

        Process childProcessToRemove = new Process();
        childProcessToRemove.setTitle(HIERARCHY_CHILD_TO_KEEP);
        parentProcess.getChildren().add(childProcessToRemove);
        childProcessToRemove.setParent(parentProcess);
        childProcessToRemove.setProject(ServiceManager.getProjectService().getById(1));
        childProcessToRemove.setRuleset(ServiceManager.getRulesetService().getById(1));
        ServiceManager.getProcessService().save(childProcessToRemove);
        ProcessTestUtils.logTestProcessInfo(childProcessToRemove);
        testProcesses.put(childProcessToRemove.getTitle(), childProcessToRemove.getId());

        Process sixthProcess = new Process();
        sixthProcess.setTitle(HIERARCHY_CHILD_TO_REMOVE);
        parentProcess.getChildren().add(sixthProcess);
        sixthProcess.setRuleset(ServiceManager.getRulesetService().getById(1));
        sixthProcess.setProject(ServiceManager.getProjectService().getById(1));
        sixthProcess.setParent(parentProcess);
        ServiceManager.getProcessService().save(sixthProcess);
        ProcessTestUtils.logTestProcessInfo(sixthProcess);
        testProcesses.put(sixthProcess.getTitle(), sixthProcess.getId());

        Process seventhProcess = new Process();
        seventhProcess.setTitle(HIERARCHY_CHILD_TO_ADD);
        ServiceManager.getProcessService().save(seventhProcess);
        ProcessTestUtils.logTestProcessInfo(seventhProcess);
        testProcesses.put(seventhProcess.getTitle(), seventhProcess.getId());
        return testProcesses;
    }

    private static ImportConfiguration insertEadImportConfiguration() throws DAOException {
        // EAD mapping files (for "file" and "collection" level)
        MappingFile eadMappingFile = new MappingFile();
        eadMappingFile.setInputMetadataFormat(MetadataFormat.EAD.name());
        eadMappingFile.setOutputMetadataFormat(MetadataFormat.KITODO.name());
        eadMappingFile.setFile("ead2kitodo.xsl");
        eadMappingFile.setTitle("EAD to Kitodo");
        ServiceManager.getMappingFileService().save(eadMappingFile);

        MappingFile eadParentMappingFile = new MappingFile();
        eadParentMappingFile.setInputMetadataFormat(MetadataFormat.EAD.name());
        eadParentMappingFile.setOutputMetadataFormat(MetadataFormat.KITODO.name());
        eadParentMappingFile.setFile("eadParent2kitodo.xsl");
        eadParentMappingFile.setTitle("EAD Parent to Kitodo");
        ServiceManager.getMappingFileService().save(eadParentMappingFile);

        // EAD upload import configuration
        ImportConfiguration eadUploadConfiguration = new ImportConfiguration();
        eadUploadConfiguration.setTitle("EAD upload configuration");
        eadUploadConfiguration.setConfigurationType(ImportConfigurationType.FILE_UPLOAD.name());
        eadUploadConfiguration.setMetadataFormat(MetadataFormat.EAD.name());
        eadUploadConfiguration.setReturnFormat(FileFormat.XML.name());
        eadUploadConfiguration.setMappingFiles(Collections.singletonList(eadMappingFile));
        eadUploadConfiguration.setParentMappingFile(eadParentMappingFile);
        ServiceManager.getImportConfigurationService().save(eadUploadConfiguration);
        return eadUploadConfiguration;
    }

    private static Template insertEadTemplate(Ruleset eadRuleset, Project eadImportProject, Client client)
            throws DAOException {
        Task firstTask = new Task();
        firstTask.setTitle("Open");
        firstTask.setOrdering(1);
        firstTask.setRepeatOnCorrection(true);
        firstTask.setEditType(TaskEditType.MANUAL_SINGLE);
        firstTask.setProcessingStatus(TaskStatus.OPEN);

        Task secondTask = new Task();
        secondTask.setTitle("Locked");
        secondTask.setOrdering(2);
        secondTask.setRepeatOnCorrection(true);
        secondTask.setEditType(TaskEditType.MANUAL_SINGLE);
        secondTask.setTypeImagesWrite(true);
        secondTask.setProcessingStatus(TaskStatus.LOCKED);

        List<Task> tasks = Arrays.asList(firstTask, secondTask);

        // EAD template
        Template eadTemplate = new Template();
        eadTemplate.setTitle("EAD template");
        eadTemplate.setRuleset(eadRuleset);
        eadTemplate.getProjects().add(eadImportProject);
        eadTemplate.setClient(client);
        ServiceManager.getTemplateService().save(eadTemplate);
        eadTemplate.setTasks(tasks);
        Role role = ServiceManager.getRoleService().getById(1);
        for (Task task : eadTemplate.getTasks()) {
            task.setTemplate(eadTemplate);
            task.getRoles().add(role);
            role.getTasks().add(task);
            ServiceManager.getTaskService().save(task);
        }
        return eadTemplate;
    }

    public static Project insertProjectForEadImport(User user, Client client) throws DAOException {

        // EAD ruleset
        Ruleset eadRuleset = new Ruleset();
        eadRuleset.setTitle("EAD ruleset");
        eadRuleset.setFile("ruleset_ead.xml");
        eadRuleset.setClient(client);
        ServiceManager.getRulesetService().save(eadRuleset);

        ImportConfiguration eadUploadConfiguration = insertEadImportConfiguration();

        // EAD project
        Project eadImportProject = new Project();
        eadImportProject.setTitle("EAD test project");
        eadImportProject.getUsers().add(user);
        eadImportProject.setClient(client);
        eadImportProject.setDefaultImportConfiguration(eadUploadConfiguration);
        ServiceManager.getProjectService().save(eadImportProject);

        Template eadTemplate = insertEadTemplate(eadRuleset, eadImportProject, client);

        eadImportProject.getTemplates().add(eadTemplate);
        ServiceManager.getProjectService().save(eadImportProject);
        return eadImportProject;
    }

    /**
     * Insert ruleset.
     * @param rulesetTitle ruleset title
     * @param rulesetFilename ruleset filename
     * @param clientId client id
     * @return id of ruleset
     * @throws DAOException when retrieving client by ID fails
     * @throws DAOException when saving ruleset failed
     */
    public static int insertRuleset(String rulesetTitle, String rulesetFilename, int clientId) throws DAOException,
            DAOException {
        Ruleset ruleset = new Ruleset();
        ruleset.setTitle(rulesetTitle);
        ruleset.setFile(rulesetFilename);
        ruleset.setOrderMetadataByRuleset(false);
        ruleset.setClient(ServiceManager.getClientService().getById(clientId));
        ServiceManager.getRulesetService().save(ruleset);
        return ruleset.getId();
    }

    public static void insertTemplates() throws DAOException {
        Project project = ServiceManager.getProjectService().getById(1);

        Template firstTemplate = new Template();
        firstTemplate.setTitle("First template");
        LocalDate localDate = LocalDate.of(2016, 10, 20);
        firstTemplate.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstTemplate.setClient(project.getClient());
        firstTemplate.setDocket(ServiceManager.getDocketService().getById(2));
        firstTemplate.getProjects().add(project);
        firstTemplate.setRuleset(ServiceManager.getRulesetService().getById(1));
        ServiceManager.getTemplateService().save(firstTemplate);

        Project thirdProject = ServiceManager.getProjectService().getById(3);
        Template secondTemplate = new Template();
        secondTemplate.setTitle("Second template");
        localDate = LocalDate.of(2017, 2, 10);
        secondTemplate.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondTemplate.setDocket(ServiceManager.getDocketService().getById(1));
        secondTemplate.setClient(thirdProject.getClient());
        secondTemplate.getProjects().add(thirdProject);
        thirdProject.getTemplates().add(secondTemplate);
        secondTemplate.setRuleset(ServiceManager.getRulesetService().getById(2));
        ServiceManager.getTemplateService().save(secondTemplate);

        thirdProject = ServiceManager.getProjectService().getById(3);
        Template thirdTemplate = new Template();
        thirdTemplate.setTitle("Third template");
        localDate = LocalDate.of(2018, 2, 10);
        thirdTemplate.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        thirdTemplate.setClient(thirdProject.getClient());
        thirdTemplate.setDocket(ServiceManager.getDocketService().getById(1));
        thirdTemplate.getProjects().add(thirdProject);
        thirdProject.getTemplates().add(thirdTemplate);
        thirdTemplate.setRuleset(ServiceManager.getRulesetService().getById(1));
        ServiceManager.getTemplateService().save(thirdTemplate);

        Template fourthTemplate = new Template();
        fourthTemplate.setTitle("Fourth template");
        localDate = LocalDate.of(2016, 10, 20);
        fourthTemplate.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        fourthTemplate.setClient(project.getClient());
        fourthTemplate.setDocket(ServiceManager.getDocketService().getById(2));
        fourthTemplate.getProjects().add(project);
        fourthTemplate.getProjects().add(thirdProject);
        fourthTemplate.setRuleset(ServiceManager.getRulesetService().getById(2));
        ServiceManager.getTemplateService().save(fourthTemplate);
    }

    private static void insertProcessProperties() throws DAOException {
        Process firstProcess = ServiceManager.getProcessService().getById(1);

        Property firstProcessProperty = new Property();
        firstProcessProperty.setTitle("Process Property");
        firstProcessProperty.setValue(FIRST_VALUE);
        firstProcessProperty.setObligatory(true);
        firstProcessProperty.setDataType(PropertyType.STRING);
        firstProcessProperty.setChoice(CHOICE);
        LocalDate localDate = LocalDate.of(2017, 1, 14);
        firstProcessProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstProcessProperty.getProcesses().add(firstProcess);
        ServiceManager.getPropertyService().save(firstProcessProperty);

        Property secondProcessProperty = new Property();
        secondProcessProperty.setTitle("Korrektur notwendig");
        secondProcessProperty.setValue("second value");
        secondProcessProperty.setObligatory(false);
        secondProcessProperty.setDataType(PropertyType.MESSAGE_ERROR);
        secondProcessProperty.setChoice("chosen");
        localDate = LocalDate.of(2017, 1, 15);
        secondProcessProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondProcessProperty.getProcesses().add(firstProcess);
        ServiceManager.getPropertyService().save(secondProcessProperty);

        Property thirdProcessProperty = new Property();
        thirdProcessProperty.setTitle("Korrektur notwendig");
        thirdProcessProperty.setValue("fix it");
        thirdProcessProperty.setObligatory(false);
        thirdProcessProperty.setDataType(PropertyType.MESSAGE_ERROR);
        thirdProcessProperty.setChoice("chosen");
        localDate = LocalDate.of(2017, 7, 15);
        thirdProcessProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        thirdProcessProperty.getProcesses().add(firstProcess);
        ServiceManager.getPropertyService().save(thirdProcessProperty);

        Process secondProcess = ServiceManager.getProcessService().getById(2);
        Property fourthProcessProperty = new Property();
        fourthProcessProperty.setTitle("Korrektur notwendig");
        fourthProcessProperty.setValue("improved ids");
        fourthProcessProperty.setObligatory(false);
        fourthProcessProperty.setDataType(PropertyType.MESSAGE_ERROR);
        fourthProcessProperty.setChoice("chosen");
        localDate = LocalDate.of(2017, 7, 15);
        fourthProcessProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        fourthProcessProperty.getProcesses().add(secondProcess);
        ServiceManager.getPropertyService().save(fourthProcessProperty);

        firstProcess.getProperties().add(firstProcessProperty);
        firstProcess.getProperties().add(secondProcessProperty);
        firstProcess.getProperties().add(thirdProcessProperty);
        ServiceManager.getProcessService().save(firstProcess);

        secondProcess.getProperties().add(fourthProcessProperty);
        ServiceManager.getProcessService().save(secondProcess);

    }

    private static void insertProcessPropertiesForWorkflow() throws DAOException {
        Process firstProcess = ServiceManager.getProcessService().getById(1);

        Property firstProcessProperty = new Property();
        firstProcessProperty.setTitle("Process Property");
        firstProcessProperty.setValue(FIRST_VALUE);
        firstProcessProperty.setObligatory(true);
        firstProcessProperty.setDataType(PropertyType.STRING);
        firstProcessProperty.setChoice(CHOICE);
        LocalDate localDate = LocalDate.of(2017, 1, 14);
        firstProcessProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstProcessProperty.getProcesses().add(firstProcess);
        ServiceManager.getPropertyService().save(firstProcessProperty);

        Property secondProcessProperty = new Property();
        secondProcessProperty.setTitle("Korrektur notwendig");
        secondProcessProperty.setValue("second value");
        secondProcessProperty.setObligatory(false);
        secondProcessProperty.setDataType(PropertyType.MESSAGE_ERROR);
        secondProcessProperty.setChoice("chosen");
        localDate = LocalDate.of(2017, 1, 15);
        secondProcessProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondProcessProperty.getProcesses().add(firstProcess);
        ServiceManager.getPropertyService().save(secondProcessProperty);

        Property thirdProcessProperty = new Property();
        thirdProcessProperty.setTitle("Korrektur notwendig");
        thirdProcessProperty.setValue("fix it");
        thirdProcessProperty.setObligatory(false);
        thirdProcessProperty.setDataType(PropertyType.MESSAGE_ERROR);
        thirdProcessProperty.setChoice("chosen");
        localDate = LocalDate.of(2017, 7, 15);
        thirdProcessProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        thirdProcessProperty.getProcesses().add(firstProcess);
        ServiceManager.getPropertyService().save(thirdProcessProperty);

        firstProcess.getProperties().add(firstProcessProperty);
        firstProcess.getProperties().add(secondProcessProperty);
        firstProcess.getProperties().add(thirdProcessProperty);
        ServiceManager.getProcessService().save(firstProcess);
    }

    public static void insertClients() throws DAOException {
        insertListColumns();

        Client client = new Client();
        client.setName("First client");
        client = ServiceManager.getClientService().addStandardListColumns(client);
        ServiceManager.getClientService().save(client);

        Client secondClient = new Client();
        secondClient.setName("Second client");
        secondClient = ServiceManager.getClientService().addStandardListColumns(secondClient);
        ServiceManager.getClientService().save(secondClient);

        Client thirdClient = new Client();
        thirdClient.setName("Not used client");
        thirdClient = ServiceManager.getClientService().addStandardListColumns(thirdClient);
        ServiceManager.getClientService().save(thirdClient);
    }

    private static void insertProjects() throws Exception {
        User firstUser = ServiceManager.getUserService().getById(1);
        User secondUser = ServiceManager.getUserService().getById(2);
        User sixthUser = ServiceManager.getUserService().getById(6);

        Client firstClient = ServiceManager.getClientService().getById(1);

        Project firstProject = new Project();
        firstProject.setTitle("First project");
        LocalDate localDate = LocalDate.of(2016, 10, 20);
        firstProject.setStartDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        localDate = LocalDate.of(2017, 10, 20);
        firstProject.setEndDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstProject.setNumberOfPages(30);
        firstProject.setNumberOfVolumes(2);
        firstProject.setMetsRightsOwner("Test Owner");
        firstProject.getUsers().add(firstUser);
        firstProject.getUsers().add(secondUser);
        firstProject.setClient(firstClient);
        ServiceManager.getProjectService().save(firstProject);

        Project secondProject = new Project();
        secondProject.setTitle("Second project");
        localDate = LocalDate.of(2016, 11, 10);
        secondProject.setStartDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        localDate = LocalDate.of(2017, 9, 15);
        secondProject.setEndDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondProject.setNumberOfPages(80);
        secondProject.setNumberOfVolumes(4);
        secondProject.setFilenameLength(4);
        secondProject.getUsers().add(firstUser);
        secondProject.getUsers().add(sixthUser);
        secondProject.setClient(firstClient);
        ServiceManager.getProjectService().save(secondProject);

        firstUser.getProjects().add(firstProject);
        firstUser.getProjects().add(secondProject);
        secondUser.getProjects().add(firstProject);
        sixthUser.getProjects().add(secondProject);
        ServiceManager.getUserService().save(firstUser);

        Project thirdProject = new Project();
        thirdProject.setTitle("Inactive project");
        localDate = LocalDate.of(2014, 11, 10);
        thirdProject.setStartDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        localDate = LocalDate.of(2016, 9, 15);
        thirdProject.setEndDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        thirdProject.setNumberOfPages(160);
        thirdProject.setNumberOfVolumes(5);
        thirdProject.setActive(false);
        User thirdUser = ServiceManager.getUserService().getById(3);
        thirdProject.getUsers().add(secondUser);
        thirdProject.getUsers().add(thirdUser);
        Client secondClient = ServiceManager.getClientService().getById(2);
        thirdProject.setClient(secondClient);
        ServiceManager.getProjectService().save(thirdProject);

        secondUser.getProjects().add(thirdProject);
        thirdUser.getProjects().add(thirdProject);
        sixthUser.getProjects().add(firstProject);
        ServiceManager.getUserService().save(secondUser);
        ServiceManager.getUserService().save(thirdUser);
        ServiceManager.getUserService().save(sixthUser);
    }

    /*
     * Insert two LTP validation configurations (one for valid tif files, one for wellformed jpeg files).
     */
    private static void insertLtpValidationConfigurations() throws DAOException {
        LtpValidationConfiguration tifConfig = new LtpValidationConfiguration();
        LtpValidationCondition firstTifCondition = new LtpValidationCondition();
        LtpValidationCondition secondTifCondition = new LtpValidationCondition();

        firstTifCondition.setProperty("wellformed");
        firstTifCondition.setOperation(LtpValidationConditionOperation.EQUAL);
        firstTifCondition.setValues(Collections.singletonList("true"));
        firstTifCondition.setSeverity(LtpValidationConditionSeverity.ERROR);
        firstTifCondition.setLtpValidationConfiguration(tifConfig);

        secondTifCondition.setProperty("valid");
        secondTifCondition.setOperation(LtpValidationConditionOperation.EQUAL);
        secondTifCondition.setValues(Collections.singletonList("true"));
        secondTifCondition.setSeverity(LtpValidationConditionSeverity.ERROR);
        secondTifCondition.setLtpValidationConfiguration(tifConfig);

        tifConfig.setTitle("Valid Tif");
        tifConfig.setMimeType("image/tiff");
        tifConfig.setRequireNoErrorToFinishTask(true);
        tifConfig.setRequireNoErrorToUploadImage(true);
        tifConfig.setValidationConditions(Arrays.asList(firstTifCondition, secondTifCondition));
        tifConfig.setFolders(Collections.emptyList());

        ServiceManager.getLtpValidationConfigurationService().save(tifConfig);

        LtpValidationConfiguration jpegConfig = new LtpValidationConfiguration();
        LtpValidationCondition firstJpegCondition = new LtpValidationCondition();

        firstJpegCondition.setProperty("wellformed");
        firstJpegCondition.setOperation(LtpValidationConditionOperation.EQUAL);
        firstJpegCondition.setValues(Collections.singletonList("true"));
        firstJpegCondition.setSeverity(LtpValidationConditionSeverity.ERROR);
        firstJpegCondition.setLtpValidationConfiguration(jpegConfig);        

        jpegConfig.setTitle("Wellformed Jpeg");
        jpegConfig.setMimeType("image/jpeg");
        jpegConfig.setRequireNoErrorToFinishTask(true);
        jpegConfig.setRequireNoErrorToUploadImage(true);
        jpegConfig.setValidationConditions(Arrays.asList(firstJpegCondition));
        jpegConfig.setFolders(Collections.emptyList());

        ServiceManager.getLtpValidationConfigurationService().save(jpegConfig);
    }

    private static void insertFolders() throws DAOException {
        Project project = ServiceManager.getProjectService().getById(1);
        LtpValidationConfiguration tifConfig = ServiceManager.getLtpValidationConfigurationService().getById(1);
        LtpValidationConfiguration jpegConfig = ServiceManager.getLtpValidationConfigurationService().getById(2);

        Folder firstFolder = new Folder();
        firstFolder.setFileGroup("MAX");
        firstFolder.setUrlStructure("http://www.example.com/content/$(meta.CatalogIDDigital)/jpgs/max/");
        firstFolder.setMimeType("image/jpeg");
        firstFolder.setPath("jpgs/max");
        firstFolder.setCopyFolder(true);
        firstFolder.setCreateFolder(true);
        firstFolder.setDerivative(1.0);
        firstFolder.setLinkingMode(LinkingMode.ALL);

        Folder secondFolder = new Folder();
        secondFolder.setFileGroup("DEFAULT");
        secondFolder.setUrlStructure("http://www.example.com/content/$(meta.CatalogIDDigital)/jpgs/default/");
        secondFolder.setMimeType("image/jpeg");
        secondFolder.setPath("jpgs/default");
        secondFolder.setCopyFolder(true);
        secondFolder.setCreateFolder(true);
        secondFolder.setDerivative(0.8);
        secondFolder.setLinkingMode(LinkingMode.ALL);
        secondFolder.setLtpValidationConfiguration(jpegConfig);

        Folder thirdFolder = new Folder();
        thirdFolder.setFileGroup("THUMBS");
        thirdFolder.setUrlStructure("http://www.example.com/content/$(meta.CatalogIDDigital)/jpgs/thumbs/");
        thirdFolder.setMimeType("image/jpeg");
        thirdFolder.setPath("jpgs/thumbs");
        thirdFolder.setCopyFolder(true);
        thirdFolder.setCreateFolder(true);
        thirdFolder.setImageSize(150);
        thirdFolder.setLinkingMode(LinkingMode.ALL);

        Folder fourthFolder = new Folder();
        fourthFolder.setFileGroup("FULLTEXT");
        fourthFolder.setUrlStructure("http://www.example.com/content/$(meta.CatalogIDDigital)/ocr/alto/");
        fourthFolder.setMimeType("application/alto+xml");
        fourthFolder.setPath("ocr/alto");
        fourthFolder.setCopyFolder(true);
        fourthFolder.setCreateFolder(true);
        fourthFolder.setLinkingMode(LinkingMode.ALL);

        Folder fifthFolder = new Folder();
        fifthFolder.setFileGroup("DOWNLOAD");
        fifthFolder.setUrlStructure("http://www.example.com/content/$(meta.CatalogIDDigital)/pdf/");
        fifthFolder.setMimeType("application/pdf");
        fifthFolder.setPath("pdf");
        fifthFolder.setCopyFolder(true);
        fifthFolder.setCreateFolder(true);
        fifthFolder.setLinkingMode(LinkingMode.ALL);

        Folder sixthFolder = new Folder();
        sixthFolder.setFileGroup("LOCAL");
        sixthFolder.setMimeType("image/tiff");
        sixthFolder.setPath("images/(processtitle)_media");
        sixthFolder.setCopyFolder(false);
        sixthFolder.setCreateFolder(true);
        sixthFolder.setLinkingMode(LinkingMode.NO);
        sixthFolder.setLtpValidationConfiguration(tifConfig);

        firstFolder.setProject(project);
        project.getFolders().add(firstFolder);

        secondFolder.setProject(project);
        project.getFolders().add(secondFolder);

        thirdFolder.setProject(project);
        project.getFolders().add(thirdFolder);

        fourthFolder.setProject(project);
        project.getFolders().add(fourthFolder);

        fifthFolder.setProject(project);
        project.getFolders().add(fifthFolder);

        sixthFolder.setProject(project);
        project.getFolders().add(sixthFolder);

        project.setMediaView(secondFolder);
        ServiceManager.getProjectService().save(project);
    }

    /**
     * Add test process for media references update test to second project.
     * @return ID of created test process
     * @throws DAOException when retrieving project fails
     * @throws DAOException when saving test process fails
     */
    public static int insertTestProcessForMediaReferencesTestIntoSecondProject() throws DAOException {
        return insertTestProcessIntoSecondProject(MEDIA_REFERENCES_TEST_PROCESS_TITLE);
    }

    /**
     * Add test process for metadata lock test to second project.
     * @return ID of created test process
     * @throws DAOException when retrieving project fails
     * @throws DAOException when saving test process fails
     */
    public static int insertTestProcessForMetadataLockTestIntoSecondProject() throws DAOException {
        return insertTestProcessIntoSecondProject(METADATA_LOCK_TEST_PROCESS_TITLE);
    }

    /**
     * Add test process for renaming media files.
     * @return ID of created test process
     * @throws DAOException when retrieving project fails
     * @throws DAOException when saving test process fails
     */
    public static int insertTestProcessForRenamingMediaTestIntoSecondProject() throws DAOException {
        return insertTestProcessIntoSecondProject(MEDIA_RENAMING_TEST_PROCESS_TITLE);
    }

    /**
     * Add test process for moving pages via mouse drag'n'drop.
     * @return ID of created test process
     * @throws DAOException when retrieving project fails
     */
    public static int insertTestProcessForDragNDropTestIntoSecondProject() throws DAOException {
        return insertTestProcessIntoSecondProject(DRAG_N_DROP_TEST_PROCESS_TITLE);
    }

    /**
     * Add test process for moving pages via mouse drag'n'drop.
     * @return ID of created test process
     * @throws DAOException when retrieving project fails
     */
    public static int insertTestProcessForCreateStructureAndDragNDropTestIntoSecondProject() throws DAOException {
        return insertTestProcessIntoSecondProject(CREATE_STRUCTURE_AND_DRAG_N_DROP_TEST_PROCESS_TITLE);
    }

    /**
     * Add test process for creating structure elements.
     * @return ID of created test process
     * @throws DAOException when retrieving project fails
     */
    public static int insertTestProcessForCreatingStructureElementIntoSecondProject() throws DAOException {
        return insertTestProcessIntoSecondProject(CREATE_STRUCTURE_PROCESS_TITLE);
    }

    /**
     * Insert test process for media reference updates into database.
     * @return database ID of created test process
     * @throws DAOException when loading test project fails
     * @throws DAOException when saving test process fails
     */
    public static int insertTestProcessIntoSecondProject(String processTitle) throws DAOException {
        Project projectTwo = ServiceManager.getProjectService().getById(2);
        Template template = projectTwo.getTemplates().getFirst();
        Process mediaReferencesProcess = new Process();
        mediaReferencesProcess.setTitle(processTitle);
        mediaReferencesProcess.setProject(projectTwo);
        mediaReferencesProcess.setTemplate(template);
        mediaReferencesProcess.setRuleset(template.getRuleset());
        mediaReferencesProcess.setDocket(template.getDocket());
        ServiceManager.getProcessService().save(mediaReferencesProcess);
        return mediaReferencesProcess.getId();
    }

    /**
     * Insert test process.
     * @param processTitle process title of test process
     * @param projectId project id of test process
     * @param templateId template id of test process
     * @param rulesetId ruleset id of test process
     * @return id of test process
     * @throws DAOException when retrieving project, template or ruleset fails
     * @throws DAOException when saving test process fails
     */
    public static int insertTestProcess(String processTitle, int projectId, int templateId, int rulesetId)
            throws DAOException {
        Project project = ServiceManager.getProjectService().getById(projectId);
        Template template = ServiceManager.getTemplateService().getById(templateId);
        Ruleset ruleset = ServiceManager.getRulesetService().getById(rulesetId);
        Process process = new Process();
        process.setTitle(processTitle);
        process.setProject(project);
        process.setTemplate(template);
        process.setRuleset(ruleset);
        process.setDocket(template.getDocket());
        ServiceManager.getProcessService().save(process);
        return process.getId();
    }

    /**
     * Insert folders into database and add them to second test project.
     * @throws DAOException when loading project or template fails
     * @throws DAOException when saving project or template fails
     */
    public static void insertFoldersForSecondProject() throws DAOException {
        Project project = ServiceManager.getProjectService().getById(2);

        Template template = ServiceManager.getTemplateService().getById(1);
        project.getTemplates().add(template);
        template.getProjects().add(project);
        ServiceManager.getTemplateService().save(template);

        Folder detailViewsFolder = new Folder();
        detailViewsFolder.setFileGroup("DEFAULT");
        detailViewsFolder.setUrlStructure("https://www.example.com/content/$(meta.CatalogIDDigital)/images/default/");
        detailViewsFolder.setMimeType("image/png");
        detailViewsFolder.setPath("images/default");
        detailViewsFolder.setCopyFolder(true);
        detailViewsFolder.setCreateFolder(true);
        detailViewsFolder.setDerivative(1.0);
        detailViewsFolder.setLinkingMode(LinkingMode.ALL);
        detailViewsFolder.setProject(project);
        project.getFolders().add(detailViewsFolder);
        project.setMediaView(detailViewsFolder);

        Folder thumbnailsFolder = new Folder();
        thumbnailsFolder.setFileGroup("THUMBS");
        thumbnailsFolder.setUrlStructure("https://www.example.com/content/$(meta.CatalogIDDigital)/images/thumbs/");
        thumbnailsFolder.setMimeType("image/png");
        thumbnailsFolder.setPath("images/thumbs");
        thumbnailsFolder.setCopyFolder(true);
        thumbnailsFolder.setCreateFolder(true);
        thumbnailsFolder.setImageSize(150);
        thumbnailsFolder.setLinkingMode(LinkingMode.ALL);
        thumbnailsFolder.setProject(project);
        project.getFolders().add(thumbnailsFolder);
        project.setPreview(thumbnailsFolder);

        Folder scansFolder = new Folder();
        scansFolder.setFileGroup("SOURCE");
        scansFolder.setUrlStructure("https://www.example.com/content/$(meta.CatalogIDDigital)/images/scans/");
        scansFolder.setMimeType("image/tiff");
        scansFolder.setPath("images/scans");
        scansFolder.setCopyFolder(false);
        scansFolder.setCreateFolder(true);
        scansFolder.setLinkingMode(LinkingMode.NO);
        scansFolder.setProject(project);
        project.getFolders().add(scansFolder);
        project.setGeneratorSource(scansFolder);

        ServiceManager.getProjectService().save(project);
    }

    public static void insertRulesets() throws DAOException {
        Client client = ServiceManager.getClientService().getById(1);

        Ruleset firstRuleset = new Ruleset();
        firstRuleset.setTitle("SLUBDD");
        firstRuleset.setFile("ruleset_test.xml");
        firstRuleset.setOrderMetadataByRuleset(false);
        firstRuleset.setClient(client);
        ServiceManager.getRulesetService().save(firstRuleset);

        Ruleset secondRuleset = new Ruleset();
        secondRuleset.setTitle("SUBHH");
        secondRuleset.setFile("ruleset_subhh.xml");
        secondRuleset.setOrderMetadataByRuleset(false);
        secondRuleset.setClient(client);
        ServiceManager.getRulesetService().save(secondRuleset);

        Client secondClient = ServiceManager.getClientService().getById(2);

        Ruleset thirdRuleset = new Ruleset();
        thirdRuleset.setTitle("SUBBB");
        thirdRuleset.setFile("ruleset_subbb.xml");
        thirdRuleset.setOrderMetadataByRuleset(false);
        thirdRuleset.setClient(secondClient);
        ServiceManager.getRulesetService().save(thirdRuleset);
    }

    private static void insertTasks() throws Exception {
        Template firstTemplate = ServiceManager.getTemplateService().getById(1);
        Role role = ServiceManager.getRoleService().getById(1);

        List<Task> templateTasks = new ArrayList<>(getTasks());
        for (Task task : templateTasks) {
            task.setTemplate(firstTemplate);
            task.getRoles().add(role);
            role.getTasks().add(task);
            ServiceManager.getTaskService().save(task);
        }

        Process firstProcess = ServiceManager.getProcessService().getById(1);
        User firstUser = ServiceManager.getUserService().getById(1);
        User secondUser = ServiceManager.getUserService().getById(2);
        User blockedUser = ServiceManager.getUserService().getById(3);

        List<Task> processTasks = new ArrayList<>(getTasks());
        for (int i = 0; i < processTasks.size(); i++) {
            Task task = processTasks.get(i);
            task.setProcess(firstProcess);
            task.getRoles().add(role);
            role.getTasks().add(task);
            if (i == 0) {
                task.setProcessingUser(firstUser);
                firstUser.getProcessingTasks().add(task);
            } else if (i == 1) {
                task.setTitle("Closed");
                task.setProcessingUser(blockedUser);
                blockedUser.getProcessingTasks().add(task);
            } else {
                task.setProcessingUser(secondUser);
                secondUser.getProcessingTasks().add(task);
            }
            firstProcess.getTasks().add(task);
        }

        ServiceManager.getUserService().save(firstUser);
        ServiceManager.getUserService().save(secondUser);
        ServiceManager.getUserService().save(blockedUser);

        WorkflowControllerService.updateProcessSortHelperStatus(firstProcess);
        ServiceManager.getProcessService().save(firstProcess);

        Process secondProcess = ServiceManager.getProcessService().getById(2);

        Task eleventhTask = new Task();
        eleventhTask.setTitle("Additional");
        eleventhTask.setOrdering(1);
        eleventhTask.setEditType(TaskEditType.MANUAL_SINGLE);
        LocalDate localDate = LocalDate.of(2016, 9, 25);
        eleventhTask.setProcessingBegin(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        eleventhTask.setProcessingUser(firstUser);
        eleventhTask.setProcessingStatus(TaskStatus.DONE);
        eleventhTask.setProcess(secondProcess);
        eleventhTask.setScriptName("scriptName");
        eleventhTask.setScriptPath("../type/automatic/script/path");
        eleventhTask.setTemplate(firstTemplate);
        eleventhTask.getRoles().add(role);
        role.getTasks().add(eleventhTask);
        firstUser.getProcessingTasks().add(eleventhTask);
        secondProcess.getTasks().add(eleventhTask);

        Task twelfthTask = new Task();
        twelfthTask.setTitle("Processed and Some");
        twelfthTask.setOrdering(2);
        twelfthTask.setEditType(TaskEditType.MANUAL_SINGLE);
        localDate = LocalDate.of(2016, 10, 25);
        twelfthTask.setProcessingBegin(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        twelfthTask.setProcessingUser(firstUser);
        twelfthTask.setProcessingStatus(TaskStatus.INWORK);
        twelfthTask.setProcess(secondProcess);
        twelfthTask.setTemplate(firstTemplate);
        twelfthTask.getRoles().add(role);
        role.getTasks().add(twelfthTask);
        firstUser.getProcessingTasks().add(twelfthTask);
        ServiceManager.getUserService().save(firstUser);
        secondProcess.getTasks().add(twelfthTask);

        Task thirteenTask = new Task();
        thirteenTask.setTitle("Next Open");
        thirteenTask.setOrdering(3);
        thirteenTask.setEditType(TaskEditType.MANUAL_SINGLE);
        localDate = LocalDate.of(2016, 10, 25);
        thirteenTask.setProcessingBegin(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        thirteenTask.setProcessingStatus(TaskStatus.OPEN);
        thirteenTask.setProcess(secondProcess);
        thirteenTask.setTemplate(firstTemplate);
        thirteenTask.getRoles().add(role);
        role.getTasks().add(thirteenTask);
        secondProcess.getTasks().add(thirteenTask);

        ServiceManager.getRoleService().save(role);

        WorkflowControllerService.updateProcessSortHelperStatus(secondProcess);
        ServiceManager.getProcessService().save(secondProcess);
    }

    private static List<Task> getTasks() {
        Task firstTask = new Task();
        firstTask.setTitle("Finished");
        firstTask.setRepeatOnCorrection(false);
        firstTask.setOrdering(1);
        firstTask.setEditType(TaskEditType.ADMIN);
        LocalDate localDate = LocalDate.of(2016, 8, 20);
        firstTask.setProcessingBegin(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        localDate = LocalDate.of(2016, 9, 24);
        firstTask.setProcessingTime(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        localDate = LocalDate.of(2016, 9, 24);
        firstTask.setProcessingEnd(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstTask.setProcessingStatus(TaskStatus.DONE);

        Task secondTask = new Task();
        secondTask.setTitle("Blocking");
        secondTask.setOrdering(2);
        secondTask.setEditType(TaskEditType.MANUAL_SINGLE);
        localDate = LocalDate.of(2016, 9, 25);
        secondTask.setProcessingBegin(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        localDate = LocalDate.of(2016, 11, 25);
        secondTask.setProcessingEnd(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondTask.setProcessingStatus(TaskStatus.DONE);
        secondTask.setScriptName("scriptName");
        secondTask.setScriptPath("../type/automatic/script/path");

        Task thirdTask = new Task();
        thirdTask.setTitle("Progress");
        thirdTask.setOrdering(3);
        thirdTask.setRepeatOnCorrection(true);
        thirdTask.setEditType(TaskEditType.MANUAL_SINGLE);
        thirdTask.setTypeImagesWrite(true);
        localDate = LocalDate.of(2017, 1, 25);
        thirdTask.setProcessingBegin(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        thirdTask.setProcessingStatus(TaskStatus.INWORK);

        Task fourthTask = new Task();
        fourthTask.setTitle("Open");
        fourthTask.setOrdering(4);
        fourthTask.setRepeatOnCorrection(true);
        fourthTask.setEditType(TaskEditType.MANUAL_SINGLE);
        fourthTask.setProcessingStatus(TaskStatus.OPEN);

        Task fifthTask = new Task();
        fifthTask.setTitle("Locked");
        fifthTask.setOrdering(5);
        fifthTask.setRepeatOnCorrection(true);
        fifthTask.setEditType(TaskEditType.MANUAL_SINGLE);
        fifthTask.setTypeImagesWrite(true);
        fifthTask.setProcessingStatus(TaskStatus.LOCKED);

        return Arrays.asList(firstTask, secondTask, thirdTask, fourthTask, fifthTask);
    }

    private static void insertTemplateProperties() throws DAOException {
        Process template = ServiceManager.getProcessService().getById(1);

        Property firstTemplateProperty = new Property();
        firstTemplateProperty.setTitle("firstTemplate title");
        firstTemplateProperty.setValue(FIRST_VALUE);
        firstTemplateProperty.setObligatory(true);
        firstTemplateProperty.setDataType(PropertyType.STRING);
        firstTemplateProperty.setChoice(CHOICE);
        LocalDate localDate = LocalDate.of(2017, 1, 14);
        firstTemplateProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstTemplateProperty.getTemplates().add(template);
        ServiceManager.getPropertyService().save(firstTemplateProperty);

        Property secondTemplateProperty = new Property();
        secondTemplateProperty.setTitle("template");
        secondTemplateProperty.setValue("second");
        secondTemplateProperty.setObligatory(false);
        secondTemplateProperty.setDataType(PropertyType.STRING);
        secondTemplateProperty.setChoice("chosen");
        localDate = LocalDate.of(2017, 1, 15);
        secondTemplateProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondTemplateProperty.getTemplates().add(template);
        ServiceManager.getPropertyService().save(secondTemplateProperty);

        template.getTemplates().add(firstTemplateProperty);
        template.getTemplates().add(secondTemplateProperty);
        ServiceManager.getProcessService().save(template);
    }

    private static void insertUsers() throws DAOException {
        KitodoDelegatingPasswordEncoder passwordEncoder = new KitodoDelegatingPasswordEncoder();
        Client firstClient = ServiceManager.getClientService().getById(1);
        Client secondClient = ServiceManager.getClientService().getById(2);

        Role adminRole = ServiceManager.getRoleService().getById(1);
        Role generalRole = ServiceManager.getRoleService().getById(2);
        Role projectRoleForFirstClient = ServiceManager.getRoleService().getById(3);
        Role projectRoleForSecondClient = ServiceManager.getRoleService().getById(4);
        Role withoutAuthoritiesRole = ServiceManager.getRoleService().getById(5);
        Role metadataRole = ServiceManager.getRoleService().getById(6);
        Role databaseRole = ServiceManager.getRoleService().getById(7);
        Role renameMediaRole = ServiceManager.getRoleService().getById(8);
        Role clientAdminRole = ServiceManager.getRoleService().getById(9);
        Role userAdminRole = ServiceManager.getRoleService().getById(10);

        User firstUser = new User();
        firstUser.setName("Jan");
        firstUser.setSurname("Kowalski");
        firstUser.setLogin("kowal");
        firstUser.setPassword(passwordEncoder.encode(DEFAULT_USER_PASSWORD));
        firstUser.setLdapLogin("kowalLDP");
        firstUser.setLocation("Dresden");
        firstUser.setTableSize(20);
        firstUser.setLanguage("de");
        firstUser.setMetadataLanguage("de");
        firstUser.getRoles().add(adminRole);
        firstUser.getRoles().add(generalRole);
        firstUser.getRoles().add(databaseRole);
        firstUser.getRoles().add(renameMediaRole);
        firstUser.getClients().add(firstClient);
        ServiceManager.getUserService().save(firstUser);

        User secondUser = new User();
        secondUser.setName("Adam");
        secondUser.setSurname("Nowak");
        secondUser.setLogin("nowak");
        secondUser.setPassword(passwordEncoder.encode(DEFAULT_USER_PASSWORD));
        secondUser.setLdapLogin("nowakLDP");
        secondUser.setLocation("Dresden");
        secondUser.setLanguage("de");
        secondUser.setLdapGroup(ServiceManager.getLdapGroupService().getById(1));
        secondUser.getRoles().add(projectRoleForFirstClient);
        secondUser.getRoles().add(projectRoleForSecondClient);
        secondUser.getRoles().add(userAdminRole);
        secondUser.getClients().add(firstClient);
        secondUser.getClients().add(secondClient);
        ServiceManager.getUserService().save(secondUser);

        User thirdUser = new User();
        thirdUser.setName("Anna");
        thirdUser.setSurname("Dora");
        thirdUser.setLogin("dora");
        thirdUser.setLdapLogin("doraLDP");
        thirdUser.setLocation("Leipzig");
        thirdUser.setLanguage("de");
        thirdUser.setActive(false);
        thirdUser.getRoles().add(adminRole);
        thirdUser.getRoles().add(clientAdminRole);
        thirdUser.getClients().add(secondClient);
        ServiceManager.getUserService().save(thirdUser);

        User fourthUser = new User();
        fourthUser.setName("Max");
        fourthUser.setSurname("Mustermann");
        fourthUser.setLogin("mmustermann");
        fourthUser.setPassword(passwordEncoder.encode(DEFAULT_USER_PASSWORD));
        fourthUser.setLdapLogin("mmustermann");
        fourthUser.setLocation("Dresden");
        fourthUser.setTableSize(20);
        fourthUser.setLanguage("de");
        fourthUser.getRoles().add(withoutAuthoritiesRole);
        ServiceManager.getUserService().save(fourthUser);

        User fifthUser = new User();
        fifthUser.setName("Last");
        fifthUser.setSurname("User");
        fifthUser.setLogin("user");
        fifthUser.setPassword(passwordEncoder.encode(DEFAULT_USER_PASSWORD));
        fifthUser.setLdapLogin("user");
        fifthUser.setLocation("Dresden");
        fifthUser.setTableSize(20);
        fifthUser.setLanguage("de");
        ServiceManager.getUserService().save(fifthUser);

        User sixthUser = new User();
        sixthUser.setName("Very last");
        sixthUser.setSurname("User");
        sixthUser.setLogin("verylast");
        sixthUser.setPassword(passwordEncoder.encode(DEFAULT_USER_PASSWORD));
        sixthUser.getClients().add(firstClient);
        sixthUser.getRoles().add(metadataRole);
        sixthUser.setMetadataLanguage("de");
        ServiceManager.getUserService().save(sixthUser);
    }

    private static void insertRoles() throws DAOException {
        List<Authority> allAuthorities = ServiceManager.getAuthorityService().getAll();
        Client firstClient = ServiceManager.getClientService().getById(1);
        Client secondClient = ServiceManager.getClientService().getById(2);

        Role firstRole = new Role();
        firstRole.setTitle("Admin");
        firstRole.setClient(firstClient);

        // insert administration authorities
        firstRole.getAuthorities().addAll(allAuthorities);
        ServiceManager.getRoleService().save(firstRole);

        Role secondRole = new Role();
        secondRole.setTitle("General");
        secondRole.setClient(firstClient);

        // insert general authorities
        for (int i = 34; i < allAuthorities.size(); i++) {
            secondRole.getAuthorities().add(allAuthorities.get(i));
        }

        ServiceManager.getRoleService().save(secondRole);

        Role thirdRole = new Role();
        thirdRole.setTitle("Random for first");
        thirdRole.setClient(firstClient);

        // insert authorities for view on projects page
        List<Authority> userAuthoritiesForFirst = new ArrayList<>();
        userAuthoritiesForFirst.add(ServiceManager.getAuthorityService().getByTitle("viewProject" + CLIENT_ASSIGNABLE));
        userAuthoritiesForFirst.add(ServiceManager.getAuthorityService().getByTitle("viewAllProjects" + CLIENT_ASSIGNABLE));
        thirdRole.setAuthorities(userAuthoritiesForFirst);

        ServiceManager.getRoleService().save(thirdRole);

        Role fourthRole = new Role();
        fourthRole.setTitle("Random for second");
        fourthRole.setClient(ServiceManager.getClientService().getById(2));

        // insert authorities for view on projects page
        List<Authority> userAuthoritiesForSecond = new ArrayList<>();
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewProject" + CLIENT_ASSIGNABLE));
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewAllProjects" + CLIENT_ASSIGNABLE));
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewTemplate" + CLIENT_ASSIGNABLE));
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewAllTemplates" + CLIENT_ASSIGNABLE));
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewWorkflow" + CLIENT_ASSIGNABLE));
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewAllWorkflows" + CLIENT_ASSIGNABLE));
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewDocket" + CLIENT_ASSIGNABLE));
        userAuthoritiesForSecond.add(ServiceManager.getAuthorityService().getByTitle("viewAllDockets" + CLIENT_ASSIGNABLE));
        fourthRole.setAuthorities(userAuthoritiesForSecond);

        ServiceManager.getRoleService().save(fourthRole);

        Role fifthUserGroup = new Role();
        fifthUserGroup.setTitle("Without authorities");
        fifthUserGroup.setClient(firstClient);
        ServiceManager.getRoleService().save(fifthUserGroup);

        Role sixthRole = new Role();
        sixthRole.setTitle("With partial metadata editor authorities");
        sixthRole.setClient(firstClient);

        // insert authorities to view metadata and gallery in metadata editor, but not structure data
        List<Authority> userMetadataAuthorities = new ArrayList<>();
        userMetadataAuthorities.add(ServiceManager.getAuthorityService().getByTitle("viewAllProcesses" + CLIENT_ASSIGNABLE));
        userMetadataAuthorities.add(ServiceManager.getAuthorityService().getByTitle("viewProcessImages" + CLIENT_ASSIGNABLE));
        userMetadataAuthorities.add(ServiceManager.getAuthorityService().getByTitle("editProcessMetaData" + CLIENT_ASSIGNABLE));
        userMetadataAuthorities.add(ServiceManager.getAuthorityService().getByTitle("reimportMetadata" + CLIENT_ASSIGNABLE));
        sixthRole.setAuthorities(userMetadataAuthorities);

        ServiceManager.getRoleService().save(sixthRole);

        // insert database authority
        Role databaseStatisticsRole = new Role();
        databaseStatisticsRole.setTitle("Database management role");
        databaseStatisticsRole.setClient(firstClient);

        List<Authority> databaseStatisticAuthorities = new ArrayList<>();
        databaseStatisticAuthorities.add(ServiceManager.getAuthorityService().getByTitle("viewDatabaseStatistic" + GLOBAL_ASSIGNABLE));
        databaseStatisticsRole.setAuthorities(databaseStatisticAuthorities);

        ServiceManager.getRoleService().save(databaseStatisticsRole);

        // insert media renaming role
        Role renameMediaRole = new Role();
        renameMediaRole.setTitle("Rename process media files");
        renameMediaRole.setClient(firstClient);
        renameMediaRole.setAuthorities(Collections.singletonList(ServiceManager.getAuthorityService().getByTitle("renameMedia" + GLOBAL_ASSIGNABLE)));
        renameMediaRole.setAuthorities(Collections.singletonList(ServiceManager.getAuthorityService().getByTitle("renameMedia" + CLIENT_ASSIGNABLE)));

        ServiceManager.getRoleService().save(renameMediaRole);

        // insert client admin role
        Role clientAdminRole = new Role();
        clientAdminRole.setTitle("Client administrator");
        clientAdminRole.setClient(secondClient);
        clientAdminRole.setAuthorities(Collections.singletonList(ServiceManager.getAuthorityService().getByTitle("assignImportConfigurationToClient" + GLOBAL_ASSIGNABLE)));

        ServiceManager.getRoleService().save(clientAdminRole);

        Role userAdminRole = new Role();
        userAdminRole.setTitle("User administrator");
        userAdminRole.setClient(firstClient);
        List<Authority> userAdminAuthorities = new LinkedList<>();
        userAdminAuthorities.add(ServiceManager.getAuthorityService().getByTitle("viewAllUsers" + CLIENT_ASSIGNABLE));
        userAdminAuthorities.add(ServiceManager.getAuthorityService().getByTitle("viewAllRoles" + CLIENT_ASSIGNABLE));
        userAdminRole.setAuthorities(userAdminAuthorities);

        ServiceManager.getRoleService().save(userAdminRole);
    }

    private static void insertUserFilters() throws DAOException {
        User user = ServiceManager.getUserService().getById(1);

        Filter firstUserFilter = new Filter();
        firstUserFilter.setValue("\"id:1\"");
        LocalDate localDate = LocalDate.of(2017, 1, 14);
        firstUserFilter.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstUserFilter.setUser(user);
        ServiceManager.getFilterService().save(firstUserFilter);

        Filter secondUserFilter = new Filter();
        secondUserFilter.setValue("\"id:2\"");
        localDate = LocalDate.of(2017, 1, 15);
        secondUserFilter.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondUserFilter.setUser(user);
        ServiceManager.getFilterService().save(secondUserFilter);

        user.getFilters().add(firstUserFilter);
        user.getFilters().add(secondUserFilter);
        ServiceManager.getUserService().save(user);
    }

    private static void insertWorkpieceProperties() throws DAOException {
        Process workpiece = ServiceManager.getProcessService().getById(1);

        Property firstWorkpieceProperty = new Property();
        firstWorkpieceProperty.setTitle("FirstWorkpiece Property");
        firstWorkpieceProperty.setValue(FIRST_VALUE);
        firstWorkpieceProperty.setObligatory(true);
        firstWorkpieceProperty.setDataType(PropertyType.STRING);
        firstWorkpieceProperty.setChoice(CHOICE);
        LocalDate localDate = LocalDate.of(2017, 1, 13);
        firstWorkpieceProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        firstWorkpieceProperty.getWorkpieces().add(workpiece);
        ServiceManager.getPropertyService().save(firstWorkpieceProperty);

        Property secondWorkpieceProperty = new Property();
        secondWorkpieceProperty.setTitle("workpiece");
        secondWorkpieceProperty.setValue("second");
        secondWorkpieceProperty.setObligatory(false);
        secondWorkpieceProperty.setDataType(PropertyType.STRING);
        secondWorkpieceProperty.setChoice("chosen");
        localDate = LocalDate.of(2017, 1, 14);
        secondWorkpieceProperty.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        secondWorkpieceProperty.getWorkpieces().add(workpiece);
        ServiceManager.getPropertyService().save(secondWorkpieceProperty);

        workpiece.getWorkpieces().add(firstWorkpieceProperty);
        workpiece.getWorkpieces().add(secondWorkpieceProperty);
        ServiceManager.getProcessService().save(workpiece);
    }

    public static void insertWorkflows() throws DAOException {
        Workflow firstWorkflow = new Workflow("test");
        firstWorkflow.setStatus(WorkflowStatus.ACTIVE);
        firstWorkflow.setClient(ServiceManager.getClientService().getById(1));
        ServiceManager.getWorkflowService().save(firstWorkflow);
        Template template = ServiceManager.getTemplateService().getById(1);
        template.setWorkflow(firstWorkflow);
        ServiceManager.getTemplateService().save(template);

        Workflow secondWorkflow = new Workflow("test_second");
        secondWorkflow.setStatus(WorkflowStatus.DRAFT);
        secondWorkflow.setClient(ServiceManager.getClientService().getById(1));
        ServiceManager.getWorkflowService().save(secondWorkflow);

        Workflow thirdWorkflow = new Workflow("gateway");
        thirdWorkflow.setStatus(WorkflowStatus.DRAFT);
        thirdWorkflow.setClient(ServiceManager.getClientService().getById(2));
        ServiceManager.getWorkflowService().save(thirdWorkflow);
    }

    public static void insertMappingFiles() throws DAOException {
        // add MODS to Kitodo mapping file
        MappingFile mappingFileModsToKitodo = new MappingFile();
        mappingFileModsToKitodo.setFile("mods2kitodo.xsl");
        mappingFileModsToKitodo.setTitle("MODS to Kitodo mapping");
        mappingFileModsToKitodo.setInputMetadataFormat(MetadataFormat.MODS.name());
        mappingFileModsToKitodo.setOutputMetadataFormat(MetadataFormat.KITODO.name());
        ServiceManager.getMappingFileService().save(mappingFileModsToKitodo);

        // add PICA to Kitodo mapping file
        MappingFile mappingFilePicaToKitodo = new MappingFile();
        mappingFilePicaToKitodo.setFile("pica2kitodo.xsl");
        mappingFilePicaToKitodo.setTitle("PICA to Kitodo mapping");
        mappingFilePicaToKitodo.setInputMetadataFormat(MetadataFormat.PICA.name());
        mappingFilePicaToKitodo.setOutputMetadataFormat(MetadataFormat.KITODO.name());
        ServiceManager.getMappingFileService().save(mappingFilePicaToKitodo);
    }

    public static void insertImportConfigurations() throws DAOException {
        Client firstClient = ServiceManager.getClientService().getById(1);
        Client secondClient = ServiceManager.getClientService().getById(2);
        List<Client> clients = Arrays.asList(firstClient, secondClient);

        // add GBV import configuration, including id and default search fields
        ImportConfiguration gbvConfiguration = new ImportConfiguration();
        gbvConfiguration.setTitle(TestConstants.GBV);
        gbvConfiguration.setConfigurationType(ImportConfigurationType.OPAC_SEARCH.name());
        gbvConfiguration.setInterfaceType(SearchInterfaceType.SRU.name());
        gbvConfiguration.setSruVersion("1.2");
        gbvConfiguration.setSruRecordSchema("mods");
        gbvConfiguration.setItemFieldXpath(".//*[local-name()='datafield'][@tag='954']");
        gbvConfiguration.setItemFieldOwnerSubPath(".//*[local-name()='subfield'][@code='0']");
        gbvConfiguration.setItemFieldOwnerMetadata("itemOwner");
        gbvConfiguration.setItemFieldSignatureSubPath(".//*[local-name()='subfield'][@code='d']");
        gbvConfiguration.setItemFieldSignatureMetadata("itemSignatur");

        SearchField ppnField = new SearchField();
        ppnField.setValue("pica.ppn");
        ppnField.setLabel("PPN");
        ppnField.setDisplayed(true);
        ppnField.setImportConfiguration(gbvConfiguration);

        gbvConfiguration.setSearchFields(Collections.singletonList(ppnField));
        gbvConfiguration.setIdSearchField(gbvConfiguration.getSearchFields().getFirst());
        gbvConfiguration.setDefaultSearchField(gbvConfiguration.getSearchFields().getFirst());
        gbvConfiguration.setClients(clients);
        ServiceManager.getImportConfigurationService().save(gbvConfiguration);

        // add Kalliope import configuration, including id search field
        ImportConfiguration kalliopeConfiguration = new ImportConfiguration();
        kalliopeConfiguration.setTitle(TestConstants.KALLIOPE);
        kalliopeConfiguration.setConfigurationType(ImportConfigurationType.OPAC_SEARCH.name());
        kalliopeConfiguration.setInterfaceType(SearchInterfaceType.SRU.name());
        kalliopeConfiguration.setSruVersion("1.2");
        kalliopeConfiguration.setSruRecordSchema("mods");
        kalliopeConfiguration.setHost("localhost");
        kalliopeConfiguration.setScheme("http");
        kalliopeConfiguration.setPath("/sru");
        kalliopeConfiguration.setPort(PORT);
        kalliopeConfiguration.setPrestructuredImport(false);
        kalliopeConfiguration.setReturnFormat(FileFormat.XML.name());
        kalliopeConfiguration.setMetadataFormat(MetadataFormat.MODS.name());
        kalliopeConfiguration.setMappingFiles(Collections.singletonList(ServiceManager.getMappingFileService()
                .getById(1)));

        SearchField idSearchFieldKalliope = new SearchField();
        idSearchFieldKalliope.setValue(TestConstants.EAD_ID);
        idSearchFieldKalliope.setLabel("Identifier");
        idSearchFieldKalliope.setImportConfiguration(kalliopeConfiguration);

        SearchField parentIdSearchFieldKalliope = new SearchField();
        parentIdSearchFieldKalliope.setValue(TestConstants.EAD_PARENT_ID);
        parentIdSearchFieldKalliope.setLabel("Parent ID");
        parentIdSearchFieldKalliope.setImportConfiguration(kalliopeConfiguration);

        List<SearchField> kalliopeSearchFields = new LinkedList<>();
        kalliopeSearchFields.add(idSearchFieldKalliope);
        kalliopeSearchFields.add(parentIdSearchFieldKalliope);

        kalliopeConfiguration.setSearchFields(kalliopeSearchFields);
        ServiceManager.getImportConfigurationService().save(kalliopeConfiguration);

        kalliopeConfiguration.setIdSearchField(kalliopeConfiguration.getSearchFields().get(0));
        kalliopeConfiguration.setParentSearchField(kalliopeConfiguration.getSearchFields().get(1));
        kalliopeConfiguration.setClients(Collections.singletonList(firstClient));
        ServiceManager.getImportConfigurationService().save(kalliopeConfiguration);

        // add K10Plus import configuration, including id search field
        ImportConfiguration k10plusConfiguration = new ImportConfiguration();
        k10plusConfiguration.setTitle(TestConstants.K10PLUS);
        k10plusConfiguration.setConfigurationType(ImportConfigurationType.OPAC_SEARCH.name());
        k10plusConfiguration.setInterfaceType(SearchInterfaceType.SRU.name());
        k10plusConfiguration.setSruVersion("1.1");
        k10plusConfiguration.setSruRecordSchema("picaxml");
        k10plusConfiguration.setHost("localhost");
        k10plusConfiguration.setScheme("http");
        k10plusConfiguration.setPath("/sru");
        k10plusConfiguration.setPort(PORT);
        k10plusConfiguration.setDefaultImportDepth(1);
        k10plusConfiguration.setPrestructuredImport(false);
        k10plusConfiguration.setReturnFormat(FileFormat.XML.name());
        k10plusConfiguration.setMetadataFormat(MetadataFormat.PICA.name());
        k10plusConfiguration.setMappingFiles(Collections.singletonList(ServiceManager.getMappingFileService()
                .getById(2)));

        SearchField idSearchFieldK10Plus = new SearchField();
        idSearchFieldK10Plus.setValue("pica.ppn");
        idSearchFieldK10Plus.setLabel("PPN");
        idSearchFieldK10Plus.setImportConfiguration(k10plusConfiguration);

        SearchField parentIdSearchFieldK10Plus = new SearchField();
        parentIdSearchFieldK10Plus.setValue("pica.parentId");
        parentIdSearchFieldK10Plus.setLabel("Parent ID");
        parentIdSearchFieldK10Plus.setImportConfiguration(k10plusConfiguration);

        List<SearchField> k10SearchFields = new LinkedList<>();
        k10SearchFields.add(idSearchFieldK10Plus);
        k10SearchFields.add(parentIdSearchFieldK10Plus);

        k10plusConfiguration.setSearchFields(k10SearchFields);
        ServiceManager.getImportConfigurationService().save(k10plusConfiguration);

        k10plusConfiguration.setIdSearchField(k10plusConfiguration.getSearchFields().get(0));
        k10plusConfiguration.setParentSearchField(k10plusConfiguration.getSearchFields().get(1));
        k10plusConfiguration.setClients(clients);
        ServiceManager.getImportConfigurationService().save(k10plusConfiguration);

        for (Project project : ServiceManager.getProjectService().getAll()) {
            project.setDefaultImportConfiguration(k10plusConfiguration);
            ServiceManager.getProjectService().save(project);
        }
    }

    /**
     * Create an ImportConfiguration with configuration type `OPAC_SEARCH` and search interface type `CUSTOM` and
     * add custom URL parameters.
     * @throws DAOException when saving ImportConfiguration to database fails
     */
    public static void insertImportconfigurationWithCustomUrlParameters() throws DAOException {
        // add CUSTOM import configuration with URL parameters
        ImportConfiguration customConfiguration = new ImportConfiguration();
        customConfiguration.setTitle("Custom");
        customConfiguration.setConfigurationType(ImportConfigurationType.OPAC_SEARCH.name());
        customConfiguration.setInterfaceType(SearchInterfaceType.CUSTOM.name());

        customConfiguration.setMappingFiles(Collections.singletonList(ServiceManager.getMappingFileService()
                .getById(2)));

        customConfiguration.setHost("localhost");
        customConfiguration.setScheme("http");
        customConfiguration.setPath("/custom");
        customConfiguration.setPort(PORT);
        customConfiguration.setPrestructuredImport(false);
        customConfiguration.setReturnFormat(FileFormat.XML.name());
        customConfiguration.setMetadataFormat(MetadataFormat.PICA.name());

        SearchField idField = new SearchField();
        idField.setValue("id");
        idField.setLabel("Identifier");
        idField.setDisplayed(true);
        idField.setImportConfiguration(customConfiguration);

        customConfiguration.setSearchFields(Collections.singletonList(idField));
        customConfiguration.setIdSearchField(customConfiguration.getSearchFields().getFirst());
        customConfiguration.setDefaultSearchField(customConfiguration.getSearchFields().getFirst());

        // add URL parameters
        UrlParameter firstParameter = new UrlParameter();
        firstParameter.setParameterKey("firstKey");
        firstParameter.setParameterValue("firstValue");
        firstParameter.setImportConfiguration(customConfiguration);
        UrlParameter secondParameter = new UrlParameter();
        secondParameter.setParameterKey("secondKey");
        secondParameter.setParameterValue("secondValue");
        secondParameter.setImportConfiguration(customConfiguration);
        List<UrlParameter> urlParameters = new LinkedList<>();
        urlParameters.add(firstParameter);
        urlParameters.add(secondParameter);
        customConfiguration.setUrlParameters(urlParameters);

        ServiceManager.getImportConfigurationService().save(customConfiguration);
    }

    private static void insertDataForParallelTasks() throws DAOException, IOException, WorkflowException {
        Client client = ServiceManager.getClientService().getById(1);

        Workflow workflow = new Workflow("gateway-test1");
        workflow.setStatus(WorkflowStatus.ACTIVE);
        workflow.setClient(client);
        ServiceManager.getWorkflowService().save(workflow);

        Project project = ServiceManager.getProjectService().getById(1);

        Converter converter = new Converter("gateway-test1");

        Template template = new Template();
        template.setTitle("Parallel Template");
        converter.convertWorkflowToTemplate(template);
        template.setClient(client);
        template.setDocket(ServiceManager.getDocketService().getById(1));
        template.setRuleset(ServiceManager.getRulesetService().getById(1));
        template.setWorkflow(workflow);
        template.getProjects().add(project);
        ServiceManager.getTemplateService().save(template);

        Process firstProcess = new Process();
        firstProcess.setTitle("Parallel");
        firstProcess.setTemplate(template);

        ProcessGenerator.copyTasks(template, firstProcess);
        firstProcess.getTasks().get(0).setProcessingStatus(TaskStatus.INWORK);
        firstProcess.getTasks().get(0).setProcessingUser(ServiceManager.getUserService().getById(1));
        firstProcess.getTasks().get(1).setProcessingStatus(TaskStatus.LOCKED);
        firstProcess.getTasks().get(2).setProcessingStatus(TaskStatus.LOCKED);
        firstProcess.getTasks().get(3).setProcessingStatus(TaskStatus.LOCKED);
        firstProcess.getTasks().get(4).setProcessingStatus(TaskStatus.LOCKED);

        firstProcess.setProject(project);
        firstProcess.setDocket(template.getDocket());
        firstProcess.setRuleset(template.getRuleset());
        ServiceManager.getProcessService().save(firstProcess);

        Process secondProcess = new Process();
        secondProcess.setTitle("ParallelInWork");
        secondProcess.setTemplate(template);

        ProcessGenerator.copyTasks(template, secondProcess);
        secondProcess.getTasks().get(0).setProcessingStatus(TaskStatus.DONE);
        secondProcess.getTasks().get(1).setProcessingStatus(TaskStatus.INWORK);
        secondProcess.getTasks().get(2).setProcessingStatus(TaskStatus.LOCKED);
        secondProcess.getTasks().get(3).setProcessingStatus(TaskStatus.LOCKED);
        secondProcess.getTasks().get(4).setProcessingStatus(TaskStatus.LOCKED);

        secondProcess.setProject(project);
        secondProcess.setDocket(template.getDocket());
        secondProcess.setRuleset(template.getRuleset());
        ServiceManager.getProcessService().save(secondProcess);

        Process thirdProcess = new Process();
        thirdProcess.setTitle("ParallelInWorkWithBlocking");
        thirdProcess.setTemplate(template);

        ProcessGenerator.copyTasks(template, thirdProcess);
        thirdProcess.getTasks().get(0).setProcessingStatus(TaskStatus.DONE);
        thirdProcess.getTasks().get(1).setProcessingStatus(TaskStatus.INWORK);
        thirdProcess.getTasks().get(2).setProcessingStatus(TaskStatus.INWORK);
        thirdProcess.getTasks().get(3).setProcessingStatus(TaskStatus.LOCKED);
        thirdProcess.getTasks().get(4).setProcessingStatus(TaskStatus.LOCKED);

        thirdProcess.setProject(project);
        thirdProcess.setDocket(template.getDocket());
        thirdProcess.setRuleset(template.getRuleset());
        ServiceManager.getProcessService().save(thirdProcess);

        Process fourthProcess = new Process();
        fourthProcess.setTitle("ParallelInWorkWithNonBlocking");
        fourthProcess.setTemplate(template);

        ProcessGenerator.copyTasks(template, fourthProcess);
        fourthProcess.getTasks().get(0).setProcessingStatus(TaskStatus.DONE);
        fourthProcess.getTasks().get(1).setProcessingStatus(TaskStatus.INWORK);
        fourthProcess.getTasks().get(2).setProcessingStatus(TaskStatus.INWORK);
        fourthProcess.getTasks().get(2).setConcurrent(true);
        fourthProcess.getTasks().get(3).setProcessingStatus(TaskStatus.LOCKED);
        fourthProcess.getTasks().get(3).setConcurrent(true);
        fourthProcess.getTasks().get(4).setProcessingStatus(TaskStatus.LOCKED);

        fourthProcess.setProject(project);
        fourthProcess.setDocket(template.getDocket());
        fourthProcess.setRuleset(template.getRuleset());
        ServiceManager.getProcessService().save(fourthProcess);

        Process fifthProcess = new Process();
        fifthProcess.setTitle("ParallelAlmostFinished");
        secondProcess.setTemplate(template);

        ProcessGenerator.copyTasks(template, fifthProcess);
        fifthProcess.getTasks().get(0).setProcessingStatus(TaskStatus.DONE);
        fifthProcess.getTasks().get(1).setProcessingStatus(TaskStatus.DONE);
        fifthProcess.getTasks().get(2).setProcessingStatus(TaskStatus.DONE);
        fifthProcess.getTasks().get(3).setProcessingStatus(TaskStatus.INWORK);
        fifthProcess.getTasks().get(4).setProcessingStatus(TaskStatus.LOCKED);

        fifthProcess.setProject(project);
        fifthProcess.setDocket(template.getDocket());
        fifthProcess.setRuleset(template.getRuleset());
        ServiceManager.getProcessService().save(fifthProcess);

        Process sixthProcess = new Process();
        sixthProcess.setTitle("ParallelInWorkWithNonBlockingToAssign");
        sixthProcess.setTemplate(template);

        ProcessGenerator.copyTasks(template, sixthProcess);
        sixthProcess.getTasks().get(0).setProcessingStatus(TaskStatus.INWORK);
        sixthProcess.getTasks().get(1).setProcessingStatus(TaskStatus.LOCKED);
        sixthProcess.getTasks().get(1).setConcurrent(true);
        sixthProcess.getTasks().get(2).setProcessingStatus(TaskStatus.LOCKED);
        sixthProcess.getTasks().get(2).setConcurrent(true);
        sixthProcess.getTasks().get(3).setProcessingStatus(TaskStatus.LOCKED);
        sixthProcess.getTasks().get(3).setConcurrent(true);
        sixthProcess.getTasks().get(4).setProcessingStatus(TaskStatus.LOCKED);

        sixthProcess.setProject(project);
        sixthProcess.setDocket(template.getDocket());
        sixthProcess.setRuleset(template.getRuleset());
        ServiceManager.getProcessService().save(sixthProcess);
    }

    private static void insertDataForScriptParallelTasks() throws DAOException, IOException, WorkflowException {
        Workflow workflow = new Workflow("gateway-test5");
        workflow.setStatus(WorkflowStatus.ACTIVE);
        workflow.setClient(ServiceManager.getClientService().getById(1));
        ServiceManager.getWorkflowService().save(workflow);

        Project project = ServiceManager.getProjectService().getById(1);

        Converter converter = new Converter("gateway-test5");

        Template template = new Template();
        template.setTitle("Parallel Script Template");
        converter.convertWorkflowToTemplate(template);
        template.setDocket(ServiceManager.getDocketService().getById(1));
        template.setRuleset(ServiceManager.getRulesetService().getById(1));
        template.setWorkflow(workflow);
        template.getProjects().add(project);
        ServiceManager.getTemplateService().save(template);

        Process firstProcess = new Process();
        firstProcess.setTitle("Script");
        firstProcess.setTemplate(template);

        ProcessGenerator.copyTasks(template, firstProcess);
        firstProcess.getTasks().get(0).setProcessingStatus(TaskStatus.INWORK);
        firstProcess.getTasks().get(0).setProcessingUser(ServiceManager.getUserService().getById(1));
        firstProcess.getTasks().get(1).setProcessingStatus(TaskStatus.LOCKED);
        firstProcess.getTasks().get(2).setProcessingStatus(TaskStatus.LOCKED);
        firstProcess.getTasks().get(3).setProcessingStatus(TaskStatus.LOCKED);
        firstProcess.getTasks().get(4).setProcessingStatus(TaskStatus.LOCKED);

        firstProcess.setProject(project);
        firstProcess.setDocket(template.getDocket());
        firstProcess.setRuleset(template.getRuleset());
        ServiceManager.getProcessService().save(firstProcess);
    }

    /**
     * Clean database after class. Empty all tables, reset id sequences and clear
     * session.
     */
    public static void cleanDatabase() {
        boolean h2 = isH2();
        Session session = HibernateUtil.getSession();
        Transaction transaction = session.beginTransaction();
        session.createNativeQuery("SET FOREIGN_KEY_CHECKS = 0").executeUpdate();

        Set<String> tables = new HashSet<>();
        String query = h2 ? "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES  where TABLE_SCHEMA='PUBLIC'"
                : "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = DATABASE()"
                        + " AND TABLE_TYPE = 'BASE TABLE'";
        List<?> tableResult = session.createNativeQuery(query).getResultList();
        for (Object table : tableResult) {
            tables.add((String) table);
        }

        for (String table : tables) {
            if (h2) {
                session.createNativeQuery("TRUNCATE TABLE `" + table + "`").executeUpdate();
            } else {
                // on MySQL and MariaDB, TRUNCATE drops and recreates the table, which is much slower
                session.createNativeQuery("DELETE FROM `" + table + "`").executeUpdate();
                session.createNativeQuery("ALTER TABLE `" + table + "` AUTO_INCREMENT = 1").executeUpdate();
            }
        }

        if (h2) {
            Set<String> sequences = new HashSet<>();
            query = "SELECT SEQUENCE_NAME FROM INFORMATION_SCHEMA.SEQUENCES WHERE SEQUENCE_SCHEMA='PUBLIC'";
            List<?> sequencesResult = session.createNativeQuery(query).getResultList();
            for (Object test : sequencesResult) {
                sequences.add((String) test);
            }

            for (String sequence : sequences) {
                session.createNativeQuery("ALTER SEQUENCE " + sequence + " RESTART WITH 1").executeUpdate();
            }
        }

        session.createNativeQuery("SET FOREIGN_KEY_CHECKS = 1").executeUpdate();
        session.clear();
        transaction.commit();
    }

    private static void insertRemovableObjects() throws DAOException {
        removableObjectIDs = new HashMap<>();

        Client client = new Client();
        client.setName("Removable client");
        ServiceManager.getClientService().save(client);
        removableObjectIDs.put(ObjectType.CLIENT.name(), client.getId());

        Client assignableClient = ServiceManager.getClientService().getById(1);

        Docket docket = new Docket();
        docket.setTitle("Removable docket");
        docket.setClient(assignableClient);
        ServiceManager.getDocketService().save(docket);
        removableObjectIDs.put(ObjectType.DOCKET.name(), docket.getId());

        Ruleset ruleset = new Ruleset();
        ruleset.setTitle("Removable ruleset");
        ruleset.setClient(assignableClient);
        ServiceManager.getRulesetService().save(ruleset);
        removableObjectIDs.put(ObjectType.RULESET.name(), ruleset.getId());

        User user = new User();
        user.setName("Removable user");
        user.getClients().add(assignableClient);
        ServiceManager.getUserService().save(user);
        removableObjectIDs.put(ObjectType.USER.name(), user.getId());

        Role role = new Role();
        role.setTitle("Removable role");
        role.setClient(assignableClient);
        ServiceManager.getRoleService().save(role);
        removableObjectIDs.put(ObjectType.ROLE.name(), role.getId());

    }

    /**
     * Return HashMap containing ObjectTypes as keys and Integers denoting IDs of
     * removable database objects as values.
     *
     * @return HashMap containing IDs of removable instances of ObjectsTypes
     */
    public static HashMap<String, Integer> getRemovableObjectIDs() {
        if (removableObjectIDs.isEmpty()) {
            try {
                insertRemovableObjects();
            } catch (DAOException e) {
                logger.error("Unable to save removable objects to test database!");
            }
        }
        return removableObjectIDs;
    }

    /**
     * Return GBV ImportConfiguration.
     *
     * @return GBV ImportConfiguration
     * @throws DAOException when GBV ImportConfiguration cannot be loaded from database
     */
    public static ImportConfiguration getGbvImportConfiguration() throws DAOException {
        return ServiceManager.getImportConfigurationService().getById(1);
    }

    /**
     * Return Kalliope ImportConfiguration.
     *
     * @return Kalliope ImportConfiguration
     * @throws DAOException thrown if Kalliope ImportConfiguration cannot be loaded from database
     */
    public static ImportConfiguration getKalliopeImportConfiguration() throws DAOException {
        return ServiceManager.getImportConfigurationService().getById(2);
    }

    /**
     * Return K10Plus ImportConfiguration
     *
     * @return K10Plus ImportConfiguration
     * @throws DAOException thrown if K10Plus ImportConfiguration cannot be loaded from database
     */
    public static ImportConfiguration getK10PlusImportConfiguration() throws DAOException {
        return ServiceManager.getImportConfigurationService().getById(3);
    }

    /**
     * Return Custom type ImportConfiguration.
     * @return Custom type ImportConfiguration
     * @throws DAOException thrown when Custom type ImportConfiguration cannot be loaded from database
     */
    public static ImportConfiguration getCustomTypeImportConfiguration() throws DAOException {
        return ServiceManager.getImportConfigurationService().getById(CUSTOM_CONFIGURATION_ID);
    }

    /**
     * Add process with title 'processTitle' to MockDatabase.
     *
     * @param processTitle title of process
     * @param projectId ID of project to add to new process
     * @param templateId ID of template to add to new process
     * @return new process
     * @throws DAOException when retrieving entities from database fails
     * @throws DAOException when saving new process to database fails
     */
    public static Process addProcess(String processTitle, int projectId, int templateId)
            throws DAOException {
        Project projectOne = ServiceManager.getProjectService().getById(projectId);
        Template template = ServiceManager.getTemplateService().getById(templateId);
        LocalDate localDate = LocalDate.of(2023, 1, 3);
        Process process = new Process();
        process.setTitle(processTitle);
        process.setCreationDate(Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant()));
        process.setSortHelperImages(30);
        process.setDocket(template.getDocket());
        process.setProject(projectOne);
        process.setRuleset(template.getRuleset());
        process.setTemplate(template);
        ServiceManager.getProcessService().save(process);
        return process;
    }

    /**
     * Adds a REST endpoint for a simulated SRU search interface stub server with the given parameters.
     * @param server the stub server to which the REST endpoint is added
     * @param query URL parameter containing query associated with this endpoint
     * @param filePath path to file containing response to be returned by stub server when requesting this endpoint
     * @param format URL parameter containing record schema format associated with this endpoint
     * @param numberOfRecords URL parameter containing maximum number of records associated with this endpoint
     * @throws IOException when reading the response file fails
     */
    public static void addRestEndPointForSru(StubServer server, String query, String filePath, String format,
                                             int startRecord, int numberOfRecords)
            throws IOException {
        try (InputStream inputStream = Files.newInputStream(Paths.get(filePath))) {
            String serverResponse = IOUtils.toString(inputStream, StandardCharsets.UTF_8);
            whenHttp(server)
                    .match(get("/sru"),
                            parameter("operation", "searchRetrieve"),
                            parameter("recordSchema", format),
                            parameter("startRecord", String.valueOf(startRecord)),
                            parameter("maximumRecords", String.valueOf(numberOfRecords)),
                            parameter("query", query))
                    .then(Action.ok(), Action.contentType("text/xml"), Action.stringContent(serverResponse));
        }

    }

    public static void addRestEndPointForSru(StubServer server, String query, String filePath, String format,
                                             int numberOfRecords)
            throws IOException {
        try (InputStream inputStream = Files.newInputStream(Paths.get(filePath))) {
            String serverResponse = IOUtils.toString(inputStream, StandardCharsets.UTF_8);
            whenHttp(server)
                    .match(get("/sru"),
                            parameter("operation", "searchRetrieve"),
                            parameter("recordSchema", format),
                            parameter("maximumRecords", String.valueOf(numberOfRecords)),
                            parameter("query", query))
                    .then(Action.ok(), Action.contentType("text/xml"), Action.stringContent(serverResponse));
        }
    }

    /**
     * Adds a REST endpoint for a simulated CUSTOM search interface stub server with the given parameters.
     * @param server the stub server to which the REST endpoint is added
     * @param filePath path to file containing response to be returned by stub server when requesting this endpoint
     * @param recordId URL parameter containing record ID associated with this endpoint
     * @param customParameterValue URL parameter containing custom URL parameter value associated with this endpoint
     * @throws IOException when reading the response file fails
     */
    public static void addRestEndPointForCustom(StubServer server, String filePath, String recordId,
                                                String customParameterValue)
            throws IOException {
        try (InputStream inputStream = Files.newInputStream(Paths.get(filePath))) {
            String serverResponse = IOUtils.toString(inputStream, StandardCharsets.UTF_8);
            whenHttp(server)
                    .match(get("/custom"),
                            parameter("firstKey", customParameterValue),
                            parameter("id", recordId))
                    .then(Action.ok(), Action.contentType("text/xml"), Action.stringContent(serverResponse));
        }
    }

    /**
     * Add simple template with one task that can be used to create processes.
     *
     * @throws DAOException when loading role or template fails
     */
    public static void insertTestTemplateForCreatingProcesses() throws DAOException {
        Project project = ServiceManager.getProjectService().getById(1);
        Client client = ServiceManager.getClientService().getById(1);

        Ruleset bookRuleset = new Ruleset();
        bookRuleset.setTitle("Book");
        bookRuleset.setFile("simple-book.xml");
        bookRuleset.setOrderMetadataByRuleset(false);
        bookRuleset.setClient(client);
        ServiceManager.getRulesetService().save(bookRuleset);
        int bookRulesetId = bookRuleset.getId();

        Template bookTemplate = new Template();
        bookTemplate.setTitle("Book template");
        bookTemplate.setClient(project.getClient());
        bookTemplate.setDocket(ServiceManager.getDocketService().getById(2));
        bookTemplate.setRuleset(ServiceManager.getRulesetService().getById(bookRulesetId));
        bookTemplate.getProjects().add(project);
        ServiceManager.getTemplateService().save(bookTemplate);
        int bookTemplateId = bookTemplate.getId();

        Role role = ServiceManager.getRoleService().getById(1);
        Task templateTask = new Task();
        templateTask.setTitle("Template task");
        templateTask.setProcessingStatus(TaskStatus.OPEN);
        templateTask.setTemplate(ServiceManager.getTemplateService().getById(bookTemplateId));
        templateTask.getRoles().add(role);
        role.getTasks().add(templateTask);
        ServiceManager.getTaskService().save(templateTask);
    }
}
