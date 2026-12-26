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
import hudson.model.queue.WorkUnitContext;
import hudson.slaves.DumbSlave;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import jenkins.model.queue.AsynchronousExecution;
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
        "stuckTaskCompletedCallbackPastTimeoutTriggersWarning",
        "rescanDetectsNewBuildStartedWhileWaitingForTaskCompleted",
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
        AtomicReference<Throwable> tearDownError = new AtomicReference<>();
        Thread tearDownThread = new Thread(
                () -> {
                    try {
                        assertNull(
                                "Expected no remaining activity after taskCompleted completes",
                                RemainingActivityListener.problem(false, 30_000L));
                    } catch (Throwable t) {
                        tearDownError.set(t);
                    }
                },
                "remaining-activity-teardown");
        try {
            FreeStyleProject p = r.createFreeStyleProject();
            r.buildAndAssertSuccess(p);
            assertTrue(
                    "Expected ExecutorListener.taskCompleted to be entered",
                    enteredTaskCompleted.await(30, TimeUnit.SECONDS));

            tearDownThread.start();
            assertTrue(
                    "Expected problem() to wait for Executor#finish1 while taskCompleted is still running",
                    awaitStackFrame(tearDownThread, RemainingActivityListener.class.getName(), "awaitFinish1"));
            assertTrue("Expected problem() to still be waiting on taskCompleted", tearDownThread.isAlive());

            releaseTaskCompleted.countDown();
            tearDownThread.join(30_000);
            assertFalse("Expected problem() to finish once taskCompleted completes", tearDownThread.isAlive());
            assertNull("Unexpected error from problem()", tearDownError.get());
        } finally {
            releaseTaskCompleted.countDown();
            tearDownThread.join(30_000);
            r.waitUntilNoActivity();
            enteredTaskCompleted = null;
            releaseTaskCompleted = null;
        }
    }

    @Test
    public void rescanDetectsNewBuildStartedWhileWaitingForTaskCompleted() throws Exception {
        enteredTaskCompleted = new CountDownLatch(1);
        releaseTaskCompleted = new CountDownLatch(1);
        CountDownLatch secondBuildStarted = new CountDownLatch(1);
        CountDownLatch allowSecondBuildFinish = new CountDownLatch(1);
        AtomicReference<String> problemResult = new AtomicReference<>();
        AtomicReference<Throwable> tearDownError = new AtomicReference<>();
        Thread tearDownThread = new Thread(
                () -> {
                    try {
                        problemResult.set(RemainingActivityListener.problem(false, 30_000L));
                    } catch (Throwable t) {
                        tearDownError.set(t);
                    }
                },
                "remaining-activity-rescan");
        QueueTaskFuture<FreeStyleBuild> secondFuture = null;
        try {
            DumbSlave agent = r.createOnlineSlave();

            // Run first build on the agent (scanned after the built-in controller).
            FreeStyleProject first = r.createFreeStyleProject("first");
            first.setAssignedNode(agent);

            // Second build will run on the built-in controller (already scanned as idle before awaitFinish1).
            FreeStyleProject second = r.createFreeStyleProject("second");
            second.setAssignedNode(r.jenkins);
            second.getBuildersList().add(new TestBuilder() {
                @Override
                public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                        throws InterruptedException {
                    secondBuildStarted.countDown();
                    return allowSecondBuildFinish.await(30, TimeUnit.SECONDS);
                }
            });

            r.buildAndAssertSuccess(first);
            assertTrue(
                    "Expected ExecutorListener.taskCompleted to be entered",
                    enteredTaskCompleted.await(30, TimeUnit.SECONDS));

            tearDownThread.start();
            assertTrue(
                    "Expected problem() to block in awaitFinish1 on the agent executor",
                    awaitStackFrame(tearDownThread, RemainingActivityListener.class.getName(), "awaitFinish1"));

            // Start a new build on the already-scanned built-in controller while problem() is blocked.
            secondFuture = second.scheduleBuild2(0);
            assertNotNull(secondFuture);
            assertTrue("Expected second build to start on controller", secondBuildStarted.await(30, TimeUnit.SECONDS));

            // Release the first build's taskCompleted so awaitFinish1 completes and triggers a rescan.
            releaseTaskCompleted.countDown();
            tearDownThread.join(30_000);
            assertFalse("Expected problem() to finish after rescan", tearDownThread.isAlive());
            assertNull("Unexpected error from problem()", tearDownError.get());

            String problem = problemResult.get();
            assertNotNull("Rescan after blocking wait must detect newly started build on earlier computer", problem);
            assertThat(problem, containsString("second #1"));
            assertThat(problem, containsString("still seems to be running"));
        } finally {
            releaseTaskCompleted.countDown();
            allowSecondBuildFinish.countDown();
            tearDownThread.join(30_000);
            if (secondFuture != null) {
                r.assertBuildStatusSuccess(secondFuture);
            }
            r.waitUntilNoActivity();
            enteredTaskCompleted = null;
            releaseTaskCompleted = null;
        }
    }

    @Test
    public void stuckTaskCompletedCallbackPastTimeoutTriggersWarning() throws Exception {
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
                    "TaskCompleted callback stuck past bounded wait must be reported as remaining activity",
                    logging,
                    LoggerRule.recorded(Level.WARNING, containsString("still seems to be running")));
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

    @Test
    public void completedSecondarySubTaskWithDeferredAsyncExecutorRemovalDoesNotTriggerWarning() throws Exception {
        CountDownLatch mainStarted = new CountDownLatch(1);
        CountDownLatch secondaryRunDone = new CountDownLatch(1);
        CountDownLatch queueLockAcquired = new CountDownLatch(1);
        CountDownLatch releaseQueueLock = new CountDownLatch(1);
        AtomicReference<Executor> mainExecutorRef = new AtomicReference<>();
        AtomicReference<Executor> secondaryExecutorRef = new AtomicReference<>();
        AtomicReference<AsynchronousExecution> mainAsyncRef = new AtomicReference<>();

        AbstractQueueTask multiSubTask = new AbstractQueueTask() {
            private final SubTask secondary = new SubTask() {
                @Override
                public String getDisplayName() {
                    return "completed-secondary-subtask";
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
                            secondaryExecutorRef.set(Executor.currentExecutor());
                            secondaryRunDone.countDown();
                        }

                        @Override
                        public String toString() {
                            return "completed-secondary-executable";
                        }
                    };
                }
            };

            private Queue.Task ownerTask() {
                return this;
            }

            @Override
            public String getName() {
                return "completed-multi-subtask";
            }

            @Override
            public String getFullDisplayName() {
                return "completed-multi-subtask";
            }

            @Override
            public String getDisplayName() {
                return "completed-multi-subtask";
            }

            @Override
            public String getUrl() {
                return "completed-multi-subtask/";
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
                    public void run() throws AsynchronousExecution {
                        mainExecutorRef.set(Executor.currentExecutor());
                        AsynchronousExecution async = new AsynchronousExecution() {
                            @Override
                            public void interrupt(boolean forShutdown) {}

                            @Override
                            public boolean blocksRestart() {
                                return false;
                            }

                            @Override
                            public boolean displayCell() {
                                return true;
                            }
                        };
                        mainAsyncRef.set(async);
                        mainStarted.countDown();
                        throw async;
                    }

                    @Override
                    public String toString() {
                        return "completed-main-executable";
                    }
                };
            }
        };

        Thread queueLockHolder = new Thread(
                () -> Queue.withLock(() -> {
                    queueLockAcquired.countDown();
                    try {
                        releaseQueueLock.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }),
                "secondary-queue-lock-holder");

        Queue.WaitingItem item = Queue.getInstance().schedule2(multiSubTask, 0).getCreateItem();
        assertNotNull(item);
        QueueTaskFuture<Queue.Executable> future = item.getFuture();
        assertNotNull(future);
        try {
            assertTrue("Expected main task to enter async mode", mainStarted.await(30, TimeUnit.SECONDS));
            assertTrue("Expected secondary subtask run() to finish", secondaryRunDone.await(30, TimeUnit.SECONDS));

            // Wait until both executors have exited ResourceController#execute:
            // main's thread exits after registering AsynchronousExecution, and secondary parks in
            // endLatch.synchronize().
            Executor mainExecutor = mainExecutorRef.get();
            Executor secondaryExecutor = secondaryExecutorRef.get();
            assertNotNull(mainExecutor);
            assertNotNull(secondaryExecutor);
            mainExecutor.join(30_000);
            assertTrue(
                    "Expected secondary executor to be waiting in WorkUnitContext#synchronizeEnd",
                    awaitStackFrame(secondaryExecutor, WorkUnitContext.class.getName(), "synchronizeEnd"));

            // Hold Queue lock before secondary Executor#finish2 calls Computer#removeExecutor,
            // forcing Queue.tryWithLock(task) to fail and defer removal onto threadPoolForRemoting.
            queueLockHolder.start();
            assertTrue(
                    "Expected background thread to acquire Queue lock", queueLockAcquired.await(30, TimeUnit.SECONDS));

            AsynchronousExecution mainAsync = mainAsyncRef.get();
            assertNotNull(mainAsync);
            mainAsync.completed(null);
            future.get(30, TimeUnit.SECONDS);

            secondaryExecutor.join(30_000);
            assertFalse("Expected secondary Executor thread to have finished", secondaryExecutor.isAlive());
            assertTrue(
                    "Expected secondary executor to still be pending async removal from Computer",
                    r.jenkins.toComputer().getAllExecutors().contains(secondaryExecutor));

            ExtensionList.lookupSingleton(RemainingActivityListener.class).onTearDown();

            assertThat(
                    "Completed secondary subtask whose executor removal was deferred asynchronously must not trigger false-positive warning",
                    logging.getMessages(),
                    empty());
        } finally {
            AsynchronousExecution mainAsync = mainAsyncRef.get();
            if (mainAsync != null && !future.isDone()) {
                mainAsync.completed(null);
            }
            releaseQueueLock.countDown();
            queueLockHolder.join(30_000);
            r.waitUntilNoActivity();
        }
    }

    private static boolean awaitStackFrame(Thread thread, String className, String methodName)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            for (StackTraceElement frame : thread.getStackTrace()) {
                if (className.equals(frame.getClassName()) && methodName.equals(frame.getMethodName())) {
                    return true;
                }
            }
            Thread.sleep(5);
        }
        return false;
    }
}
