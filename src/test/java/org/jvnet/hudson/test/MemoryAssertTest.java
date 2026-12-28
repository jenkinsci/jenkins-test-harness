/*
 * The MIT License
 *
 * Copyright 2012 Jesse Glick.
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
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.jvnet.hudson.test.MemoryAssert.assertGC;
import static org.jvnet.hudson.test.MemoryAssert.assertHeapUsage;

import java.lang.ref.Cleaner;
import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.Test;

public class MemoryAssertTest {

    private static final Cleaner CLEANER = Cleaner.create();

    @Test
    public void heapUsage() throws Exception {
        Object[] biggie = new Object[1000];
        assertHeapUsage(biggie, 4016);
        assertHeapUsage(new WeakReference<Object>(biggie), 56);
        assertHeapUsage("hello world", 64);
        AssertionError e = null;
        try {
            assertHeapUsage(biggie, 1016);
        } catch (AssertionError _e) {
            e = _e;
        }
        assertNotNull(e);
        assertThat(e.getMessage(), containsString("3000"));
    }

    @Test
    public void gc() {
        Runtime.Version runtimeVersion = Runtime.version();
        assumeTrue("TODO JENKINS-67974 works on Java 17 but not 11", runtimeVersion.feature() >= 17);
        List<String> strings = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            strings.add(Integer.toString(i));
        }
        WeakReference<List<String>> ref = new WeakReference<>(strings);
        AssertionError actual = assertThrows(AssertionError.class, () -> assertGC(ref, false));
        assertEquals(
                "Apparent soft references to ["
                        + IntStream.range(0, strings.size())
                                .mapToObj(Integer::toString)
                                .collect(Collectors.joining(", "))
                        + "]: {}; apparent weak references: {}",
                actual.getMessage());
    }

    @Test
    public void gcFailsForSoftReferenceWithoutStrongRef() {
        // object held only by a soft reference (no strong ref), so the weak ref
        // will be collected under memory pressure, but allowSoft=false should still fail
        Object obj = new Object();
        SoftReference<Object> soft = new SoftReference<>(obj);
        WeakReference<Object> weak = new WeakReference<>(obj);
        // clear strong stack root so object is only reachable via soft ref
        obj = null;
        assertThrows(AssertionError.class, () -> assertGC(weak, false));
        // prevent JIT from collecting soft before assertGC finishes
        Reference.reachabilityFence(soft);
    }

    @Test
    public void gcPassesForSoftReferenceWhenAllowed() {
        Object obj = new Object();
        SoftReference<Object> soft = new SoftReference<>(obj);
        WeakReference<Object> weak = new WeakReference<>(obj);
        obj = null;
        assertGC(weak, true);
        Reference.reachabilityFence(soft);
    }

    @Test
    public void gcPassesForCleanerWithoutStrongRefWhenSoftDisallowed() {
        Object obj = new Object();
        CLEANER.register(obj, () -> {});
        WeakReference<Object> ref = new WeakReference<>(obj);
        obj = null;
        assertGC(ref, false);
    }

    @Test
    public void gcPassesForCleanerWithoutStrongRefWhenSoftAllowed() {
        Object obj = new Object();
        CLEANER.register(obj, () -> {});
        WeakReference<Object> ref = new WeakReference<>(obj);
        obj = null;
        assertGC(ref, true);
    }

    @Test
    public void gcPassesForPhantomReferenceWithoutStrongRef() {
        Object obj = new Object();
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        PhantomReference<Object> phantom = new PhantomReference<>(obj, queue);
        WeakReference<Object> ref = new WeakReference<>(obj);
        obj = null;
        assertGC(ref, false);
        Reference.reachabilityFence(phantom);
        Reference.reachabilityFence(queue);
    }

    @Test
    public void gcFailsForCleanerWithStrongRef() {
        Object obj = new Object();
        CLEANER.register(obj, () -> {});
        WeakReference<Object> ref = new WeakReference<>(obj);
        AssertionError actual = assertThrows(AssertionError.class, () -> assertGC(ref, false));
        assertThat(actual.getMessage(), containsString("Apparent soft references to " + obj + ": {};"));
        Reference.reachabilityFence(obj);
    }

    @Test
    public void strongAndSoftReferencesFilter() throws Exception {
        MemoryAssert.StrongAndSoftReferencesFilter filter = new MemoryAssert.StrongAndSoftReferencesFilter();
        Field referent = Reference.class.getDeclaredField("referent");
        Field nonReferent = Reference.class.getDeclaredField("queue");
        Object target = new Object();
        ReferenceQueue<Object> queue = new ReferenceQueue<>();

        assertTrue(filter.accept(target, new SoftReference<>(target), referent));
        assertFalse(filter.accept(target, new WeakReference<>(target), referent));
        assertFalse(filter.accept(target, new PhantomReference<>(target, queue), referent));
        assertTrue(filter.accept(target, new PhantomReference<>(target, queue), nonReferent));
        assertTrue(filter.accept(target, new Object(), null));
    }
}
