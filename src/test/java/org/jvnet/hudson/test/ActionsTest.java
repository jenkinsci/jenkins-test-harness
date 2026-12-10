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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import hudson.model.FreeStyleProject;
import org.htmlunit.ElementNotFoundException;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlPage;
import org.junit.Rule;
import org.junit.Test;

public class ActionsTest {

    @Rule
    public JenkinsRule j = new JenkinsRule();

    @Test
    public void findsActionsOnJobPage() throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("p");
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.getPage(p);
            assertTrue(Actions.hasAction(page, "Rename"));
            assertFalse(Actions.hasAction(page, "No such action"));
            assertThrows(ElementNotFoundException.class, () -> Actions.clickAction(page, "No such action"));

            HtmlPage rename = Actions.clickAction(wc.getPage(p), "Rename");
            assertThat(rename.getUrl().getPath(), endsWith("/job/p/confirm-rename"));
        }
    }

    @Test
    public void findsActionsInOverflowMenu() throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("p");
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.getPage(p);
            // TODO can be removed after baseline is above https://github.com/jenkinsci/jenkins/pull/27447
            boolean newJobPage = page.querySelector("[data-testid='app-bar-overflow-button']") != null;
            HtmlElement rename = Actions.findAction(page, "Rename");
            assertNotNull(rename);
            boolean inOverflowMenu =
                    rename.getFirstByXPath("ancestor::*[contains(@class, 'jenkins-dropdown')]") != null;
            assertEquals(newJobPage, inOverflowMenu);
        }
    }

    @Test
    public void findsActionsWhileAnotherDropdownIsOpen() throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("p");
        j.buildAndAssertSuccess(p);
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.getPage(p);
            // TODO can be removed after baseline is above https://github.com/jenkinsci/jenkins/pull/27447
            assumeTrue(page.querySelector("[data-testid='app-bar-overflow-button']") != null);
            // open the menu of the build in the build history
            HtmlElement buildMenu =
                    page.querySelector("button.jenkins-jumplist-link:not([data-testid='app-bar-overflow-button'])");
            assertNotNull(buildMenu);
            buildMenu.mouseOver();
            buildMenu.focus();
            buildMenu.click();
            wc.waitForBackgroundJavaScript(2000);
            assertNotNull(page.querySelector(".jenkins-dropdown .jenkins-dropdown__item"));

            assertTrue(Actions.hasAction(page, "Rename"));
            // the overflow menu is open now, so it is closed and opened again
            assertTrue(Actions.hasAction(page, "Rename"));
            assertFalse(Actions.hasAction(page, "No such action"));
        }
    }
}
