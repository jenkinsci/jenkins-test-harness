/*
 * The MIT License
 *
 * Copyright 2020 CloudBees, Inc.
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

package org.jvnet.hudson.test.fixtures;

import java.io.File;
import java.lang.annotation.Annotation;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TemporaryDirectoryAllocator;
import org.jvnet.hudson.test.WithoutJenkins;
import org.jvnet.hudson.test.recipes.WithTimeout;

/**
 * {@link JenkinsRule} derivative which allows Jenkins to be restarted in the middle of a test.
 * It also supports running test code before, between, or after Jenkins sessions,
 * whereas a test method using {@link JenkinsRule} directly will only run after Jenkins has started and must complete before Jenkins terminates.
 * Usage: <pre>{@code
 * private static final JenkinsSessionFixture FIXTURE = new JenkinsSessionFixture();
 *
 * public void method() {
 *     try {
 *         FIXTURE.setUp([…]);
 *         FIXTURE.then(() -> […]);
 *     } finally {
 *         FIXTURE.tearDown();
 *     }
 * }
 * }</pre>
 *
 * @see JenkinsRule
 * @see org.jvnet.hudson.test.junit.jupiter.JenkinsSessionExtension
 * @see org.jvnet.hudson.test.JenkinsSessionRule
 */
public class JenkinsSessionFixture {

    private static final Logger LOGGER = Logger.getLogger(JenkinsSessionFixture.class.getName());

    private final TemporaryDirectoryAllocator tmp = new TemporaryDirectoryAllocator();

    /**
     * JENKINS_HOME needs to survive restarts, so we allocate our own.
     */
    private File home;

    /**
     * TCP/IP port that the server is listening on.
     * Like the home directory, this will be consistent across restarts.
     */
    private int port;

    private Description description;

    /**
     * Get the Jenkins home directory, which is consistent across restarts.
     */
    public File getHome() {
        if (home == null) {
            throw new IllegalStateException("JENKINS_HOME has not been allocated yet");
        }
        return home;
    }

    public void setUp(String className, String name, Annotation... annotations) {
        this.description = Description.createTestDescription(className, name, annotations);
        try {
            home = tmp.allocate();
        } catch (Exception x) {
            LOGGER.log(Level.WARNING, null, x);
        }
    }

    public void tearDown() {
        try {
            tmp.dispose();
        } catch (Exception x) {
            LOGGER.log(Level.WARNING, null, x);
        }
    }

    /**
     * One step to run, intended to be a SAM for lambdas with {@link #then}.
     */
    @FunctionalInterface
    public interface Step {
        void run(JenkinsRule r) throws Throwable;
    }

    /**
     * Run one Jenkins session and shut down.
     *
     * @throws RuntimeException if the step or Jenkins lifecycle fails with an unchecked exception,
     *     or wrapping any checked exception or custom {@link Throwable} (with the original as cause)
     */
    public void then(Step s) {
        if (description == null) {
            throw new IllegalStateException("JenkinsSessionFixture must be initialized via #setUp");
        }
        CustomJenkinsRule r = new CustomJenkinsRule(home, port);
        WithTimeout withTimeout = description.getAnnotation(WithTimeout.class);
        int testTimeout = withTimeout != null ? withTimeout.value() : r.timeout;
        boolean sameThread = description.getAnnotation(WithoutJenkins.class) != null || testTimeout <= 0;
        try {
            r.apply(
                            new Statement() {
                                @Override
                                public void evaluate() throws Throwable {
                                    port = r.getPort();
                                    s.run(r);
                                }
                            },
                            description)
                    .evaluate();
        } catch (InterruptedException e) {
            if (sameThread) {
                Thread.currentThread().interrupt();
            }
            throw ExceptionPropagation.propagate(e);
        } catch (Throwable t) {
            throw ExceptionPropagation.propagate(t);
        }
    }

    private static final class CustomJenkinsRule extends JenkinsRule {
        CustomJenkinsRule(File home, int port) {
            with(() -> home);
            localPort = port;
        }

        int getPort() {
            return localPort;
        }
    }
}
