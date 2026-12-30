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
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.locks.ReentrantLock;

public class TCPInput implements Runnable {
    private static final String TAG = TCPInput.class.getSimpleName();

    private final BlockingQueue<ByteBuffer> outputQueue;
    private final Selector selector;
    private final ReentrantLock tcpSelectorLock;
    private final RuntimeMetrics metrics;

    public TCPInput(BlockingQueue<ByteBuffer> outputQueue, Selector selector,
                    ReentrantLock tcpSelectorLock, RuntimeMetrics metrics) {
        this.outputQueue = outputQueue;
        this.selector = selector;
        this.tcpSelectorLock = tcpSelectorLock;
        this.metrics = metrics;
    }

    @Override
    public void run() {
        try {
            LogUtils.i(TAG, "Started");
            while (!Thread.interrupted()) {
                tcpSelectorLock.lock();
                tcpSelectorLock.unlock();
                int readyChannels;
                try {
                    readyChannels = selector.select();
                } catch (IOException e) {
                    LogUtils.w(TAG, "selector error");
                    metrics.increment("tcp_selector_errors");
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
                    if (!key.isValid()) {
                        continue;
                    }
                    if (key.isConnectable()) {
                        processConnect(key);
                    } else if (key.isReadable()) {
                        processInput(key);
                    }
                }
            }
        } finally {
            LogUtils.i(TAG, "Stopped");
        }
    }

    private void processConnect(SelectionKey key) {
        TCB tcb = (TCB) key.attachment();
        Packet referencePacket = tcb.referencePacket;
        try {
            if (tcb.channel.finishConnect()) {
                tcb.status = TCB.TCBStatus.SYN_RECEIVED;
                ByteBuffer responseBuffer = ByteBufferPool.acquire();
                referencePacket.updateTCPBuffer(responseBuffer,
                        (byte) (Packet.TCPHeader.SYN | Packet.TCPHeader.ACK),
                        tcb.mySequenceNum, tcb.myAcknowledgementNum, 0);
                responseBuffer.position(referencePacket.IP_TRAN_SIZE);
                if (!QueueUtils.offer(outputQueue, responseBuffer, metrics,
                        "network_to_device_queue", 100)) {
                    ByteBufferPool.release(responseBuffer);
                }
                tcb.mySequenceNum++;
                key.interestOps(SelectionKey.OP_READ);
            }
        } catch (IOException e) {
            metrics.increment("tcp_connect_errors");
            LogUtils.w(TAG, "TCP connection error");
            ByteBuffer responseBuffer = ByteBufferPool.acquire();
            referencePacket.updateTCPBuffer(responseBuffer, (byte) Packet.TCPHeader.RST,
                    0, tcb.myAcknowledgementNum, 0);
            responseBuffer.position(referencePacket.IP_TRAN_SIZE);
            if (!QueueUtils.offer(outputQueue, responseBuffer, metrics,
                    "network_to_device_queue", 100)) {
                ByteBufferPool.release(responseBuffer);
            }
            TCB.closeTCB(tcb);
        }
    }

    private void processInput(SelectionKey key) {
        ByteBuffer receiveBuffer = ByteBufferPool.acquire();
        TCB tcb = (TCB) key.attachment();
        synchronized (tcb) {
            Packet referencePacket = tcb.referencePacket;
            receiveBuffer.position(referencePacket.IP_TRAN_SIZE);
            SocketChannel inputChannel = (SocketChannel) key.channel();
            int readBytes;
            try {
                readBytes = inputChannel.read(receiveBuffer);
            } catch (IOException e) {
                metrics.increment("tcp_read_errors");
                referencePacket.updateTCPBuffer(receiveBuffer,
                        (byte) Packet.TCPHeader.RST, 0, tcb.myAcknowledgementNum, 0);
                receiveBuffer.position(referencePacket.IP_TRAN_SIZE);
                if (!QueueUtils.offer(outputQueue, receiveBuffer, metrics,
                        "network_to_device_queue", 100)) {
                    ByteBufferPool.release(receiveBuffer);
                }
                TCB.closeTCB(tcb);
                return;
            }

            if (readBytes == -1) {
                key.interestOps(0);
                tcb.waitingForNetworkData = false;
                if (tcb.status != TCB.TCBStatus.CLOSE_WAIT) {
                    ByteBufferPool.release(receiveBuffer);
                    return;
                }
                tcb.status = TCB.TCBStatus.LAST_ACK;
                referencePacket.updateTCPBuffer(receiveBuffer,
                        (byte) Packet.TCPHeader.FIN, tcb.mySequenceNum,
                        tcb.myAcknowledgementNum, 0);
                receiveBuffer.position(referencePacket.IP_TRAN_SIZE);
                tcb.mySequenceNum++;
            } else {
                referencePacket.updateTCPBuffer(receiveBuffer,
                        (byte) (Packet.TCPHeader.PSH | Packet.TCPHeader.ACK),
                        tcb.mySequenceNum, tcb.myAcknowledgementNum, readBytes);
                tcb.mySequenceNum += readBytes;
                receiveBuffer.position(referencePacket.IP_TRAN_SIZE + readBytes);
            }
        }
        if (!QueueUtils.offer(outputQueue, receiveBuffer, metrics,
                "network_to_device_queue", 100)) {
            ByteBufferPool.release(receiveBuffer);
            metrics.increment("tcp_output_dropped");
        }
    }
}
