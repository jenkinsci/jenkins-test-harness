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
import hudson.model.RootAction;
import hudson.model.UnprotectedRootAction;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.htmlunit.ElementNotFoundException;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlPage;
import org.junit.Rule;
import org.junit.Test;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.verb.POST;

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

    @Test
    public void clickActionWaitsForJavaScriptPost() throws Exception {
        j.jenkins.setCrumbIssuer(null);
        PostingAction action = j.jenkins.getExtensionList(RootAction.class).get(PostingAction.class);
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo(action.getUrlName());

            HtmlPage result = Actions.clickAction(page, "Run it");
            assertEquals(1, action.runs.get());
            assertThat(result.getUrl().getPath(), endsWith("/" + action.getUrlName() + "/done"));
        }
    }

    /**
     * A page with a button that POSTs from JavaScript and then loads another page, like menu items that require POST.
     */
    @TestExtension("clickActionWaitsForJavaScriptPost")
    public static class PostingAction implements UnprotectedRootAction {
        final AtomicInteger runs = new AtomicInteger();

        @Override
        public String getUrlName() {
            return "posting";
        }

        @Override
        public String getDisplayName() {
            return null;
        }

        @Override
        public String getIconFileName() {
            return null;
        }

        public HttpResponse doIndex() {
            return HttpResponses.literalHtml(
                    "<html><body><button type='button' id='run'>Run it</button><script src='script'></script></body></html>");
        }

        // Served separately, as the Content-Security-Policy that Jenkins sets in tests blocks inline scripts
        public void doScript(StaplerResponse2 rsp) throws IOException {
            rsp.setContentType("text/javascript");
            rsp.getWriter()
                    .print("document.getElementById('run').addEventListener('click', function () {"
                            + " fetch('run', {method: 'post'}).then(function () { window.location.href = 'done'; });"
                            + "});");
        }

        @POST
        public HttpResponse doRun() {
            runs.incrementAndGet();
            return HttpResponses.ok();
        }

        public HttpResponse doDone() {
            return HttpResponses.literalHtml("<html><body>Done</body></html>");
        }
    }
}
