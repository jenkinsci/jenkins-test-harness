/*
 * The MIT License
 *
 * Copyright 2026 Jenkins project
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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import hudson.ExtensionList;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.Executor;
import hudson.model.ExecutorListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Label;
import hudson.model.Queue;
import hudson.model.queue.AbstractQueueTask;
import hudson.model.queue.QueueTaskFuture;
import hudson.model.queue.SubTask;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import org.junit.Rule;
import org.junit.Test;

public class RemainingActivityListenerTest {

    @Rule
    public JenkinsRule r = new JenkinsRule();

    @Rule
    public LoggerRule logging = new LoggerRule()
            .record(RemainingActivityListener.class, Level.WARNING)
            .capture(10);

    private static CountDownLatch enteredTaskCompleted;
    private static CountDownLatch releaseTaskCompleted;

    @TestExtension({
        "completedBuildStillFinishingInExecutorDoesNotTriggerWarning",
        "completedBuildWithDeferredAsyncExecutorRemovalDoesNotTriggerWarning",
        "waitModeDoesNotSkipExecutorStillInTaskCompleted"
    })
    public static final class BlockingExecutorListener implements ExecutorListener {
        private static final AtomicReference<Executor> lastExecutor = new AtomicReference<>();

        @Override
        public void taskCompleted(Executor executor, Queue.Task task, long durationMS) {
            lastExecutor.set(executor);
            if (enteredTaskCompleted != null) {
                enteredTaskCompleted.countDown();
            }
            if (releaseTaskCompleted != null) {
                try {
                    releaseTaskCompleted.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    @Test
    public void completedBuildStillFinishingInExecutorDoesNotTriggerWarning() throws Exception {
        enteredTaskCompleted = new CountDownLatch(1);
        releaseTaskCompleted = new CountDownLatch(1);
        try {
            FreeStyleProject p = r.createFreeStyleProject();
            r.buildAndAssertSuccess(p);
            assertTrue(
                    "Expected ExecutorListener.taskCompleted to be entered",
                    enteredTaskCompleted.await(30, TimeUnit.SECONDS));

            ExtensionList.lookupSingleton(RemainingActivityListener.class).onTearDown();

            assertThat(
                    "Completed build still in Executor#finish1/finish2 must not trigger false-positive warning",
                    logging.getMessages(),
                    empty());
        } finally {
            releaseTaskCompleted.countDown();
            r.waitUntilNoActivity();
            enteredTaskCompleted = null;
            releaseTaskCompleted = null;
        }
    }

    @Test
    public void completedBuildWithDeferredAsyncExecutorRemovalDoesNotTriggerWarning() throws Exception {
        enteredTaskCompleted = new CountDownLatch(1);
        releaseTaskCompleted = new CountDownLatch(1);
        BlockingExecutorListener.lastExecutor.set(null);
        CountDownLatch queueLockAcquired = new CountDownLatch(1);
        CountDownLatch releaseQueueLock = new CountDownLatch(1);

        Thread queueLockHolder = new Thread(
                () -> Queue.withLock(() -> {
                    queueLockAcquired.countDown();
                    try {
                        releaseQueueLock.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }),
                "queue-lock-holder");

        try {
            FreeStyleProject p = r.createFreeStyleProject();
            r.buildAndAssertSuccess(p);
            assertTrue(
                    "Expected ExecutorListener.taskCompleted to be entered",
                    enteredTaskCompleted.await(30, TimeUnit.SECONDS));

            // Acquire Queue lock before Executor#finish2 calls Computer#removeExecutor,
            // forcing Queue.tryWithLock(task) to fail and defer removal onto threadPoolForRemoting.
            queueLockHolder.start();
            assertTrue(
                    "Expected background thread to acquire Queue lock", queueLockAcquired.await(30, TimeUnit.SECONDS));

            releaseTaskCompleted.countDown();

            Executor executor = BlockingExecutorListener.lastExecutor.get();
            assertNotNull(executor);
            executor.join(30_000);
            assertFalse("Expected Executor thread to have finished", executor.isAlive());
            assertTrue(
                    "Expected executor to still be pending async removal from Computer",
                    r.jenkins.toComputer().getAllExecutors().contains(executor));

            ExtensionList.lookupSingleton(RemainingActivityListener.class).onTearDown();

            assertThat(
                    "Completed build whose executor removal was deferred asynchronously must not trigger false-positive warning",
                    logging.getMessages(),
                    empty());
        } finally {
            releaseTaskCompleted.countDown();
            releaseQueueLock.countDown();
            queueLockHolder.join(30_000);
            r.waitUntilNoActivity();
            enteredTaskCompleted = null;
            releaseTaskCompleted = null;
        }
    }

    @Test
    public void genuinelyRunningBuildTriggersWarning() throws Exception {
        CountDownLatch buildStarted = new CountDownLatch(1);
        CountDownLatch allowBuildFinish = new CountDownLatch(1);

        FreeStyleProject p = r.createFreeStyleProject();
        p.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                    throws InterruptedException {
                buildStarted.countDown();
                return allowBuildFinish.await(30, TimeUnit.SECONDS);
            }
        });

        QueueTaskFuture<FreeStyleBuild> future = p.scheduleBuild2(0);
        assertNotNull(future);
        try {
            assertTrue("Expected build to start", buildStarted.await(30, TimeUnit.SECONDS));

            ExtensionList.lookupSingleton(RemainingActivityListener.class).onTearDown();

            assertThat(logging, LoggerRule.recorded(Level.WARNING, containsString("still seems to be running")));
        } finally {
            allowBuildFinish.countDown();
            r.assertBuildStatusSuccess(future);
            r.waitUntilNoActivity();
        }
    }

    @Test
    public void queuedItemTriggersWarning() throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.setAssignedLabel(Label.get("nonexistent-label-for-test"));
        QueueTaskFuture<FreeStyleBuild> future = p.scheduleBuild2(0);
        assertNotNull(future);
        try {
            ExtensionList.lookupSingleton(RemainingActivityListener.class).onTearDown();

            assertThat(logging, LoggerRule.recorded(Level.WARNING, containsString("is still scheduled")));
        } finally {
            Queue.getInstance().cancel(p);
            r.waitUntilNoActivity();
        }
    }

    @Test
    public void waitModeDoesNotSkipExecutorStillInTaskCompleted() throws Exception {
        enteredTaskCompleted = new CountDownLatch(1);
        releaseTaskCompleted = new CountDownLatch(1);
        try {
            FreeStyleProject p = r.createFreeStyleProject();
            r.buildAndAssertSuccess(p);
            assertTrue(
                    "Expected ExecutorListener.taskCompleted to be entered",
                    enteredTaskCompleted.await(30, TimeUnit.SECONDS));

            assertNull(
                    "Non-wait mode should skip completed main work unit during taskCompleted",
                    RemainingActivityListener.problem(false));
            String waitProblem = RemainingActivityListener.problem(true);
            assertNotNull("Wait mode must not skip executor while taskCompleted is still running", waitProblem);
            assertThat(waitProblem, containsString("still seems to be running"));

            releaseTaskCompleted.countDown();
            r.waitUntilNoActivity();
            assertNull(
                    "Wait mode should report no problem once taskCompleted and executor removal finish",
                    RemainingActivityListener.problem(true));
        } finally {
            releaseTaskCompleted.countDown();
            r.waitUntilNoActivity();
            enteredTaskCompleted = null;
            releaseTaskCompleted = null;
        }
    }

    @Test
    public void abortedMainTaskDoesNotSkipStillRunningSecondarySubTask() throws Exception {
        CountDownLatch secondaryStarted = new CountDownLatch(1);
        CountDownLatch allowSecondaryExit = new CountDownLatch(1);

        AbstractQueueTask multiSubTask = new AbstractQueueTask() {
            private final SubTask secondary = new SubTask() {
                @Override
                public String getDisplayName() {
                    return "secondary-subtask";
                }

                @Override
                public Queue.Task getOwnerTask() {
                    return ownerTask();
                }

                @Override
                public Queue.Executable createExecutable() {
                    return new Queue.Executable() {
                        @Override
                        public SubTask getParent() {
                            return secondary;
                        }

                        @Override
                        public void run() {
                            secondaryStarted.countDown();
                            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                            while (allowSecondaryExit.getCount() > 0 && System.nanoTime() < deadline) {
                                try {
                                    allowSecondaryExit.await(1, TimeUnit.SECONDS);
                                } catch (InterruptedException ignored) {
                                    // Simulate sibling executor still cleaning up after WorkUnitContext#abort
                                    // interrupt.
                                }
                            }
                        }

                        @Override
                        public String toString() {
                            return "secondary-executable";
                        }
                    };
                }
            };

            private Queue.Task ownerTask() {
                return this;
            }

            @Override
            public String getName() {
                return "aborted-main-task";
            }

            @Override
            public String getFullDisplayName() {
                return "aborted-main-task";
            }

            @Override
            public String getDisplayName() {
                return "aborted-main-task";
            }

            @Override
            public String getUrl() {
                return "aborted-main-task/";
            }

            @Override
            public Collection<? extends SubTask> getSubTasks() {
                return List.of(this, secondary);
            }

            @Override
            public Queue.Executable createExecutable() {
                return new Queue.Executable() {
                    @Override
                    public SubTask getParent() {
                        return ownerTask();
                    }

                    @Override
                    public void run() {
                        try {
                            assertTrue(
                                    "Expected secondary subtask to start",
                                    secondaryStarted.await(30, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        throw new RuntimeException("simulated main task failure");
                    }

                    @Override
                    public String toString() {
                        return "main-executable";
                    }
                };
            }
        };

        Queue.WaitingItem item = Queue.getInstance().schedule2(multiSubTask, 0).getCreateItem();
        assertNotNull(item);
        QueueTaskFuture<Queue.Executable> future = item.getFuture();
        assertNotNull(future);
        try {
            assertThrows(ExecutionException.class, () -> future.get(30, TimeUnit.SECONDS));
            assertTrue("Shared WorkUnitContext.future should be done after main abort", future.isDone());

            ExtensionList.lookupSingleton(RemainingActivityListener.class).onTearDown();

            assertThat(logging, LoggerRule.recorded(Level.WARNING, containsString("secondary-executable")));
        } finally {
            allowSecondaryExit.countDown();
            r.waitUntilNoActivity();
        }
    }
}
