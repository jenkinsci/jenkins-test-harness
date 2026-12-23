/*
 * The MIT License
 *
 * Copyright 2023 CloudBees, Inc.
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

import hudson.Extension;
import hudson.model.Computer;
import hudson.model.Executor;
import hudson.model.Queue;
import hudson.model.Run;
import hudson.model.queue.WorkUnit;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * Checks for any ongoing activity (queue, builds) that might interfere with {@link TemporaryDirectoryAllocator#dispose}.
 */
@Extension
public final class RemainingActivityListener implements EndOfTestListener {

    /**
     * Set to true if you wish for warnings to be treated as fatal test errors.
     */
    private static final boolean fatal = Boolean.getBoolean(RemainingActivityListener.class.getName() + ".fatal");

    /**
     * Set to true if you wish for test shutdown to just wait for activity to cease (not always appropriate).
     */
    private static final boolean wait = Boolean.getBoolean(RemainingActivityListener.class.getName() + ".wait");

    private static final long FINISH1_WAIT_MILLIS = 1_000L;
    private static final long FINISH1_POLL_MILLIS = 10L;

    @Override
    public void onTearDown() throws Exception {
        if (wait) {
            String problem;
            while ((problem = problem(true)) != null) {
                Logger.getLogger(RemainingActivityListener.class.getName()).warning(problem);
                Thread.sleep(5_000);
            }
        } else {
            String problem = problem(false);
            if (problem != null) {
                if (fatal) {
                    throw new AssertionError(problem);
                } else {
                    Logger.getLogger(RemainingActivityListener.class.getName()).warning(problem);
                }
            }
        }
    }

    static String problem(boolean waitForIdle) {
        return problem(waitForIdle, FINISH1_WAIT_MILLIS);
    }

    static String problem(boolean waitForIdle, long finish1WaitMillis) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, finish1WaitMillis));
        boolean rescan;
        do {
            rescan = false;
            for (Computer c : Jenkins.get().getComputers()) {
                for (Executor x : c.getAllExecutors()) {
                    if (!x.isIdle()) {
                        WorkUnit wu = x.getCurrentWorkUnit();
                        boolean finishedAwaitingRemoval = false;
                        if (!waitForIdle
                                && wu != null
                                && wu.context.future.isDone()
                                && !wu.context.future.isCancelled()) {
                            if (isFinishedAwaitingRemoval(c, x, wu)) {
                                finishedAwaitingRemoval = true;
                            } else if (awaitFinish1(c, x, wu, deadlineNanos)) {
                                finishedAwaitingRemoval = true;
                                rescan = true;
                            }
                        }
                        // Read executable after confirming completion so we cannot observe a stale null
                        // from before Executor#run() published the executable and bypass Run#isLogUpdated().
                        Queue.Executable executable = x.getCurrentExecutable();
                        if (finishedAwaitingRemoval && !(executable instanceof Run<?, ?> run && run.isLogUpdated())) {
                            // Already finished via Executor#finish1 (including ExecutorListener#taskCompleted);
                            // executor is only awaiting cleanup/removal in Executor#finish2 / Computer#removeExecutor.
                            continue;
                        }
                        return executable
                                + " still seems to be running, which could break deletion of log files or metadata";
                    }
                }
            }
        } while (rescan);
        for (Queue.Item q : Queue.getInstance().getItems()) {
            return q + " is still scheduled, which if it ever runs, could break deletion of log files or metadata";
        }
        return null;
    }

    private static boolean awaitFinish1(Computer c, Executor x, WorkUnit wu, long deadlineNanos) {
        while (!isFinishedAwaitingRemoval(c, x, wu)) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
                return false;
            }
            long sleepMillis =
                    Math.min(FINISH1_POLL_MILLIS, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            try {
                Thread.sleep(sleepMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private static boolean isFinishedAwaitingRemoval(Computer c, Executor x, WorkUnit wu) {
        if (x.isIdle() || !c.getAllExecutors().contains(x)) {
            return true;
        }
        return wu.getExecutor() == null && (wu.isMainWork() || x.getState() == Thread.State.TERMINATED);
    }
}
