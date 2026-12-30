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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.locks.ReentrantLock;

public class UDPOutput implements Runnable {
    private static final String TAG = UDPOutput.class.getSimpleName();
    private static final int MAX_CACHE_SIZE = 50;

    private final VhostsService vpnService;
    private final BlockingQueue<Packet> inputQueue;
    private final BlockingQueue<ByteBuffer> outputQueue;
    private final Selector selector;
    private final ReentrantLock udpSelectorLock;
    private final DnsEngine dnsEngine;
    private final RuntimeMetrics metrics;

    private final LRUCache<String, DatagramChannel> channelCache =
            new LRUCache<>(MAX_CACHE_SIZE, new LRUCache.CleanupCallback<String, DatagramChannel>() {
                @Override
                public void cleanup(Map.Entry<String, DatagramChannel> eldest) {
                    closeChannel(eldest.getValue());
                }
            });

    public UDPOutput(BlockingQueue<Packet> inputQueue, BlockingQueue<ByteBuffer> outputQueue,
                     Selector selector, ReentrantLock udpSelectorLock, VhostsService vpnService,
                     DnsEngine dnsEngine, RuntimeMetrics metrics) {
        this.inputQueue = inputQueue;
        this.selector = selector;
        this.vpnService = vpnService;
        this.outputQueue = outputQueue;
        this.udpSelectorLock = udpSelectorLock;
        this.dnsEngine = dnsEngine;
        this.metrics = metrics;
    }

    @Override
    public void run() {
        LogUtils.i(TAG, "Started");
        try {
            while (!Thread.interrupted()) {
                Packet currentPacket;
                try {
                    currentPacket = inputQueue.take();
                } catch (InterruptedException e) {
                    break;
                }
                if (currentPacket == null || currentPacket.udpHeader == null) {
                    if (currentPacket != null && currentPacket.backingBuffer != null) {
                        ByteBufferPool.release(currentPacket.backingBuffer);
                    }
                    continue;
                }
                if (currentPacket.udpHeader.destinationPort == 53) {
                    ByteBuffer response = DnsUdpHandler.handle(currentPacket, dnsEngine);
                    if (response != null) {
                        if (!QueueUtils.offer(outputQueue, response, metrics,
                                "network_to_device_queue", 100)) {
                            ByteBufferPool.release(response);
                        }
                        currentPacket.backingBuffer = null;
                    }
                    continue;
                }
                handleGenericUdp(currentPacket);
            }
        } finally {
            closeAll();
            LogUtils.i(TAG, "Stopped");
        }
    }

    private void handleGenericUdp(Packet currentPacket) {
        InetAddress destinationAddress = currentPacket.ipHeader.destinationAddress;
        int destinationPort = currentPacket.udpHeader.destinationPort;
        int sourcePort = currentPacket.udpHeader.sourcePort;
        String ipAndPort = dnsEngine.currentEpoch() + ":" + destinationAddress.getHostAddress()
                + ":" + destinationPort + ":" + sourcePort;
        DatagramChannel outputChannel = channelCache.get(ipAndPort);
        if (outputChannel == null) {
            try {
                outputChannel = DatagramChannel.open();
                if (!vpnService.protect(outputChannel.socket())) {
                    metrics.increment("udp_protect_failed");
                    closeChannel(outputChannel);
                    ByteBufferPool.release(currentPacket.backingBuffer);
                    return;
                }
                outputChannel.connect(new InetSocketAddress(destinationAddress, destinationPort));
                outputChannel.configureBlocking(false);
                currentPacket.swapSourceAndDestination();
                udpSelectorLock.lock();
                selector.wakeup();
                outputChannel.register(selector, SelectionKey.OP_READ, currentPacket);
                udpSelectorLock.unlock();
                channelCache.put(ipAndPort, outputChannel);
            } catch (IOException e) {
                metrics.increment("udp_connect_errors");
                LogUtils.w(TAG, "UDP connection error");
                closeChannel(outputChannel);
                ByteBufferPool.release(currentPacket.backingBuffer);
                return;
            }
        }
        ByteBuffer payloadBuffer = currentPacket.backingBuffer;
        try {
            if (payloadBuffer != null) {
                outputChannel.write(payloadBuffer);
                if (payloadBuffer.hasRemaining()) {
                    metrics.increment("udp_partial_write");
                    channelCache.remove(ipAndPort);
                    closeChannel(outputChannel);
                }
            }
        } catch (IOException e) {
            metrics.increment("udp_write_errors");
            channelCache.remove(ipAndPort);
            closeChannel(outputChannel);
        } finally {
            ByteBufferPool.release(payloadBuffer);
            currentPacket.backingBuffer = null;
        }
    }

    private void closeAll() {
        Iterator<Map.Entry<String, DatagramChannel>> it = channelCache.entrySet().iterator();
        while (it.hasNext()) {
            closeChannel(it.next().getValue());
            it.remove();
        }
    }

    private void closeChannel(DatagramChannel channel) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (IOException e) {
            // Ignore
        }
    }
}
