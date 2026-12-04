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

package org.kitodo.selenium.testframework.helper;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.LifecycleMethodExecutionExceptionHandler;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;
import org.kitodo.selenium.testframework.Browser;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;

/**
 * JUnit extension that saves a screenshot of the current browser window as
 * soon as a test fails.
 *
 * <p>The screenshot is taken before any teardown method runs (e.g., a logout in {@code @AfterEach}),
 * so it shows the browser at the moment of the failure and not after logout.
 *
 * <p>Exceptions are passed on unchanged.
 */
public class ScreenshotOnFailureExtension implements TestExecutionExceptionHandler, LifecycleMethodExecutionExceptionHandler {

    private static final Logger logger = LogManager.getLogger(ScreenshotOnFailureExtension.class);

    public static final String SCREENSHOT_DIRECTORY = System.getenv()
            .getOrDefault("SELENIUM_SCREENSHOT_DIRECTORY", "target/selenium-screenshots");

    @Override
    public void handleTestExecutionException(ExtensionContext context, Throwable throwable) throws Throwable {
        takeScreenshot(context, null);
        throw throwable;
    }

    @Override
    public void handleBeforeAllMethodExecutionException(ExtensionContext context, Throwable throwable)
            throws Throwable {
        takeScreenshot(context, "beforeAll");
        throw throwable;
    }

    @Override
    public void handleBeforeEachMethodExecutionException(ExtensionContext context, Throwable throwable)
            throws Throwable {
        takeScreenshot(context, "beforeEach");
        throw throwable;
    }

    @Override
    public void handleAfterEachMethodExecutionException(ExtensionContext context, Throwable throwable)
            throws Throwable {
        takeScreenshot(context, "afterEach");
        throw throwable;
    }

    @Override
    public void handleAfterAllMethodExecutionException(ExtensionContext context, Throwable throwable)
            throws Throwable {
        takeScreenshot(context, "afterAll");
        throw throwable;
    }

    /**
     * Saves a screenshot of the current browser window. Never throws, so that
     * the original failure is always reported.
     *
     * @param context
     *            the current extension context
     * @param phase
     *            the lifecycle phase that failed, added to the file name, or
     *            {@code null} if the test method itself failed
     */
    private void takeScreenshot(ExtensionContext context, String phase) {
        String className = context.getRequiredTestClass().getSimpleName();
        String methodName = context.getTestMethod().map(Method::getName).orElse("class");

        try {
            WebDriver driver = Browser.getDriver();
            if (!(driver instanceof TakesScreenshot takesScreenshot)) {
                logger.warn("cannot take screenshot with driver that doesn't support screenshots: {}", driver);
                return;
            }

            Path directory = Path.of(SCREENSHOT_DIRECTORY).toAbsolutePath().normalize();
            String suffix = Objects.isNull(phase) ? "" : "-" + phase;
            Path filepath = directory.resolve(String.format("%s-%s%s-%d.png", className, methodName, suffix, System.currentTimeMillis()));

            logger.debug("generating selenium screenshot at {} for failed test case {}#{}", filepath, className, methodName);
            byte[] screenshot = takesScreenshot.getScreenshotAs(OutputType.BYTES);
            
            Files.createDirectories(directory);
            Files.write(filepath, screenshot);
        } catch (IOException | RuntimeException e) {
            logger.error("error saving screenshot after failure of {}#{}", className, methodName, e);
        }
    }
}
