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

package org.kitodo.selenium.testframework.pages;

import static org.awaitility.Awaitility.await;
import static org.kitodo.selenium.testframework.Browser.getTableDataByColumn;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.kitodo.selenium.testframework.Browser;
import org.kitodo.selenium.testframework.Pages;
import org.kitodo.selenium.testframework.enums.TabIndex;
import org.openqa.selenium.By;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.FindBy;

public class SystemPage extends Page<SystemPage> {

    @SuppressWarnings(UNUSED)
    @FindBy(id = "systemTabView")
    private WebElement systemTabView;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "systemTabView:derivationForm:derivationRows:0:rebuildAll_button")
    private WebElement rebuildAllDerivationProcessDataButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "systemTabView:migrationForm:aggregatedTasksTable")
    private WebElement aggregatedTasksTable;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "systemTabView:migrationForm:migrateWorkflows")
    private WebElement startWorkflowMigrationButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "systemTabView:migrationForm:migrateProject")
    private WebElement migrateSelectedProjectsButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "confirmWorkflowForm:createNewWorkflow")
    private WebElement createNewWorkflowButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "createTemplatesTable:0:createNewTemplateForm:createNewTemplate")
    private WebElement createNewTemplateButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "createTemplatesTable:0:createNewTemplateForm:templateTitle")
    private WebElement templateTitleInput;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "closeForm:close")
    private WebElement closePopupButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "systemTabView:migrationForm:migrateLdapManagerPasswords")
    private WebElement startLdapManagerPasswordMigrationButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "systemTabView:migrationForm:startLdapManagerPasswordMigration")
    private WebElement confirmLdapManagerPasswordMigration;


    public SystemPage() {
        super("pages/system");
    }

    /**
     * Goes to system page.
     *
     * @return The system page.
     */
    @Override
    public SystemPage goTo() throws Exception {
        Pages.getTopNavigation().gotoSystem();
        await("Wait for execution of link click").pollDelay(Browser.getDelayMinAfterLinkClick(), TimeUnit.MILLISECONDS)
                .atMost(Browser.getDelayMaxAfterLinkClick(), TimeUnit.MILLISECONDS).ignoreExceptions()
                .until(this::isAt);
        return this;
    }

    /**
     * Clicks on "rebuild all" for the derivation data of the processes and confirms
     * the dialog.
     */
    public void rebuildAllDerivationProcessData() throws Exception {
        switchToTabByIndex(TabIndex.DERIVATION.getIndex(), systemTabView);
        await("Wait for rebuild all button").atMost(20, TimeUnit.SECONDS).ignoreExceptions()
                .until(() -> isButtonClicked.test(rebuildAllDerivationProcessDataButton));
        WebElement yesButton = Browser.getDriver().findElement(By.id("yesButton"));
        await("Wait for confirmation dialog").atMost(5, TimeUnit.SECONDS).ignoreExceptions()
                .until(() -> isButtonClicked.test(yesButton));
    }

    /**
     * Returns whether the derivation data tab shows the derivation data of the
     * processes as complete: progress 100% and the success icon.
     *
     * @return whether the derivation data is shown as complete
     */
    public boolean isDerivationProcessDataShownAsComplete() {
        WebElement table = Browser.getDriver().findElement(By.id("derivationTable"));
        return "100%".equals(table.findElement(By.className("ui-progressbar-label")).getText())
                && !table.findElements(By.cssSelector("img[alt='success']")).isEmpty();
    }

    public void startWorkflowMigration() throws Exception {
        switchToTabByIndex(TabIndex.MIGRATION.getIndex(), systemTabView);
        startWorkflowMigrationButton.click();
    }

    public WorkflowEditPage createNewWorkflow()
            throws ReflectiveOperationException {
        WebElement element = Browser.getDriver()
                .findElement(By.xpath(
                    "//*[@id=\"systemTabView:migrationForm:aggregatedTasksTable:1:createWorkflowActionButton\"]"));
        element.click();
        clickButtonAndWaitForRedirect(createNewWorkflowButton, Pages.getWorkflowEditPage().getUrl());
        return Pages.getWorkflowEditPage();
    }

    public void selectProjects() {
        Browser.getDriver().findElements(By.className("ui-chkbox")).get(0).click();
        Browser.getDriver().findElements(By.className("ui-chkbox")).get(2).click();

        migrateSelectedProjectsButton.click();
    }

    public String getAggregatedTasks(int rowIndex) {
        List<String> tableDataByColumn = getTableDataByColumn(aggregatedTasksTable, 0);
        return tableDataByColumn.get(rowIndex);
    }

    public void createNewTemplateFromPopup(String title) {
        templateTitleInput.sendKeys(title);
        createNewTemplateButton.click();
        closePopupButton.click();
    }

    /**
     * Start the ldap manager password migration by clicking both the migration and confirm buttons.
     */
    public void startLdapManagerPasswordMigration() throws Exception {
        switchToTabByIndex(TabIndex.MIGRATION.getIndex(), systemTabView);

        await().atMost(5, TimeUnit.SECONDS).pollInterval(100, TimeUnit.MILLISECONDS).ignoreExceptions()
                .until(() -> startLdapManagerPasswordMigrationButton.isDisplayed());

        startLdapManagerPasswordMigrationButton.click();

        await().atMost(5, TimeUnit.SECONDS).pollInterval(100, TimeUnit.MILLISECONDS).ignoreExceptions()
                .until(() -> confirmLdapManagerPasswordMigration.isDisplayed());

        confirmLdapManagerPasswordMigration.click();
    }
}
