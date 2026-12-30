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

import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.locks.ReentrantLock;

public class UDPInput implements Runnable {
    private static final String TAG = UDPInput.class.getSimpleName();

    private final Selector selector;
    private final ReentrantLock udpSelectorLock;
    private final BlockingQueue<ByteBuffer> outputQueue;
    private final RuntimeMetrics metrics;

    public UDPInput(BlockingQueue<ByteBuffer> outputQueue, Selector selector,
                    ReentrantLock udpSelectorLock, RuntimeMetrics metrics) {
        this.outputQueue = outputQueue;
        this.selector = selector;
        this.udpSelectorLock = udpSelectorLock;
        this.metrics = metrics;
    }

    @Override
    public void run() {
        try {
            LogUtils.i(TAG, "Started");
            while (!Thread.interrupted()) {
                udpSelectorLock.lock();
                udpSelectorLock.unlock();
                int readyChannels;
                try {
                    readyChannels = selector.select();
                } catch (IOException e) {
                    LogUtils.w(TAG, "selector error");
                    metrics.increment("udp_selector_errors");
                    break;
                }
                if (readyChannels == 0) {
                    continue;
                }
                Set<SelectionKey> keys = selector.selectedKeys();
                Iterator<SelectionKey> keyIterator = keys.iterator();
                while (keyIterator.hasNext() && !Thread.interrupted()) {
                    SelectionKey key = keyIterator.next();
                    keyIterator.remove();
                    if (!key.isValid() || !key.isReadable()) {
                        continue;
                    }
                    ByteBuffer receiveBuffer = ByteBufferPool.acquire();
                    DatagramChannel inputChannel = (DatagramChannel) key.channel();
                    Packet referencePacket = (Packet) key.attachment();
                    receiveBuffer.position(referencePacket.IP_TRAN_SIZE);
                    int readBytes;
                    try {
                        readBytes = inputChannel.read(receiveBuffer);
                    } catch (Exception e) {
                        metrics.increment("udp_read_errors");
                        ByteBufferPool.release(receiveBuffer);
                        continue;
                    }
                    if (readBytes <= 0) {
                        ByteBufferPool.release(receiveBuffer);
                        continue;
                    }
                    try {
                        referencePacket.updateUDPBuffer(receiveBuffer, readBytes);
                        receiveBuffer.position(referencePacket.IP_TRAN_SIZE + readBytes);
                        if (!QueueUtils.offer(outputQueue, receiveBuffer, metrics,
                                "network_to_device_queue", 50)) {
                            ByteBufferPool.release(receiveBuffer);
                        }
                    } catch (RuntimeException e) {
                        metrics.increment("udp_encode_errors");
                        ByteBufferPool.release(receiveBuffer);
                    }
                }
            }
        } finally {
            LogUtils.i(TAG, "Stopped");
        }
    }
}
