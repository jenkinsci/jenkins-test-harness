/*
 * The MIT License
 *
 * Copyright (c) 2026 Jenkins project contributors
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

import edu.umd.cs.findbugs.annotations.NonNull;
import java.util.Objects;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/**
 * Converts an arbitrary {@link Throwable} into an unchecked exception so that API entry points
 * (such as {@code then}, {@code run}, {@code runRemotely}, {@code call}, {@code start})
 * need not declare {@code throws Throwable}.
 * <p>
 * Semantics:
 * <ol>
 * <li>A {@link RuntimeException} is rethrown as is (never double-wrapped).
 * <li>An {@link Error} (including {@link AssertionError}) is rethrown as is, preserving test failure semantics.
 * <li>Anything else (a checked {@link Exception} or a custom {@link Throwable} subclass)
 *     is wrapped in a {@link RuntimeException} whose {@link Throwable#getCause() cause} is the original.
 * </ol>
 * Intended usage: {@code throw ExceptionPropagation.propagate(t);}
 * (the {@code throw} keyword lets the compiler know the statement never completes normally).
 */
@Restricted(NoExternalUse.class)
public final class ExceptionPropagation {

    private ExceptionPropagation() {}

    /**
     * Always throws; never returns normally.
     *
     * @param t the problem to propagate
     * @return never returns; declared so callers can write {@code throw propagate(t);}
     * @throws RuntimeException {@code t} itself if it is a {@link RuntimeException},
     *     otherwise a new {@link RuntimeException} wrapping a checked {@code t}
     * @throws Error {@code t} itself if it is an {@link Error}
     */
    @NonNull
    public static RuntimeException propagate(@NonNull Throwable t) {
        Objects.requireNonNull(t);
        if (t instanceof RuntimeException re) {
            throw re;
        }
        if (t instanceof Error err) {
            throw err;
        }
        throw new RuntimeException(t);
    }
}
