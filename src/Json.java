import java.util.*;
import java.util.stream.Collectors;

final class Json {
    static String encode(Object value) {
        return switch (value) {
            case null -> "null";
            case String string -> quote(string);
            case Number number -> number.toString();
            case Boolean bool -> bool.toString();
            case Map<?, ?> map -> map.entrySet().stream()
                    .map(e -> quote(e.getKey().toString()) + ":" + encode(e.getValue()))
                    .collect(Collectors.joining(",", "{", "}"));
            case Iterable<?> list -> {
                var parts = new ArrayList<String>();
                list.forEach(item -> parts.add(encode(item)));
                yield "[" + String.join(",", parts) + "]";
            }
            case Store.Product product -> encode(Map.of("sku", product.sku(), "name", product.name()));
            case Store.Summary summary -> encode(Map.of("added", summary.added(), "duplicates", summary.duplicates(),
                    "invalid", summary.invalid(), "errors", summary.errors()));
            default -> throw new IllegalArgumentException("Unsupported result type");
        };
    }

    private static String quote(String string) {
        var out = new StringBuilder("\"");
        for (int i = 0; i < string.length(); i++) {
            char ch = string.charAt(i);
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (ch < 32) out.append(String.format("\\u%04x", (int) ch));
                    else out.append(ch);
                }
            }
        }
        return out.append('"').toString();
    }
}
