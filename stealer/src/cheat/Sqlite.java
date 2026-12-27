package cheat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal read-only SQLite 3 table reader: table B-trees, varints, serial types,
 * overflow chains, and column names parsed from sqlite_master DDL.
 */
public final class Sqlite {
    private final byte[] db;
    private final int pageSize;
    private final int usableSize;

    public Sqlite(Path path) throws IOException {
        this.db = Files.readAllBytes(path);
        if (db.length < 100 || !new String(db, 0, 15, StandardCharsets.US_ASCII).equals("SQLite format 3")) {
            throw new IOException("not an sqlite3 database");
        }
        int ps = u16(16);
        this.pageSize = (ps == 1) ? 65536 : ps;
        int reserved = db[20] & 0xFF;
        this.usableSize = pageSize - reserved;
    }

    public List<Map<String, String>> readTable(String table) throws IOException {
        List<Map<String, String>> master = new ArrayList<>();
        for (List<Object> r : readBTreeRows(1, false)) {
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < r.size() && i < 5; i++) {
                String key = new String[]{"type", "name", "tbl_name", "rootpage", "sql"}[i];
                Object v = r.get(i);
                m.put(key, (v instanceof byte[]) ? Base64Wrap.encode((byte[]) v) : (v == null ? "" : String.valueOf(v)));
            }
            master.add(m);
        }
        int root = -1;
        List<String> columns = new ArrayList<>();
        for (Map<String, String> row : master) {
            if (!"table".equals(row.get("type"))) continue;
            if (!table.equals(row.get("name"))) continue;
            root = Integer.parseInt(row.getOrDefault("rootpage", "0"));
            columns = parseColumnNames(row.getOrDefault("sql", ""));
            break;
        }
        if (root <= 0) throw new IOException("table not found: " + table);

        List<List<Object>> rows = readBTreeRows(root, true);
        List<Map<String, String>> out = new ArrayList<>(rows.size());
        for (List<Object> r : rows) {
            Map<String, String> obj = new LinkedHashMap<>();
            for (int i = 0; i < r.size(); i++) {
                String key = (i < columns.size()) ? columns.get(i) : "col" + i;
                Object v = r.get(i);
                obj.put(key, (v instanceof byte[]) ? Base64Wrap.encode((byte[]) v) : (v == null ? "" : String.valueOf(v)));
            }
            out.add(obj);
        }
        return out;
    }

    private List<List<Object>> readBTreeRows(int pageNo, boolean dataValues) throws IOException {
        List<List<Object>> out = new ArrayList<>();
        walkPage(pageNo, dataValues, out, 0);
        return out;
    }

    private void walkPage(int pageNo, boolean dataValues, List<List<Object>> out, int depth) throws IOException {
        if (depth > 40) return;
        int off = (pageNo - 1) * pageSize;
        if (off < 0 || off + 8 > db.length) return;
        int type = db[off] & 0xFF;
        int headerLen = (pageNo == 1) ? 100 : 0;
        int cellCount = u16(off + 3 + headerLen);
        if (cellCount > 10000) return;
        int ptrBase = off + headerLen + ((type == 0x0D) ? 8 : 12);

        if (type == 0x05) { // interior table page
            for (int i = 0; i < cellCount; i++) {
                int p = ptrBase + i * 2;
                if (p + 2 > db.length) break;
                int cell = u16(p);
                if (cell + 4 > db.length) continue;
                int child = ((db[off + cell] & 0xFF) << 24) | ((db[off + cell + 1] & 0xFF) << 16)
                        | ((db[off + cell + 2] & 0xFF) << 8) | (db[off + cell + 3] & 0xFF);
                walkPage(child, dataValues, out, depth + 1);
            }
            int right = ((db[off + 8] & 0xFF) << 24) | ((db[off + 9] & 0xFF) << 16)
                    | ((db[off + 10] & 0xFF) << 8) | (db[off + 11] & 0xFF);
            if (right > 0) walkPage(right, dataValues, out, depth + 1);
            return;
        }
        if (type != 0x0D) return; // index/overflow/non-table

        int maxLocal = usableSize - 35;
        int minLocal = ((usableSize - 12) * 32 / 255) - 23;
        for (int i = 0; i < cellCount; i++) {
            int p = ptrBase + i * 2;
            if (p + 2 > db.length) break;
            int cell = u16(p);
            if (cell < headerLen || cell >= db.length) continue;
            int cursor = off + cell;
            long payloadLen = varint(cursor);
            cursor += varintLen(db, cursor);
            cursor += varintLen(db, cursor); // rowid
            if (cursor >= db.length || payloadLen <= 0 || payloadLen > 64L * 1024 * 1024) continue;

            int local;
            if (payloadLen <= maxLocal) local = (int) payloadLen;
            else {
                int surplus = minLocal + (int) ((payloadLen - minLocal) % (usableSize - 4));
                local = (surplus <= maxLocal) ? surplus : minLocal;
            }
            if (cursor + local > db.length) continue;
            byte[] payload;
            if (local == payloadLen) {
                payload = Arrays.copyOfRange(db, cursor, cursor + local);
            } else {
                payload = new byte[(int) payloadLen];
                System.arraycopy(db, cursor, payload, 0, local);
                int firstOverflow = ((db[cursor + local] & 0xFF) << 24) | ((db[cursor + local + 1] & 0xFF) << 16)
                        | ((db[cursor + local + 2] & 0xFF) << 8) | (db[cursor + local + 3] & 0xFF);
                int copied = local - 4;
                int chain = firstOverflow;
                int hops = 0;
                while (chain > 0 && copied < payload.length && hops++ < 4096) {
                    int pOff = (chain - 1) * pageSize;
                    if (pOff < 0 || pOff + 4 > db.length) break;
                    int take = Math.min(usableSize - 4, payload.length - copied);
                    System.arraycopy(db, pOff + 4, payload, copied, take);
                    copied += take;
                    chain = ((db[pOff] & 0xFF) << 24) | ((db[pOff + 1] & 0xFF) << 16)
                            | ((db[pOff + 2] & 0xFF) << 8) | (db[pOff + 3] & 0xFF);
                }
                if (copied < payload.length) continue;
            }
            List<Object> rec = parseRecord(payload);
            if (rec != null) out.add(rec);
        }
    }

    private static List<Object> parseRecord(byte[] p) {
        try {
            int pos = 0;
            long headerSize = varint(p, pos);
            if (headerSize < 1 || headerSize > p.length) return null;
            int hEnd = pos + (int) headerSize;
            List<Long> serials = new ArrayList<>();
            while (pos < hEnd) {
                serials.add(varint(p, pos));
                pos += varintLen(p, pos);
            }
            List<Object> values = new ArrayList<>(serials.size());
            int body = hEnd;
            for (long s : serials) {
                if (body > p.length) return null;
                if (s == 0) { values.add(null); }
                else if (s == 1 || s == 2 || s == 3 || s == 4 || s == 5 || s == 6) {
                    int n = (int) ((s <= 2) ? 1 : (s <= 4) ? 2 : (s <= 5) ? 3 : 4);
                    if (body + n > p.length) return null;
                    long v = 0;
                    for (int k = 0; k < n; k++) v |= (long) (p[body + k] & 0xFF) << (8 * k);
                    if (s <= 2 && (v & (1L << (8 * n - 1))) != 0) v -= (1L << (8 * n));
                    values.add(v);
                    body += n;
                } else if (s == 7) {
                    if (body + 8 > p.length) return null;
                    values.add(Double.longBitsToDouble(read64(p, body)));
                    body += 8;
                } else if (s == 8 || s == 9) {
                    values.add(s - 8);
                } else if (s >= 12) {
                    int n = (int) (((s % 2) == 0) ? (s - 12) / 2 : (s - 13) / 2);
                    if (body + n > p.length || n > 32 * 1024 * 1024) return null;
                    byte[] blob = Arrays.copyOfRange(p, body, body + n);
                    values.add((s % 2 == 1) ? new String(blob, StandardCharsets.UTF_8) : blob);
                    body += n;
                } else {
                    return null;
                }
            }
            return values;
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> parseColumnNames(String ddl) {
        List<String> cols = new ArrayList<>();
        if (ddl == null) return cols;
        int open = ddl.indexOf('(');
        int close = ddl.lastIndexOf(')');
        if (open < 0 || close <= open) return cols;
        String inner = ddl.substring(open + 1, close);
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '"') quoted = !quoted;
            if (!quoted) {
                if (c == '(') depth++;
                else if (c == ')') depth--;
                else if (c == ',' && depth == 0) { addColumn(cols, cur.toString()); cur.setLength(0); continue; }
            }
            cur.append(c);
        }
        addColumn(cols, cur.toString());
        return cols;
    }

    private static void addColumn(List<String> cols, String part) {
        String t = part.trim();
        if (t.isEmpty()) return;
        String up = t.toUpperCase();
        for (String skip : new String[]{"PRIMARY", "UNIQUE", "CHECK", "FOREIGN", "CONSTRAINT"}) {
            if (up.startsWith(skip)) return;
        }
        String name;
        if (t.startsWith("\"")) name = t.substring(1, Math.max(1, t.indexOf('"', 1)));
        else if (t.startsWith("`")) name = t.substring(1, Math.max(1, t.indexOf('`', 1)));
        else if (t.startsWith("[")) name = t.substring(1, Math.max(1, t.indexOf(']', 1)));
        else {
            int end = 0;
            while (end < t.length() && (Character.isLetterOrDigit(t.charAt(end)) || t.charAt(end) == '_')) end++;
            name = t.substring(0, end);
        }
        if (!name.isEmpty()) cols.add(name);
    }

    private int u16(int at) { return ((db[at] & 0xFF) << 8) | (db[at + 1] & 0xFF); }

    private static long varint(byte[] p, int at) {
        long v = 0;
        for (int i = 0; i < 9; i++) {
            if (at + i >= p.length) break;
            v = (v << 7) | (p[at + i] & 0x7F);
            if ((p[at + i] & 0x80) == 0) break;
        }
        return v;
    }

    private long varint(int at) { return varint(db, at); }

    private static int varintLen(byte[] p, int at) {
        int i = 0;
        while (at + i < p.length && i < 9) {
            if ((p[at + i] & 0x80) == 0) return i + 1;
            i++;
        }
        return Math.min(9, p.length - at);
    }

    private static long read64(byte[] p, int at) {
        long v = 0;
        for (int i = 0; i < 8; i++) v |= (long) (p[at + i] & 0xFF) << (8 * i);
        return v;
    }

    private static final class Base64Wrap {
        static String encode(byte[] b) { return java.util.Base64.getEncoder().encodeToString(b); }
    }
}
