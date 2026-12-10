/*
 * The MIT License
 *
 * Copyright (c) 2026, Jan Faracik
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package org.jvnet.hudson.test;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.htmlunit.ElementNotFoundException;
import org.htmlunit.Page;
import org.htmlunit.WebClientUtil;
import org.htmlunit.html.DomNode;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlPage;

/**
 * Finds and clicks the actions shown on a page, such as a job page, whether they are rendered in the side panel, in
 * the app bar or in the app bar's overflow ("More actions") menu.
 */
public final class Actions {

    private static final String OVERFLOW_BUTTON = "[data-testid='app-bar-overflow-button']";

    private static final String DROPDOWN = ".jenkins-dropdown";

    /**
     * Matches a label element of a link or button, as side panel and menu items also contain icons, descriptions or
     * badges.
     */
    private static final String LABEL_XPATH =
            ".//*[contains(concat(' ', normalize-space(@class), ' '), ' task-link-text ')"
                    + " or contains(concat(' ', normalize-space(@class), ' '), ' jenkins-dropdown__item__label ')]"
                    + "[normalize-space(.)=%1$s]";

    private static final String ACTION_XPATH = ".//a[@href][@id=%1$s or normalize-space(.)=%1$s or @title=%1$s"
            + " or .//img[@alt=%1$s] or " + LABEL_XPATH + "]"
            + " | .//button[@id=%1$s or @value=%1$s or normalize-space(.)=%1$s or @title=%1$s or " + LABEL_XPATH
            + "]";

    private static final long MENU_TIMEOUT_MS = 10_000;

    private static final long MENU_POLL_MS = 100;

    private static final long MENU_CLOSE_TIMEOUT_MS = 1_000;

    private Actions() {}

    /**
     * Finds the action with the given label: a visible link or button on the page (side panel or app bar), otherwise
     * the item in the app bar's overflow menu.
     *
     * @param page the page
     * @param label the label of the action
     * @return the link or button, or {@code null} if the page has no such action
     * @throws IOException if the overflow menu could not be opened
     */
    @CheckForNull
    public static HtmlElement findAction(@NonNull HtmlPage page, @NonNull String label) throws IOException {
        for (HtmlElement action : findAll(page, label)) {
            if (action.isDisplayed()) {
                return action;
            }
        }
        return findAppBarMenuItem(page, label);
    }

    /**
     * Checks whether the page shows the action with the given label.
     *
     * @param page the page
     * @param label the label of the action
     * @return whether the page has the action
     * @throws IOException if the overflow menu could not be opened
     * @see #findAction(HtmlPage, String)
     */
    public static boolean hasAction(@NonNull HtmlPage page, @NonNull String label) throws IOException {
        return findAction(page, label) != null;
    }

    /**
     * Clicks the action with the given label.
     *
     * @param page the page
     * @param label the label of the action
     * @return the page loaded by clicking the action
     * @throws IOException if the overflow menu could not be opened or the action failed
     * @throws ElementNotFoundException if the page has no such action
     * @see #findAction(HtmlPage, String)
     */
    public static <P extends Page> P clickAction(@NonNull HtmlPage page, @NonNull String label) throws IOException {
        return click(findAction(page, label), label);
    }

    /**
     * Opens the app bar's overflow menu and finds the item with the given label.
     *
     * @return the menu item, or {@code null} if the page has no overflow menu or the menu has no such item
     */
    @CheckForNull
    private static HtmlElement findAppBarMenuItem(HtmlPage page, String label) throws IOException {
        DomNode menu = openOverflowMenu(page);
        if (menu == null) {
            return null;
        }
        List<HtmlElement> items = findAll(menu, label);
        return items.isEmpty() ? null : items.get(0);
    }

    /**
     * Opens the overflow menu, if not already open, and waits for its items to load.
     *
     * @return the menu, or {@code null} if the page has no overflow menu or it did not load in time
     */
    /**
     * Opens the overflow menu and waits for its items to load.
     * <p>
     * Dropdowns are appended to the page body rather than to their button, so the overflow menu is told apart from
     * any other open dropdown by being the one that appears when the button is clicked.
     *
     * @return the menu, or {@code null} if the page has no overflow menu or it did not load in time
     */
    @CheckForNull
    private static DomNode openOverflowMenu(HtmlPage page) throws IOException {
        HtmlElement button = page.querySelector(OVERFLOW_BUTTON);
        if (button == null) {
            return null;
        }
        if ("true".equals(button.getAttribute("aria-expanded"))) {
            // Close the menu first, so that it is added to the page again when reopened
            button.click();
            page.getWebClient().waitForBackgroundJavaScript(MENU_CLOSE_TIMEOUT_MS);
        }
        Set<DomNode> existing = Collections.newSetFromMap(new IdentityHashMap<>());
        existing.addAll(page.querySelectorAll(DROPDOWN));
        // The menu items are fetched when the button gains focus, and shown when it is clicked
        button.focus();
        button.click();
        long deadline = System.currentTimeMillis() + MENU_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            for (DomNode menu : page.querySelectorAll(DROPDOWN)) {
                // The dropdown is only added once its items have loaded, and then always has content, even if empty
                if (!existing.contains(menu) && menu.hasChildNodes()) {
                    return menu;
                }
            }
            page.getWebClient().waitForBackgroundJavaScript(MENU_POLL_MS);
        }
        return null;
    }

    private static List<HtmlElement> findAll(DomNode node, String label) {
        return node.getByXPath(String.format(ACTION_XPATH, xpathLiteral(label)));
    }

    @SuppressWarnings("unchecked")
    private static <P extends Page> P click(@CheckForNull HtmlElement action, String label) throws IOException {
        if (action == null) {
            throw new ElementNotFoundException("a|button", "label", label);
        }
        HtmlPage page = (HtmlPage) action.getPage();
        Page result = action.click();
        WebClientUtil.waitForJSExec(page.getWebClient());
        if (result == page) {
            // The action ran from JavaScript, such as a POST, which loads a page once it has completed
            result = page.getEnclosingWindow().getEnclosedPage();
        }
        return (P) result;
    }

    private static String xpathLiteral(String value) {
        if (!value.contains("'")) {
            return "'" + value + "'";
        }
        if (!value.contains("\"")) {
            return '"' + value + '"';
        }
        return "concat('" + value.replace("'", "', \"'\", '") + "')";
    }
}
