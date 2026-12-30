package io.github.estebansa19.upkeep.nbt;

import java.io.*;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Minimal NBT codec. Tags map to plain Java values:
 * Byte, Short, Integer, Long, Float, Double, byte[], String, {@link NbtList}, compound = LinkedHashMap, int[], long[].
 */
public final class Nbt {
    private Nbt() {}

    public static final byte END = 0, BYTE = 1, SHORT = 2, INT = 3, LONG = 4, FLOAT = 5, DOUBLE = 6, BYTE_ARRAY = 7,
        STRING = 8, LIST = 9, COMPOUND = 10, INT_ARRAY = 11, LONG_ARRAY = 12;

    /** Reads an uncompressed or gzip-compressed root compound. */
    public static Map<String, Object> read(byte[] raw) throws IOException {
        if (raw.length > 1 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b)
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(raw))) { raw = in.readAllBytes(); }
        return read(raw, raw.length, Set.of());
    }

    /** Reads a root compound from the start of {@code raw}, leaving out tags called one of {@code skipped}: most of a chunk is light. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> read(byte[] raw, int length, Set<String> skipped) throws IOException {
        Reader in = new Reader(ByteBuffer.wrap(raw, 0, length), skipped);
        try {
            byte t = in.data.get();
            if (t != COMPOUND) throw new IOException("root tag is not a compound (type " + t + ")");
            in.text();
            return (Map<String, Object>) in.payload(COMPOUND, 0);
        } catch (BufferUnderflowException e) {
            throw new EOFException("the NBT ends too early");
        }
    }

    public static Map<String, Object> readFile(java.nio.file.Path p) throws IOException {
        return read(java.nio.file.Files.readAllBytes(p));
    }

    private static final class Reader {
        /** The same few names and block ids come up millions of times, so the last ones are kept. Threads may overwrite each other's. */
        private static final String[] KNOWN = new String[1 << 13];

        final ByteBuffer data; // big endian, as NBT is
        final Set<String> skipped;

        Reader(ByteBuffer data, Set<String> skipped) {
            this.data = data;
            this.skipped = skipped;
        }

        Object payload(byte t, int depth) throws IOException {
            if (depth > 512) throw new IOException("NBT nested too deeply");
            switch (t) {
                case BYTE: return data.get();
                case SHORT: return data.getShort();
                case INT: return data.getInt();
                case LONG: return data.getLong();
                case FLOAT: return data.getFloat();
                case DOUBLE: return data.getDouble();
                case BYTE_ARRAY: { byte[] b = new byte[length(1)]; data.get(b); return b; }
                case STRING: return text();
                case LIST: {
                    byte et = data.get();
                    int n = length(0);
                    NbtList l = new NbtList(et);
                    for (int i = 0; i < n; i++) l.add(payload(et, depth + 1));
                    return l;
                }
                case COMPOUND: {
                    Map<String, Object> m = new LinkedHashMap<>();
                    for (byte ct; (ct = data.get()) != END; ) {
                        String name = text();
                        if (skipped.contains(name)) skip(ct, depth + 1);
                        else m.put(name, payload(ct, depth + 1));
                    }
                    return m;
                }
                case INT_ARRAY: { int[] a = new int[length(4)]; data.asIntBuffer().get(a); move(a.length * 4); return a; }
                case LONG_ARRAY: { long[] a = new long[length(8)]; data.asLongBuffer().get(a); move(a.length * 8); return a; }
                default: throw new IOException("bad tag type " + t);
            }
        }

        private void skip(byte t, int depth) throws IOException {
            switch (t) {
                case BYTE_ARRAY: move(length(1)); break;
                case INT_ARRAY: move(length(4) * 4); break;
                case LONG_ARRAY: move(length(8) * 8); break;
                default: payload(t, depth);
            }
        }

        private void move(int bytes) { data.position(data.position() + bytes); }

        /** The number of elements that follow, each at least this many bytes. */
        private int length(int size) throws IOException {
            int n = data.getInt();
            if (n < 0 || n > 64 * 1024 * 1024) throw new IOException("bad NBT length " + n);
            if ((long) n * size > data.remaining()) throw new EOFException("the NBT ends too early");
            return n;
        }

        private String text() throws IOException {
            int from = data.position(), n = data.getShort() & 0xffff, start = from + 2, h = n;
            if (n > data.remaining()) throw new EOFException("the NBT ends too early");
            byte[] bytes = data.array();
            for (int i = start; i < start + n; i++) h = h * 31 + bytes[i];
            data.position(start + n);
            int slot = (h ^ h >>> 13) & KNOWN.length - 1;
            String known = KNOWN[slot];
            if (known != null && isSame(known, bytes, start, n)) return known;
            String text = new DataInputStream(new ByteArrayInputStream(bytes, from, n + 2)).readUTF();
            if (text.length() == n && n < 64) KNOWN[slot] = text; // short and plain ASCII
            return text;
        }

        private static boolean isSame(String text, byte[] bytes, int start, int n) {
            if (text.length() != n) return false;
            for (int i = 0; i < n; i++) if (text.charAt(i) != bytes[start + i]) return false;
            return true;
        }
    }

    public static byte typeOf(Object o) {
        if (o instanceof Byte) return BYTE;
        if (o instanceof Short) return SHORT;
        if (o instanceof Integer) return INT;
        if (o instanceof Long) return LONG;
        if (o instanceof Float) return FLOAT;
        if (o instanceof Double) return DOUBLE;
        if (o instanceof byte[]) return BYTE_ARRAY;
        if (o instanceof String) return STRING;
        if (o instanceof NbtList) return LIST;
        if (o instanceof Map) return COMPOUND;
        if (o instanceof int[]) return INT_ARRAY;
        if (o instanceof long[]) return LONG_ARRAY;
        throw new IllegalArgumentException("not an NBT value: " + (o == null ? "null" : o.getClass()));
    }

    /** Uncompressed root compound with an empty name. */
    public static byte[] write(Map<String, Object> root) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeByte(COMPOUND);
        out.writeUTF("");
        writePayload(out, root);
        out.flush();
        return bos.toByteArray();
    }

    public static void writeFileGzip(java.nio.file.Path p, Map<String, Object> root) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) { gz.write(write(root)); }
        java.nio.file.Files.write(p, bos.toByteArray());
    }

    @SuppressWarnings("unchecked")
    private static void writePayload(DataOutput out, Object o) throws IOException {
        switch (typeOf(o)) {
            case BYTE: out.writeByte((Byte) o); break;
            case SHORT: out.writeShort((Short) o); break;
            case INT: out.writeInt((Integer) o); break;
            case LONG: out.writeLong((Long) o); break;
            case FLOAT: out.writeFloat((Float) o); break;
            case DOUBLE: out.writeDouble((Double) o); break;
            case BYTE_ARRAY: { byte[] b = (byte[]) o; out.writeInt(b.length); out.write(b); break; }
            case STRING: out.writeUTF((String) o); break;
            case LIST: {
                NbtList l = (NbtList) o;
                out.writeByte(l.isEmpty() ? l.elementType() : typeOf(l.get(0)));
                out.writeInt(l.size());
                for (Object e : l) writePayload(out, e);
                break;
            }
            case COMPOUND: {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) {
                    out.writeByte(typeOf(e.getValue()));
                    out.writeUTF(e.getKey());
                    writePayload(out, e.getValue());
                }
                out.writeByte(END);
                break;
            }
            case INT_ARRAY: { int[] a = (int[]) o; out.writeInt(a.length); for (int v : a) out.writeInt(v); break; }
            case LONG_ARRAY: { long[] a = (long[]) o; out.writeInt(a.length); for (long v : a) out.writeLong(v); break; }
            default: throw new IllegalStateException();
        }
    }

    // ------------------------------------------------------------ typed getters (null-safe)

    @SuppressWarnings("unchecked")
    public static Map<String, Object> compound(Object parent, String key) {
        Object o = parent instanceof Map<?, ?> m ? m.get(key) : null;
        return o instanceof Map<?, ?> ? (Map<String, Object>) o : null;
    }

    public static NbtList list(Object parent, String key) {
        Object o = parent instanceof Map<?, ?> m ? m.get(key) : null;
        return o instanceof NbtList l ? l : null;
    }

    public static String string(Object parent, String key) {
        Object o = parent instanceof Map<?, ?> m ? m.get(key) : null;
        return o instanceof String s ? s : null;
    }

    public static long number(Object parent, String key, long def) {
        Object o = parent instanceof Map<?, ?> m ? m.get(key) : null;
        return o instanceof Number n ? n.longValue() : def;
    }

    public static double decimal(Object parent, String key, double def) {
        Object o = parent instanceof Map<?, ?> m ? m.get(key) : null;
        return o instanceof Number n ? n.doubleValue() : def;
    }

    public static boolean has(Object parent, String key) {
        return parent instanceof Map<?, ?> m && m.containsKey(key);
    }

    /** Block position stored as int[3], a list of 3 numbers, or a compound {X,Y,Z}. */
    public static int[] pos(Object o) {
        if (o instanceof int[] a && a.length >= 3) return new int[] { a[0], a[1], a[2] };
        if (o instanceof NbtList l && l.size() >= 3 && l.get(0) instanceof Number) {
            return new int[] { (int) Math.floor(((Number) l.get(0)).doubleValue()), (int) Math.floor(((Number) l.get(1)).doubleValue()),
                (int) Math.floor(((Number) l.get(2)).doubleValue()) };
        }
        if (o instanceof Map<?, ?> m && m.get("X") instanceof Number x && m.get("Y") instanceof Number y && m.get("Z") instanceof Number z)
            return new int[] { x.intValue(), y.intValue(), z.intValue() };
        return null;
    }
}
