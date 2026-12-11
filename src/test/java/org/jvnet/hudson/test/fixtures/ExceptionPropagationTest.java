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

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import org.junit.Test;

public class ExceptionPropagationTest {

    @Test
    public void runtimeExceptionPropagatesUnwrapped() {
        IllegalStateException original = new IllegalStateException("runtime");
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> {
            throw ExceptionPropagation.propagate(original);
        });
        assertSame(original, thrown);
    }

    @Test
    public void assertionErrorPropagatesUnwrapped() {
        AssertionError original = new AssertionError("assertion");
        AssertionError thrown = assertThrows(AssertionError.class, () -> {
            throw ExceptionPropagation.propagate(original);
        });
        assertSame(original, thrown);
    }

    @Test
    public void checkedExceptionWrappedInRuntimeException() {
        IOException original = new IOException("io");
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> {
            throw ExceptionPropagation.propagate(original);
        });
        assertSame(original, thrown.getCause());
    }

    @Test
    public void customThrowableWrappedInRuntimeException() {
        Throwable original = new Throwable("custom") {};
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> {
            throw ExceptionPropagation.propagate(original);
        });
        assertSame(original, thrown.getCause());
    }
}
