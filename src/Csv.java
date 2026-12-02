import java.io.*;
import java.util.*;

final class Csv {
    static List<List<String>> read(Reader source) throws IOException {
        var reader = new PushbackReader(new BufferedReader(source), 1);
        var rows = new ArrayList<List<String>>();
        var row = new ArrayList<String>();
        var field = new StringBuilder();
        boolean quoted = false;
        boolean closed = false;
        int value = reader.read();
        if (value != 0xfeff && value != -1) reader.unread(value);

        while ((value = reader.read()) != -1) {
            char ch = (char) value;
            if (quoted) {
                if (ch == '"') {
                    int next = reader.read();
                    if (next == '"') {
                        field.append('"');
                    } else {
                        quoted = false;
                        closed = true;
                        if (next != -1) reader.unread(next);
                    }
                } else {
                    field.append(ch);
                }
                continue;
            }
            if (ch == ',' || ch == '\r' || ch == '\n') {
                row.add(field.toString());
                field.setLength(0);
                closed = false;
                if (ch != ',') {
                    rows.add(row);
                    row = new ArrayList<>();
                    if (ch == '\r') {
                        int next = reader.read();
                        if (next != -1 && next != '\n') reader.unread(next);
                    }
                }
            } else if (closed) {
                throw new IllegalArgumentException("Unexpected text after a quoted CSV field.");
            } else if (ch == '"' && field.isEmpty()) {
                quoted = true;
            } else if (ch == '"') {
                throw new IllegalArgumentException("Unexpected quote in CSV field.");
            } else {
                field.append(ch);
            }
        }
        if (quoted) throw new IllegalArgumentException("Unclosed quoted CSV field.");
        if (!row.isEmpty() || !field.isEmpty() || closed) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }
}
