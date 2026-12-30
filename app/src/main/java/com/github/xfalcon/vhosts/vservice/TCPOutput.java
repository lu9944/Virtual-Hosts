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
import com.github.xfalcon.vhosts.vservice.Packet.TCPHeader;
import com.github.xfalcon.vhosts.vservice.TCB.TCBStatus;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.locks.ReentrantLock;

public class TCPOutput implements Runnable {
    private static final String TAG = TCPOutput.class.getSimpleName();

    private final VhostsService vpnService;
    private final BlockingQueue<Packet> inputQueue;
    private final BlockingQueue<ByteBuffer> outputQueue;
    private final Selector selector;
    private final ReentrantLock tcpSelectorLock;
    private final DnsEngine dnsEngine;
    private final DnsTcpProxy dnsTcpProxy;
    private final RuntimeMetrics metrics;
    private final Random random = new Random();

    public TCPOutput(BlockingQueue<Packet> inputQueue, BlockingQueue<ByteBuffer> outputQueue,
                     Selector selector, ReentrantLock tcpSelectorLock, VhostsService vpnService,
                     DnsEngine dnsEngine, DnsTcpProxy dnsTcpProxy, RuntimeMetrics metrics) {
        this.inputQueue = inputQueue;
        this.outputQueue = outputQueue;
        this.selector = selector;
        this.vpnService = vpnService;
        this.tcpSelectorLock = tcpSelectorLock;
        this.dnsEngine = dnsEngine;
        this.dnsTcpProxy = dnsTcpProxy;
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
                if (currentPacket == null || currentPacket.tcpHeader == null) {
                    if (currentPacket != null && currentPacket.backingBuffer != null) {
                        ByteBufferPool.release(currentPacket.backingBuffer);
                    }
                    continue;
                }
                if (currentPacket.tcpHeader.destinationPort == 53) {
                    if (dnsTcpProxy.handle(currentPacket, dnsEngine, outputQueue, metrics)) {
                        continue;
                    }
                }
                ByteBuffer payloadBuffer = currentPacket.backingBuffer;
                currentPacket.backingBuffer = null;
                ByteBuffer responseBuffer = ByteBufferPool.acquire();
                InetAddress destinationAddress = currentPacket.ipHeader.destinationAddress;
                TCPHeader tcpHeader = currentPacket.tcpHeader;
                int destinationPort = tcpHeader.destinationPort;
                int sourcePort = tcpHeader.sourcePort;
                String ipAndPort = dnsEngine.currentEpoch() + ":"
                        + destinationAddress.getHostAddress() + ":"
                        + destinationPort + ":" + sourcePort;
                TCB tcb = TCB.getTCB(ipAndPort);
                if (tcb == null) {
                    initializeConnection(ipAndPort, destinationAddress, destinationPort,
                            currentPacket, tcpHeader, responseBuffer);
                } else if (tcpHeader.isSYN()) {
                    processDuplicateSYN(tcb, tcpHeader, responseBuffer);
                } else if (tcpHeader.isRST()) {
                    closeCleanly(tcb, responseBuffer);
                } else if (tcpHeader.isFIN()) {
                    processFIN(tcb, tcpHeader, responseBuffer);
                } else if (tcpHeader.isACK()) {
                    processACK(tcb, tcpHeader, payloadBuffer, responseBuffer);
                }
                if (responseBuffer.position() == 0) {
                    ByteBufferPool.release(responseBuffer);
                }
                if (payloadBuffer != null) {
                    ByteBufferPool.release(payloadBuffer);
                }
            }
        } catch (IOException e) {
            LogUtils.w(TAG, "TCP output stopped");
        } finally {
            TCB.closeAll();
            LogUtils.i(TAG, "Stopped");
        }
    }

    private void initializeConnection(String ipAndPort, InetAddress destinationAddress,
                                      int destinationPort, Packet currentPacket,
                                      TCPHeader tcpHeader, ByteBuffer responseBuffer)
            throws IOException {
        currentPacket.swapSourceAndDestination();
        if (tcpHeader.isSYN()) {
            SocketChannel outputChannel = SocketChannel.open();
            outputChannel.configureBlocking(false);
            if (!vpnService.protect(outputChannel.socket())) {
                metrics.increment("tcp_protect_failed");
                outputChannel.close();
                currentPacket.updateTCPBuffer(responseBuffer, (byte) TCPHeader.RST, 0,
                        tcpHeader.sequenceNumber + 1, 0);
                responseBuffer.position(currentPacket.IP_TRAN_SIZE);
                offerResponse(responseBuffer);
                return;
            }
            TCB tcb = new TCB(ipAndPort, random.nextInt(Short.MAX_VALUE + 1),
                    tcpHeader.sequenceNumber, tcpHeader.sequenceNumber + 1,
                    tcpHeader.acknowledgementNumber, outputChannel, currentPacket);
            TCB.putTCB(ipAndPort, tcb);
            try {
                outputChannel.connect(new InetSocketAddress(destinationAddress, destinationPort));
                if (outputChannel.finishConnect()) {
                    tcb.status = TCBStatus.SYN_RECEIVED;
                    currentPacket.updateTCPBuffer(responseBuffer,
                            (byte) (TCPHeader.SYN | TCPHeader.ACK),
                            tcb.mySequenceNum, tcb.myAcknowledgementNum, 0);
                    responseBuffer.position(currentPacket.IP_TRAN_SIZE);
                    tcb.mySequenceNum++;
                } else {
                    tcb.status = TCBStatus.SYN_SENT;
                    tcpSelectorLock.lock();
                    selector.wakeup();
                    tcb.selectionKey = outputChannel.register(selector,
                            SelectionKey.OP_CONNECT, tcb);
                    tcpSelectorLock.unlock();
                    return;
                }
            } catch (IOException e) {
                metrics.increment("tcp_connect_errors");
                LogUtils.w(TAG, "TCP connection error");
                currentPacket.updateTCPBuffer(responseBuffer, (byte) TCPHeader.RST, 0,
                        tcb.myAcknowledgementNum, 0);
                responseBuffer.position(currentPacket.IP_TRAN_SIZE);
                TCB.closeTCB(tcb);
            }
        } else {
            currentPacket.updateTCPBuffer(responseBuffer, (byte) TCPHeader.RST, 0,
                    tcpHeader.sequenceNumber + 1, 0);
            responseBuffer.position(currentPacket.IP_TRAN_SIZE);
        }
        offerResponse(responseBuffer);
    }

    private void processDuplicateSYN(TCB tcb, TCPHeader tcpHeader, ByteBuffer responseBuffer) {
        synchronized (tcb) {
            if (tcb.status == TCBStatus.SYN_SENT) {
                tcb.myAcknowledgementNum = tcpHeader.sequenceNumber + 1;
                return;
            }
        }
        sendRST(tcb, 1, responseBuffer);
    }

    private void processFIN(TCB tcb, TCPHeader tcpHeader, ByteBuffer responseBuffer) {
        synchronized (tcb) {
            Packet referencePacket = tcb.referencePacket;
            tcb.myAcknowledgementNum = tcpHeader.sequenceNumber + 1;
            tcb.theirAcknowledgementNum = tcpHeader.acknowledgementNumber;
            if (tcb.waitingForNetworkData) {
                tcb.status = TCBStatus.CLOSE_WAIT;
                referencePacket.updateTCPBuffer(responseBuffer, (byte) TCPHeader.ACK,
                        tcb.mySequenceNum, tcb.myAcknowledgementNum, 0);
            } else {
                tcb.status = TCBStatus.LAST_ACK;
                referencePacket.updateTCPBuffer(responseBuffer,
                        (byte) (TCPHeader.FIN | TCPHeader.ACK),
                        tcb.mySequenceNum, tcb.myAcknowledgementNum, 0);
                tcb.mySequenceNum++;
            }
            responseBuffer.position(referencePacket.IP_TRAN_SIZE);
        }
        offerResponse(responseBuffer);
    }

    private void processACK(TCB tcb, TCPHeader tcpHeader, ByteBuffer payloadBuffer,
                            ByteBuffer responseBuffer) throws IOException {
        int payloadSize = payloadBuffer == null ? 0
                : payloadBuffer.limit() - payloadBuffer.position();
        synchronized (tcb) {
            SocketChannel outputChannel = tcb.channel;
            if (tcb.status == TCBStatus.SYN_RECEIVED) {
                tcb.status = TCBStatus.ESTABLISHED;
                tcpSelectorLock.lock();
                selector.wakeup();
                tcb.selectionKey = outputChannel.register(selector,
                        SelectionKey.OP_READ, tcb);
                tcpSelectorLock.unlock();
                tcb.waitingForNetworkData = true;
            } else if (tcb.status == TCBStatus.LAST_ACK) {
                closeCleanly(tcb, responseBuffer);
                return;
            }
            if (payloadSize == 0) {
                return;
            }
            if (!tcb.waitingForNetworkData) {
                tcpSelectorLock.lock();
                selector.wakeup();
                if (tcb.selectionKey != null && tcb.selectionKey.isValid()) {
                    tcb.selectionKey.interestOps(SelectionKey.OP_READ);
                }
                tcpSelectorLock.unlock();
                tcb.waitingForNetworkData = true;
            }
            try {
                outputChannel.write(payloadBuffer);
                if (payloadBuffer.hasRemaining()) {
                    // Explicit backpressure handling: never busy-wait or
                    // silently drop stream bytes; reset this connection.
                    throw new IOException("TCP write backpressure");
                }
            } catch (IOException e) {
                metrics.increment("tcp_write_errors");
                LogUtils.w(TAG, "TCP network write error");
                sendRST(tcb, payloadSize, responseBuffer);
                return;
            }
            tcb.myAcknowledgementNum = tcpHeader.sequenceNumber + payloadSize;
            tcb.theirAcknowledgementNum = tcpHeader.acknowledgementNumber;
            Packet referencePacket = tcb.referencePacket;
            referencePacket.updateTCPBuffer(responseBuffer, (byte) TCPHeader.ACK,
                    tcb.mySequenceNum, tcb.myAcknowledgementNum, 0);
            responseBuffer.position(referencePacket.IP_TRAN_SIZE);
        }
        offerResponse(responseBuffer);
    }

    private void sendRST(TCB tcb, int prevPayloadSize, ByteBuffer buffer) {
        tcb.referencePacket.updateTCPBuffer(buffer, (byte) TCPHeader.RST, 0,
                tcb.myAcknowledgementNum + prevPayloadSize, 0);
        buffer.position(tcb.referencePacket.IP_TRAN_SIZE);
        offerResponse(buffer);
        TCB.closeTCB(tcb);
    }

    private void closeCleanly(TCB tcb, ByteBuffer buffer) {
        ByteBufferPool.release(buffer);
        TCB.closeTCB(tcb);
    }

    private void offerResponse(ByteBuffer buffer) {
        if (!QueueUtils.offer(outputQueue, buffer, metrics, "network_to_device_queue", 100)) {
            ByteBufferPool.release(buffer);
        }
    }
}
