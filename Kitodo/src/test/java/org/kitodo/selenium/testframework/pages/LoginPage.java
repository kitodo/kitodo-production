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

import java.util.concurrent.TimeUnit;

import org.kitodo.MockDatabase;
import org.kitodo.data.database.beans.User;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.selenium.testframework.Browser;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.FindBy;

public class LoginPage extends Page<LoginPage> {

    private static final String VIEW_ID = "/pages/login.xhtml";

    @SuppressWarnings(UNUSED)
    @FindBy(id = "login")
    private WebElement loginButton;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "username")
    private WebElement usernameInput;

    @SuppressWarnings(UNUSED)
    @FindBy(id = "password")
    private WebElement passwordInput;

    public LoginPage() {
        super("pages/login");
    }

    /**
     * Goes to login page.
     *
     * @return The login page.
     */
    @Override
    public LoginPage goTo() {
        Browser.goTo(this.getUrl());
        return this;
    }

    /**
     * Enter user name and password into the login form and submit it for login.
     * 
     * @param user the user name
     * @param password the cleartext password 
     */
    public void performLogin(User user, String password) {
        submitLogin(user, password);
        Browser.waitForPageOtherThan(VIEW_ID);
    }

    /**
     * Enter user name and password into the login form and submit it for login, without waiting for the result. Use
     * this for logins that are expected to fail.
     *
     * @param user the user name
     * @param password the cleartext password
     */
    public void submitLogin(User user, String password) {
        // wait until all processes that were added during database initialization are indexed
        await().ignoreExceptions().pollInterval(100, TimeUnit.MILLISECONDS).atMost(5, TimeUnit.SECONDS)
            .until(() -> !ServiceManager.getIndexingService().isIndexCorrupted());

        usernameInput.clear();
        usernameInput.sendKeys(user.getLogin());

        passwordInput.clear();
        passwordInput.sendKeys(password);

        loginButton.click();
    }

    /**
     * Login as admin user "kowal".
     * 
     * @throws DAOException in case user details can not be retrieved from the database
     */
    public void performLoginAsAdmin() throws DAOException {
        performLogin(ServiceManager.getUserService().getById(1), MockDatabase.DEFAULT_USER_PASSWORD);
    }
}
