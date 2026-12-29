/*
 **Copyright (C) 2017  xfalcon
 **
 **This program is free software: you can redistribute it and/or modify
 **it under the terms of the GNU General Public License as published by
 **the Free Software Foundation, either version 3 of the License, or
 **(at your option) any later version.
 **
 **This program is distributed in the hope that it will be useful,
 **but WITHOUT ANY WARRANTY; without even the implied warranty of
 **MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 **GNU General Public License for more details.
 **
 **You should have received a copy of the GNU General Public License
 **along with this program.  If not, see <http://www.gnu.org/licenses/>.
 **
 */

package com.github.xfalcon.vhosts.vservice;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.util.LogUtils;
import org.xbill.DNS.*;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class DnsChange {

    static final String TAG = DnsChange.class.getSimpleName();

    private static final class RuleMaps {
        final Map<String, String> v4;
        final Map<String, String> v6;

        RuleMaps(Map<String, String> v4, Map<String, String> v6) {
            this.v4 = v4;
            this.v6 = v6;
        }
    }

    private static volatile RuleMaps CURRENT_MAPS =
            new RuleMaps(new ConcurrentHashMap<>(), new ConcurrentHashMap<>());

    public static ByteBuffer handle_dns_packet(Packet packet) {
        try {
            RuleMaps maps = CURRENT_MAPS;
            ByteBuffer packet_buffer = packet.backingBuffer;
            packet_buffer.mark();
            byte[] tmp_bytes = new byte[packet_buffer.remaining()];
            packet_buffer.get(tmp_bytes);
            packet_buffer.reset();
            Message message = new Message(tmp_bytes);
            org.xbill.DNS.Record question = message.getQuestion();
            Map<String, String> domainsIpMap;
            int type = question.getType();
            if (type == Type.A) {
                domainsIpMap = maps.v4;
            } else if (type == Type.AAAA) {
                domainsIpMap = maps.v6;
            } else {
                return null;
            }
            Name queryDomain = question.getName();
            String queryString = queryDomain.toString().toLowerCase(Locale.ROOT);
            LogUtils.d(TAG, "query: " + question.getType() + " :" + queryString);
            if (!domainsIpMap.containsKey(queryString)) {
                queryString = "." + queryString;
                int j = 0;
                while (true) {
                    int i = queryString.indexOf(".", j);
                    if (i == -1) {
                        return null;
                    }
                    String str = queryString.substring(i);
                    if (".".equals(str) || "".equals(str)) {
                        return null;
                    }
                    if (domainsIpMap.containsKey(str)) {
                        queryString = str;
                        break;
                    }
                    j = i + 1;
                }
            }
            InetAddress address = Address.getByAddress(domainsIpMap.get(queryString));
            org.xbill.DNS.Record record;
            if (type == Type.A) {
                record = new ARecord(queryDomain, 1, 86400, address);
            } else {
                record = new AAAARecord(queryDomain, 1, 86400, address);
            }
            message.addRecord(record, 1);
            message.getHeader().setFlag(Flags.QR);
            packet_buffer.limit(packet_buffer.capacity());
            packet_buffer.put(message.toWire());
            packet_buffer.limit(packet_buffer.position());
            packet_buffer.reset();
            packet.swapSourceAndDestination();
            packet.updateUDPBuffer(packet_buffer, packet_buffer.remaining());
            packet_buffer.position(packet_buffer.limit());
            LogUtils.d(TAG, "hit: " + question.getType() + " :" + queryDomain + " :" + address.getHostAddress());
            return packet_buffer;
        } catch (Exception e) {
            LogUtils.d(TAG, "dns hook error", e);
            return null;
        }
    }

    /**
     * Atomically replaces the active rule set with the enabled records from SQLite.
     *
     * @return number of loaded rules.
     */
    public static synchronized int loadHostRules(List<HostRule> rules) {
        Map<String, String> v4 = new ConcurrentHashMap<>();
        Map<String, String> v6 = new ConcurrentHashMap<>();
        if (rules != null) {
            for (HostRule rule : rules) {
                if (rule == null || !rule.isEnabled()) {
                    continue;
                }
                try {
                    String ip = rule.getIp();
                    InetAddress address = Address.getByAddress(ip);
                    String key = rule.getMatchKey().toLowerCase(Locale.ROOT);
                    if (address instanceof Inet6Address) {
                        v6.put(key, address.getHostAddress());
                    } else if (address instanceof Inet4Address) {
                        v4.put(key, address.getHostAddress());
                    } else {
                        LogUtils.w(TAG, "Skipping unsupported address family: " + rule.getDomain());
                    }
                } catch (Exception e) {
                    LogUtils.w(TAG, "Skipping invalid host rule: " + rule.getDomain() + " -> " + rule.getIp());
                }
            }
        }
        CURRENT_MAPS = new RuleMaps(v4, v6);
        LogUtils.d(TAG, "Loaded host rules v4=" + v4.size() + " v6=" + v6.size());
        return v4.size() + v6.size();
    }
}
