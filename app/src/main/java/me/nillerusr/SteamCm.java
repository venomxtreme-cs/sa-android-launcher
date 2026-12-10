package me.nillerusr;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.Locale;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Steam Connection Manager client for Android.
 *
 * The retail Steamworks SDK is desktop-only and owner-locked, so this speaks the
 * CM protocol directly: a TLS WebSocket to cm0-steam.steampowered.com, protobuf
 * messages framed SteamKit-style, ClientLogon, then
 * ClientGetAppOwnershipTicket for Counter-Strike: Source (app 240).
 *
 * The result is a ticket minted by *this* session - the phone's own Steam login -
 * not one replayed from a PC. That is the difference between a server accepting
 * the ticket and Valve cancelling it ~100 s in.
 *
 * Framing (verified against SteamKit2 WebSocketConnection / MsgHdrProtoBuf):
 *   ws binary frame = [int32 LE msgType|0x80000000]
 *                     [int32 LE headerLength]
 *                     [CMsgProtoBufHeader protobuf]
 *                     [message body protobuf]
 */
public final class SteamCm
{
    public static final int APPID_CSS = 240;

    private static final int EMSG_CLIENT_LOGON = 5514;
    private static final int EMSG_CLIENT_LOGON_RESPONSE = 751;
    private static final int EMSG_CLIENT_LOGGED_OFF = 757;
    private static final int EMSG_CLIENT_HEARTBEAT = 703;
    private static final int EMSG_CLIENT_GET_APP_OWNERSHIP_TICKET = 857;
    private static final int EMSG_CLIENT_GET_APP_OWNERSHIP_TICKET_RESPONSE = 858;

    private static final int PROTO_MASK = 0x80000000;

    private static final int PROTOCOL_VERSION = 65580;
    private static final int CLIENT_PACKAGE_VERSION = 1771;
    private static final int EOSTYPE_ANDROID = 16;

    /**
     * Steam hands out CM endpoints per cell through ISteamDirectory; the old
     * static cmN-steam.steampowered.com names no longer resolve anywhere. The
     * list below is only a seed for the case where the directory itself is
     * unreachable - the real connect always asks for a fresh list first.
     */
    private static final String[][] CM_SEEDS = {
            { "cmp1-lhr1.steamserver.net", "27019" },
            { "cmp2-lhr1.steamserver.net", "27019" },
            { "cmp1-lhr1.steamserver.net", "27020" },
            { "cmp2-lhr1.steamserver.net", "27020" },
    };

    private static final String CM_DIRECTORY =
            "https://api.steampowered.com/ISteamDirectory/GetCMListForConnect/v1"
                    + "?cellid=0&cmtype=websockets";

    private static volatile String[][] cachedEndpoints;

    /** { host, port } pairs, freshest available, directory first then seeds. */
    private static String[][] cmEndpoints()
    {
        String[][] cached = cachedEndpoints;
        if (cached != null)
            return cached;

        java.util.ArrayList<String[]> endpoints = new java.util.ArrayList<String[]>();

        java.net.HttpURLConnection connection = null;
        InputStream stream = null;
        try
        {
            java.net.URL url = new java.net.URL(CM_DIRECTORY);
            connection = (java.net.HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("User-Agent", "Valve/Steam HTTP Client 1.0");

            if (connection.getResponseCode() != 200)
                throw new IOException("directory HTTP " + connection.getResponseCode());

            stream = connection.getInputStream();
            ByteArrayOutputStream body = new ByteArrayOutputStream(4096);
            byte[] chunk = new byte[2048];
            while (body.size() < 65536)
            {
                int read = stream.read(chunk);
                if (read < 0)
                    break;
                body.write(chunk, 0, read);
            }

            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("\"endpoint\"\\s*:\\s*\"([^\"]+)\"")
                    .matcher(body.toString("UTF-8"));

            while (matcher.find() && endpoints.size() < 8)
            {
                String endpoint = matcher.group(1);
                int colon = endpoint.lastIndexOf(':');
                if (colon <= 0)
                    continue;
                endpoints.add(new String[] {
                        endpoint.substring(0, colon),
                        endpoint.substring(colon + 1) });
            }

            status("directory " + endpoints.size() + " endpoints");
        }
        catch (Exception discoveryFailure)
        {
            status("directory failed (" + discoveryFailure + "), using seeds");
        }
        finally
        {
            try
            {
                if (stream != null)
                    stream.close();
            }
            catch (IOException ignored)
            {
            }
            if (connection != null)
                connection.disconnect();
        }

        if (endpoints.isEmpty())
        {
            cachedEndpoints = CM_SEEDS;
            return CM_SEEDS;
        }

        String[][] result = endpoints.toArray(new String[endpoints.size()][]);
        cachedEndpoints = result;
        return result;
    }

    private void connect() throws IOException
    {
        String[][] endpoints = cmEndpoints();
        IOException last = null;
        StringBuilder tried = new StringBuilder();

        for (String[] endpoint : endpoints)
        {
            String host = endpoint[0];
            int port;
            try
            {
                port = Integer.parseInt(endpoint[1]);
            }
            catch (NumberFormatException badPort)
            {
                continue;
            }

            try
            {
                status("connecting " + host + ":" + port);

                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket s = (SSLSocket) factory.createSocket();
                s.connect(new InetSocketAddress(host, port), 15000);
                s.setSoTimeout(20000);
                s.startHandshake();

                in = s.getInputStream();
                out = s.getOutputStream();
                socket = s;

                handshake(host, port);
                status("connected " + host + ":" + port);
                return;
            }
            catch (IOException e)
            {
                last = e;
                tried.append(host).append(':').append(port).append(' ')
                        .append(e.getClass().getSimpleName());
                if (e.getMessage() != null)
                    tried.append('(').append(e.getMessage()).append(')');
                tried.append("; ");
                closeQuietly();
            }
        }

        throw new IOException("no CM reachable: "
                + (tried.length() > 0 ? tried.toString() : "empty endpoint list"),
                last != null ? last : new IOException("none"));
    }

    /** Outcome of a logon attempt. */
    public static final class LogonResult
    {
        public final long steamId;
        public final String accountName;
        public final boolean needsGuardCode;
        public final String message;

        LogonResult(long steamId, String accountName, boolean needsGuardCode, String message)
        {
            this.steamId = steamId;
            this.accountName = accountName;
            this.needsGuardCode = needsGuardCode;
            this.message = message;
        }
    }

    private static volatile String lastStatus = "idle";

    public static String getLastStatus()
    {
        return lastStatus;
    }

    private static void status(String text)
    {
        lastStatus = text;
        System.out.println("[steamcm] " + text);
    }

    //----------------------------------------------------------------------------------------
    // WebSocket transport
    //----------------------------------------------------------------------------------------
    private final SecureRandom random = new SecureRandom();
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;

    private long steamId;
    private int sessionId;
    private long nextJobId;

    private void handshake(String host, int port) throws IOException
    {
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        String key = android.util.Base64.encodeToString(nonce, android.util.Base64.NO_WRAP);

        String hostHeader = port == 443 ? host : host + ":" + port;

        String request =
                "GET /cmsocket/ HTTP/1.1\r\n" +
                "Host: " + hostHeader + "\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: " + key + "\r\n" +
                "Sec-WebSocket-Version: 13\r\n" +
                "User-Agent: Valve/Steam HTTP Client 1.0\r\n" +
                "\r\n";
        out.write(request.getBytes("US-ASCII"));
        out.flush();

        // Read the response head.
        ByteArrayOutputStream head = new ByteArrayOutputStream(512);
        int matched = 0;
        while (matched < 4)
        {
            int b = in.read();
            if (b < 0)
                throw new IOException("websocket handshake closed");
            head.write(b);
            matched = (b == (matched == 0 || matched == 2 ? '\r' : '\n')) ? matched + 1 : 0;
            if (head.size() > 8192)
                throw new IOException("websocket handshake too large");
        }

        String response = head.toString("US-ASCII");
        if (!response.startsWith("HTTP/1.1 101") && !response.startsWith("HTTP/1.0 101"))
            throw new IOException("websocket refused: " + response.split("\r\n")[0]);
    }

    private void sendFrame(byte[] payload) throws IOException
    {
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
        frame.write(0x82);                      // FIN + binary
        int len = payload.length;
        if (len < 126)
        {
            frame.write(0x80 | len);
        }
        else if (len <= 0xFFFF)
        {
            frame.write(0x80 | 126);
            frame.write((len >> 8) & 0xFF);
            frame.write(len & 0xFF);
        }
        else
        {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--)
                frame.write((int) (((long) len >>> (8 * i)) & 0xFF));
        }

        byte[] mask = new byte[4];
        random.nextBytes(mask);
        frame.write(mask, 0, 4);
        for (int i = 0; i < len; i++)
            frame.write(payload[i] ^ mask[i & 3]);

        out.write(frame.toByteArray());
        out.flush();
    }

    private byte[] readFrame() throws IOException
    {
        while (true)
        {
            int b0 = in.read();
            if (b0 < 0)
                throw new IOException("socket closed");
            int b1 = in.read();
            if (b1 < 0)
                throw new IOException("socket closed");

            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;

            if (len == 126)
            {
                len = ((long) (in.read() & 0xFF) << 8) | (in.read() & 0xFF);
            }
            else if (len == 127)
            {
                len = 0;
                for (int i = 0; i < 8; i++)
                    len = (len << 8) | (in.read() & 0xFF);
            }

            byte[] mask = null;
            if (masked)
            {
                mask = new byte[4];
                readFully(mask, 4);
            }

            if (len < 0 || len > 1 << 20)
                throw new IOException("frame too large: " + len);

            byte[] payload = new byte[(int) len];
            readFully(payload, (int) len);

            if (mask != null)
                for (int i = 0; i < payload.length; i++)
                    payload[i] ^= mask[i & 3];

            if (opcode == 0x8)
                throw new IOException("server closed the connection");
            if (opcode == 0x9)
            {
                // ping -> pong
                ByteArrayOutputStream pong = new ByteArrayOutputStream(payload.length + 6);
                pong.write(0x8A);
                pong.write(0x80 | payload.length);
                byte[] mask2 = new byte[4];
                random.nextBytes(mask2);
                pong.write(mask2, 0, 4);
                for (int i = 0; i < payload.length; i++)
                    pong.write(payload[i] ^ mask2[i & 3]);
                out.write(pong.toByteArray());
                out.flush();
                continue;
            }
            if (opcode == 0x1 || opcode == 0x2)
                return payload;
        }
    }

    private void readFully(byte[] buffer, int length) throws IOException
    {
        int off = 0;
        while (off < length)
        {
            int read = in.read(buffer, off, length - off);
            if (read < 0)
                throw new IOException("socket closed mid-frame");
            off += read;
        }
    }

    //----------------------------------------------------------------------------------------
    // CM messages
    //----------------------------------------------------------------------------------------
    private static final class CmMessage
    {
        int msgType;
        long headerSteamId;
        int headerSessionId;
        long jobIdTarget;
        byte[] body;
    }

    private long newJobId()
    {
        if (nextJobId == 0)
            nextJobId = random.nextLong() & 0x7FFFFFFFFFFFFFFFL;
        return ++nextJobId;
    }

    private void send(int msgType, byte[] body, long jobIdSource)
            throws IOException
    {
        SteamProto.Writer header = new SteamProto.Writer();
        if (steamId != 0)
            header.fixed64(1, steamId);             // steamid
        if (sessionId != 0)
            header.field(2, sessionId);             // client_sessionid
        if (jobIdSource != 0)
            header.fixed64(10, jobIdSource);        // jobid_source

        byte[] headerBytes = header.toByteArray();

        ByteArrayOutputStream frame = new ByteArrayOutputStream(headerBytes.length + body.length + 8);
        int msgWord = msgType | PROTO_MASK;
        for (int i = 0; i < 4; i++)
            frame.write((msgWord >>> (8 * i)) & 0xFF);
        for (int i = 0; i < 4; i++)
            frame.write((headerBytes.length >>> (8 * i)) & 0xFF);
        frame.write(headerBytes, 0, headerBytes.length);
        frame.write(body, 0, body.length);

        sendFrame(frame.toByteArray());
    }

    private CmMessage readCmMessage() throws IOException
    {
        byte[] payload = readFrame();
        if (payload.length < 8)
            throw new IOException("short CM frame");

        int msgWord = (payload[0] & 0xFF) | ((payload[1] & 0xFF) << 8)
                | ((payload[2] & 0xFF) << 16) | ((payload[3] & 0xFF) << 24);
        int headerLen = (payload[4] & 0xFF) | ((payload[5] & 0xFF) << 8)
                | ((payload[6] & 0xFF) << 16) | ((payload[7] & 0xFF) << 24);

        if (headerLen < 0 || 8 + headerLen > payload.length)
            throw new IOException("bad header length");

        CmMessage message = new CmMessage();
        message.msgType = msgWord & ~PROTO_MASK;

        SteamProto.Reader header = new SteamProto.Reader(payload, 8, headerLen);
        while (header.hasMore())
        {
            int tag = header.readTag();
            int field = header.field(tag);
            int wire = header.wireType(tag);
            if (field == 1 && wire == 1)
                message.headerSteamId = header.readFixed64();
            else if (field == 2 && wire == 0)
                message.headerSessionId = (int) header.readVarint();
            else if (field == 11 && wire == 1)
                message.jobIdTarget = header.readFixed64();
            else
                header.skip(wire);
        }

        int bodyLen = payload.length - 8 - headerLen;
        message.body = new byte[bodyLen];
        System.arraycopy(payload, 8 + headerLen, message.body, 0, bodyLen);
        return message;
    }

    /** Reads until the wanted message type arrives, answering heartbeats on the way. */
    private CmMessage waitFor(int wantedType, long jobId, long timeoutMs) throws IOException
    {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true)
        {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0)
                throw new IOException("timed out waiting for CM message " + wantedType);

            socket.setSoTimeout((int) Math.max(250, Math.min(left, 20000)));

            CmMessage message;
            try
            {
                message = readCmMessage();
            }
            catch (java.net.SocketTimeoutException timeout)
            {
                continue;
            }

            if (message.msgType == EMSG_CLIENT_HEARTBEAT)
            {
                send(EMSG_CLIENT_HEARTBEAT, new byte[0], 0);
                deadline = System.currentTimeMillis() + timeoutMs;
                continue;
            }

            if (message.msgType == EMSG_CLIENT_LOGGED_OFF && wantedType != EMSG_CLIENT_LOGGED_OFF)
                throw new IOException("CM logged us off: " + parseEresult(message.body));

            if (message.msgType != wantedType)
                continue;

            if (jobId != 0 && message.jobIdTarget != 0 && message.jobIdTarget != jobId)
                continue;

            return message;
        }
    }

    private static int parseEresult(byte[] body)
    {
        try
        {
            SteamProto.Reader reader = new SteamProto.Reader(body);
            while (reader.hasMore())
            {
                int tag = reader.readTag();
                if (reader.field(tag) == 1 && reader.wireType(tag) == 0)
                    return (int) reader.readVarint();
                reader.skip(reader.wireType(tag));
            }
        }
        catch (RuntimeException ignored)
        {
        }
        return -1;
    }

    /** CMsgClientLogOnResponse field 10 - a finer reason than the plain EResult. */
    private static int parseEresultExtended(byte[] body)
    {
        try
        {
            SteamProto.Reader reader = new SteamProto.Reader(body);
            while (reader.hasMore())
            {
                int tag = reader.readTag();
                int field = reader.field(tag);
                int wire = reader.wireType(tag);
                if (field == 10 && wire == 0)
                    return (int) reader.readVarint();
                reader.skip(wire);
            }
        }
        catch (RuntimeException ignored)
        {
        }
        return 0;
    }

    /** Turns an EResult into something a person can act on. */
    private static String describe(int eresult, int extended, String account, int passwordLength)
    {
        switch (eresult)
        {
            case 5:
                return "Steam says the account or password is wrong (EResult 5). "
                        + "Sent account '" + account + "', password " + passwordLength
                        + " chars. The account must be the login name, not the profile name.";
            case 3:
                return "Steam rejected the logon as malformed (EResult 3"
                        + (extended > 0 ? ", extended " + extended : "") + ")";
            case 2:
                return "logon failed (EResult 2"
                        + (extended > 0 ? ", extended " + extended : "") + ")";
            case 84:
                return "too many attempts, Steam is rate limiting this IP (EResult 84) - wait";
            case 85:
                return "Steam throttled the logon (EResult 85) - wait a minute";
            case 27:
                return "this account is banned from logging in here (EResult 27)";
            default:
                return "logon failed: EResult " + eresult
                        + (extended > 0 ? " (extended " + extended + ")" : "");
        }
    }

    //----------------------------------------------------------------------------------------
    // Public API
    //----------------------------------------------------------------------------------------

    /**
     * Logs in and mints the ticket.
     *
     * @param accessToken a saved refresh/access token, or null to use account + password
     */
    public LogonResult logon(String accountName, String password, String guardCode, String accessToken)
            throws IOException
    {
        connect();

        SteamProto.Writer body = new SteamProto.Writer();
        body.field(1, PROTOCOL_VERSION);
        body.field(5, CLIENT_PACKAGE_VERSION);
        body.string(6, "english");
        body.field(7, EOSTYPE_ANDROID);
        body.bool(8, accessToken == null || accessToken.isEmpty());
        body.bytes(30, machineId());

        if (accessToken != null && !accessToken.isEmpty())
        {
            body.string(50, accountName);
            body.string(108, accessToken);
        }
        else
        {
            body.string(50, accountName);
            body.string(51, password);
            if (guardCode != null && !guardCode.isEmpty())
            {
                body.string(84, guardCode);       // email guard code
                body.string(101, guardCode);      // authenticator code
            }
        }

        long jobId = newJobId();
        send(EMSG_CLIENT_LOGON, body.toByteArray(), jobId);

        CmMessage response = waitFor(EMSG_CLIENT_LOGON_RESPONSE, jobId, 30000);
        int eresult = parseEresult(response.body);
        int extended = parseEresultExtended(response.body);

        if (response.headerSteamId != 0)
            steamId = response.headerSteamId;
        if (response.headerSessionId != 0)
            sessionId = response.headerSessionId;

        // EResult 63 = AccountLoginDeniedNeedTwoFactor, 65 = NeedTwoFactorCode.
        if (eresult == 63 || eresult == 65)
            return new LogonResult(0, accountName, true,
                    "Steam Guard code required (EResult " + eresult + ")");

        if (eresult != 1)
            return new LogonResult(0, accountName, false, describe(eresult, extended, accountName,
                    password != null ? password.length() : 0));

        if (steamId == 0)
            return new LogonResult(0, accountName, false, "logon returned no SteamID");

        status(String.format(Locale.US, "logged on %d", steamId));
        return new LogonResult(steamId, accountName, false, "ok");
    }

    /** Requests the app ownership ticket for app 240. */
    public byte[] requestOwnershipTicket() throws IOException
    {
        SteamProto.Writer body = new SteamProto.Writer();
        body.field(1, APPID_CSS);

        long jobId = newJobId();
        send(EMSG_CLIENT_GET_APP_OWNERSHIP_TICKET, body.toByteArray(), jobId);

        CmMessage response = waitFor(EMSG_CLIENT_GET_APP_OWNERSHIP_TICKET_RESPONSE, jobId, 30000);

        SteamProto.Reader reader = new SteamProto.Reader(response.body);
        int eresult = -1;
        byte[] ticket = null;
        while (reader.hasMore())
        {
            int tag = reader.readTag();
            int field = reader.field(tag);
            int wire = reader.wireType(tag);
            if (field == 1 && wire == 0)
                eresult = (int) reader.readVarint();
            else if (field == 3 && wire == 2)
                ticket = reader.readBytes();
            else
                reader.skip(wire);
        }

        if (eresult != 1)
            throw new IOException("ownership ticket refused: EResult " + eresult);
        if (ticket == null || ticket.length == 0)
            throw new IOException("ownership ticket empty");

        status("ticket " + ticket.length + " bytes");
        return ticket;
    }

    /**
     * Builds the blob the Source client puts on the wire:
     * [steamid64 little-endian][app ownership ticket].
     */
    public byte[] buildConnectBlob(byte[] ticket)
    {
        byte[] blob = new byte[8 + ticket.length];
        for (int i = 0; i < 8; i++)
            blob[i] = (byte) ((steamId >>> (8 * i)) & 0xFF);
        System.arraycopy(ticket, 0, blob, 8, ticket.length);
        return blob;
    }

    public long getSteamId()
    {
        return steamId;
    }

    /**
     * Drains inbound traffic without expecting anything specific: answers
     * heartbeats and keeps the socket alive between ticket mints.
     */
    public void pump(int timeoutMs)
    {
        try
        {
            socket.setSoTimeout(Math.max(250, timeoutMs));
            while (true)
            {
                CmMessage message = readCmMessage();
                if (message.msgType == EMSG_CLIENT_HEARTBEAT)
                    send(EMSG_CLIENT_HEARTBEAT, new byte[0], 0);
                else if (message.msgType == EMSG_CLIENT_LOGGED_OFF)
                    throw new IOException("CM logged us off");
            }
        }
        catch (java.net.SocketTimeoutException timeout)
        {
            // nothing to do - this is the normal exit
        }
        catch (IOException e)
        {
            status("pump: " + e.getMessage());
        }
    }

    /** The client reads this file via cl_steamticket_file (default steamticket.bin in cstrike/). */
    public static void writeTicketFile(File gameDir, byte[] blob) throws IOException
    {
        File cstrike = new File(gameDir, "cstrike");
        if (!cstrike.exists())
            cstrike.mkdirs();
        File target = new File(cstrike, "steamticket.bin");
        FileOutputStream stream = new FileOutputStream(target);
        try
        {
            stream.write(blob);
            stream.flush();
        }
        finally
        {
            stream.close();
        }
        status("wrote " + target.getAbsolutePath() + " (" + blob.length + " bytes)");
    }

    private byte[] machineId()
    {
        // Stable per install: the CM uses it only for the "remember this computer" guard.
        return "vxcs-android-0001".getBytes();
    }

    public void close()
    {
        closeQuietly();
    }

    private void closeQuietly()
    {
        try
        {
            if (socket != null)
                socket.close();
        }
        catch (IOException ignored)
        {
        }
        socket = null;
        in = null;
        out = null;
    }

    /** One-shot helper: logon, mint, write. Returns the SteamID or 0 on failure. */
    public static long mintTicketBlocking(File gameDir, String account, String password,
                                          String guard, String token)
    {
        SteamCm cm = new SteamCm();
        try
        {
            LogonResult result = cm.logon(account, password, guard, token);
            if (result.steamId == 0)
            {
                status("logon failed: " + result.message);
                return 0;
            }

            byte[] ticket = cm.requestOwnershipTicket();
            writeTicketFile(gameDir, cm.buildConnectBlob(ticket));
            return result.steamId;
        }
        catch (Exception e)
        {
            status("mint failed: " + e);
            return 0;
        }
        finally
        {
            cm.close();
        }
    }
}
