// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Supplier;

/** Flux qui refuse d'aller au-delà d'un nombre d'octets, quel que soit le découpage en lignes. */
final class BoundedInputStream extends FilterInputStream {

    private final long limit;
    private final Supplier<RuntimeException> overflow;
    private long consumed;

    BoundedInputStream(InputStream in, long limit, Supplier<RuntimeException> overflow) {
        super(in);
        this.limit = limit;
        this.overflow = overflow;
    }

    @Override
    public int read() throws IOException {
        int value = super.read();
        if (value != -1) count(1);
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int read = super.read(buffer, offset, length);
        if (read > 0) count(read);
        return read;
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = super.skip(n);
        if (skipped > 0) count(skipped);
        return skipped;
    }

    private void count(long bytes) {
        consumed += bytes;
        if (consumed > limit) throw overflow.get();
    }
}
