/*
** Copyright 2015, Mohamed Naufal
**
** Licensed under the Apache License, Version 2.0 (the "License");
** you may not use this file except in compliance with the License.
** You may obtain a copy of the License at
**
**     http://www.apache.org/licenses/LICENSE-2.0
**
** Unless required by applicable law or agreed to in writing, software
** distributed under the License is distributed on an "AS IS" BASIS,
** WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
** See the License for the specific language governing permissions and
** limitations under the License.
*/

package com.github.xfalcon.vhosts.vservice;

import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

public class ByteBufferPool
{
    public static final int BUFFER_SIZE = 16384;
    public static final int MAX_POOL_SIZE = 128;

    private static final ConcurrentLinkedQueue<ByteBuffer> pool = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger allocated = new AtomicInteger();
    private static final AtomicInteger poolSize = new AtomicInteger();

    public static ByteBuffer acquire()
    {
        ByteBuffer buffer = pool.poll();
        if (buffer != null) {
            poolSize.decrementAndGet();
            buffer.clear();
            return buffer;
        }
        allocated.incrementAndGet();
        return ByteBuffer.allocateDirect(BUFFER_SIZE);
    }

    public static void release(ByteBuffer buffer)
    {
        if (buffer == null) {
            return;
        }
        buffer.clear();
        if (pool.size() < MAX_POOL_SIZE) {
            if (pool.offer(buffer)) {
                poolSize.incrementAndGet();
            }
        }
    }

    public static int poolSize()
    {
        return poolSize.get();
    }

    public static int allocatedCount()
    {
        return allocated.get();
    }

    public static void clear()
    {
        pool.clear();
        poolSize.set(0);
        allocated.set(0);
    }
}
