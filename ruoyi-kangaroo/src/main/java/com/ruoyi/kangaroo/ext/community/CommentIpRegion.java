package com.ruoyi.kangaroo.ext.community;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import javax.servlet.http.HttpServletRequest;
import org.apache.http.conn.util.InetAddressUtils;

/** Offline, immutable snapshot. Only the province/country label leaves this class. */
public final class CommentIpRegion
{
    private static final CommentIpRegion INDEX = new CommentIpRegion();
    private final String[] labels;
    private final byte[] ipv4;
    private final byte[] ipv6;

    private CommentIpRegion()
    {
        InputStream resource = getClass().getResourceAsStream("/geo/comment-regions.bin.gz");
        if (resource == null) throw new IllegalStateException("Missing comment region index");
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(resource))))
        {
            labels = new String[in.readUnsignedShort()];
            for (int i = 0; i < labels.length; i++)
            {
                String label = in.readUTF();
                labels[i] = label.matches("[A-Z]{2}") ? new Locale("", label).getDisplayCountry(Locale.CHINA) : label;
            }
            ipv4 = readTable(in, 4);
            ipv6 = readTable(in, 16);
            if (in.read() != -1) throw new IOException("Unexpected data after comment region index");
        }
        catch (IOException e)
        {
            throw new IllegalStateException("Invalid comment region index", e);
        }
    }

    private static byte[] readTable(DataInputStream in, int addressWidth) throws IOException
    {
        byte[] table = new byte[Math.multiplyExact(in.readInt(), addressWidth + 2)];
        in.readFully(table);
        return table;
    }

    public static String fromRequest(HttpServletRequest request)
    {
        if (request == null) return null;
        InetAddress address = literal(request.getRemoteAddr());
        if (address != null && address.isLoopbackAddress())
        {
            // The local nginx replaces this header with its peer. X-Forwarded-For may include client input.
            address = literal(request.getHeader("X-Real-IP"));
        }
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isSiteLocalAddress() || address.isLinkLocalAddress() || address.isMulticastAddress())
            return null;
        byte[] key = address.getAddress();
        return INDEX.lookup(key);
    }

    private static InetAddress literal(String raw)
    {
        if (raw == null || raw.length() > 45) return null;
        if (!InetAddressUtils.isIPv4Address(raw)
                && (raw.indexOf(':') < 0 || !raw.matches("[a-fA-F0-9:.]+"))) return null;
        try
        {
            // IPv4 is already validated; a colon-containing numeric IPv6 literal cannot trigger DNS.
            return InetAddress.getByName(raw);
        }
        catch (UnknownHostException e)
        {
            return null;
        }
    }

    private String lookup(byte[] key)
    {
        int width = key.length;
        byte[] table = width == 4 ? ipv4 : ipv6;
        int stride = width + 2;
        int low = 0, high = table.length / stride;
        // Find the last range start <= key (empty labels encode unknown ranges).
        while (low < high)
        {
            int mid = (low + high) >>> 1;
            int pos = mid * stride;
            int cmp = 0;
            for (int i = 0; i < width && cmp == 0; i++)
                cmp = (table[pos + i] & 255) - (key[i] & 255);
            if (cmp <= 0) low = mid + 1;
            else high = mid;
        }
        if (low == 0) return null;
        int labelPos = (low - 1) * stride + width;
        int label = (table[labelPos] & 255) << 8 | (table[labelPos + 1] & 255);
        return label == 0 ? null : labels[label];
    }
}
