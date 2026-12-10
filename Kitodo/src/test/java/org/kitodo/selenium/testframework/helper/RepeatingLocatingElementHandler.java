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

import static org.awaitility.Awaitility.await;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.pagefactory.ElementLocator;

/**
 * Custom implementation of the default Selenium LocatingElementHandler.
 *
 * <p>The default implementation tries to invoke a WebElement method just once. However, there can be
 * instances where a WebElement is already stale before the method can be invoked. In contrast, this
 * implementation tries to invoke the method again for some time in case there are any exceptions.</p>
 *
 * <p>Only exceptions are retried. As soon as an invocation returns, its result is used, no matter how
 * long it took. For example, a click that submits a form returns only after the next page has loaded,
 * which may take longer than the retry period, but the click succeeded and must not be repeated.</p>
 *
 * <p>To keep a test from hanging forever, for example if locating an element never returns, a single
 * invocation including its retries is aborted after {@link #MAX_INVOCATION_TIME}.</p>
 */
public class RepeatingLocatingElementHandler  implements InvocationHandler {

    private static final Logger logger = LogManager.getLogger(RepeatingLocatingElementHandler.class);

    /**
     * How long a failing invocation is retried.
     */
    private static final Duration RETRY_PERIOD = Duration.ofSeconds(5);

    /**
     * How long to wait between two attempts.
     */
    private static final Duration RETRY_INTERVAL = Duration.ofMillis(100);

    /**
     * How long a single invocation may take at most, including its retries, before the test fails.
     */
    private static final Duration MAX_INVOCATION_TIME = Duration.ofSeconds(30);

    private final ElementLocator locator;

    public RepeatingLocatingElementHandler(ElementLocator locator) {
        this.locator = locator;
    }

    /**
     * Invokes a method on a WebElement.
     */
    @Override
    public Object invoke(Object object, Method method, Object[] objects) {
        AtomicReference<Object> result = new AtomicReference<>();
        long retryDeadline = System.nanoTime() + RETRY_PERIOD.toNanos();
        await("invoke method '" + method.getName() + "' on WebElement with locator '" + locator + "'")
            .pollDelay(Duration.ZERO)
            .pollInterval(RETRY_INTERVAL)
            .atMost(MAX_INVOCATION_TIME)
            .ignoreExceptionsMatching(exception -> System.nanoTime() < retryDeadline)
            .until(() -> {
                result.set(findAndInvoke(method, objects));
                return true;
            });
        return result.get();
    }

    private Object findAndInvoke(Method method, Object[] objects) throws Exception {
        logger.trace("invoke method {} on WebElement with locator {}", method.getName(), locator);
        WebElement element;
        try {
            element = locator.findElement();
        } catch (NoSuchElementException e) {
            if ("toString".equals(method.getName())) {
                return "Proxy element for: " + locator;
            }
            throw e;
        }

        if ("getWrappedElement".equals(method.getName())) {
            return element;
        }

        try {
            return method.invoke(element, objects);
        } catch (InvocationTargetException e) {
            // pass on the exception of the WebElement method itself
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw (Exception) e.getCause();
        }
    }
}
