package com.servpp.generator.openapi;

import java.util.List;
import java.util.Map;
import spp.lib.LongColumnStore;
import spp.lib.LongRowStore;

/** A second row store implementation, to show the compiler binds any class that implements LongRowStore. */
public final class OtherRowStore implements LongRowStore {
    private final LongColumnStore delegate = new LongColumnStore();
    @Override public void configure(Map<String, String> params) { delegate.configure(params); }
    @Override public List<String> columns() { return delegate.columns(); }
    @Override public int capacity() { return delegate.capacity(); }
    @Override public int size() { return delegate.size(); }
    @Override public long[] addColumn(long initialValue) { return delegate.addColumn(initialValue); }
    @Override public int tryAllocate(long initialValue) { return delegate.tryAllocate(initialValue); }
    @Override public void release(int position) { delegate.release(position); }
}
