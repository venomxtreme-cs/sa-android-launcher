package me.nillerusr;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Minimal protobuf writer/reader - only the wire types the Steam Connection
 * Manager messages actually use (varint, 64-bit, length-delimited).
 *
 * Steam ships no Android client API, so the CM protocol is spoken directly.
 * Field numbers below were read from SteamKit's generated protobufs
 * (SteamMsgBase.cs / SteamMsgClientServerLogin.cs / SteamMsgClientServer.cs).
 */
public final class SteamProto
{
    private SteamProto() {}

    public static final class Writer
    {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(256);

        public Writer varint(long value)
        {
            while (true)
            {
                int b = (int) (value & 0x7F);
                value >>>= 7;
                if (value != 0)
                {
                    out.write(b | 0x80);
                }
                else
                {
                    out.write(b);
                    break;
                }
            }
            return this;
        }

        /** uint32/int32 field; zero is the proto default and is dropped. */
        public Writer field(int fieldId, long value)
        {
            if (value != 0)
            {
                varint(((long) fieldId << 3) | 0);
                varint(value);
            }
            return this;
        }

        public Writer bool(int fieldId, boolean value)
        {
            return value ? field(fieldId, 1) : this;
        }

        /** fixed64 field. */
        public Writer fixed64(int fieldId, long value)
        {
            if (value != 0)
            {
                varint(((long) fieldId << 3) | 1);
                for (int i = 0; i < 8; i++)
                    out.write((int) ((value >>> (8 * i)) & 0xFF));
            }
            return this;
        }

        /** Length-delimited bytes/string field. */
        public Writer bytes(int fieldId, byte[] value)
        {
            if (value != null && value.length > 0)
            {
                varint(((long) fieldId << 3) | 2);
                varint(value.length);
                out.write(value, 0, value.length);
            }
            return this;
        }

        public Writer string(int fieldId, String value)
        {
            if (value != null && !value.isEmpty())
                return bytes(fieldId, value.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        public byte[] toByteArray()
        {
            return out.toByteArray();
        }
    }

    public static final class Reader
    {
        private final byte[] buffer;
        private int pos;
        private final int end;

        public Reader(byte[] buffer)
        {
            this(buffer, 0, buffer.length);
        }

        public Reader(byte[] buffer, int offset, int length)
        {
            this.buffer = buffer;
            this.pos = offset;
            this.end = offset + length;
        }

        public boolean hasMore()
        {
            return pos < end;
        }

        /** Returns the raw tag key: field number in the high bits, wire type in the low 3. */
        public int readTag()
        {
            return (int) readVarint();
        }

        public int field(int tag)
        {
            return tag >>> 3;
        }

        public int wireType(int tag)
        {
            return tag & 7;
        }

        public long readVarint()
        {
            long result = 0;
            int shift = 0;
            while (true)
            {
                if (pos >= end)
                    throw new IllegalStateException("truncated varint");
                int b = buffer[pos++] & 0xFF;
                result |= ((long) (b & 0x7F)) << shift;
                if ((b & 0x80) == 0)
                    return result;
                shift += 7;
                if (shift > 63)
                    throw new IllegalStateException("varint overflow");
            }
        }

        public long readFixed64()
        {
            long v = 0;
            for (int i = 0; i < 8; i++)
                v |= ((long) (buffer[pos++] & 0xFF)) << (8 * i);
            return v;
        }

        public byte[] readBytes()
        {
            int len = (int) readVarint();
            if (len < 0 || pos + len > end)
                throw new IllegalStateException("truncated bytes");
            byte[] out = new byte[len];
            System.arraycopy(buffer, pos, out, 0, len);
            pos += len;
            return out;
        }

        public String readString()
        {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        public void skip(int wireType)
        {
            switch (wireType)
            {
                case 0: readVarint(); break;
                case 1: pos += 8; break;
                case 2: pos += (int) readVarint(); break;
                case 5: pos += 4; break;
                default: throw new IllegalStateException("wire type " + wireType);
            }
            if (pos > end)
                throw new IllegalStateException("truncated field");
        }
    }
}
