package com.mystipixel.royalskyblock.takeover;

import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/** One text per value, the same for equal values however a database returns them (1, 1.0 and 1.00; map order). */
public final class ValueText {

    private ValueText() {
    }

    public static String of(@Nullable Object value) {
        StringBuilder out = new StringBuilder();
        append(out, value);
        return out.toString();
    }

    private static void append(StringBuilder out, @Nullable Object value) {
        switch (value) {
            case null -> out.append('0');
            case Number number -> out.append("n").append(number(number));
            case Boolean flag -> out.append("b").append(flag);
            case Map<?, ?> map -> {
                Map<String, Object> sorted = new TreeMap<>();
                map.forEach((key, item) -> sorted.put(String.valueOf(key), item));
                out.append("{");
                sorted.forEach((key, item) -> {
                    part(out, key);
                    part(out, of(item));
                });
                out.append("}");
            }
            case Collection<?> list -> {
                out.append("[");
                list.forEach(item -> part(out, of(item)));
                out.append("]");
            }
            default -> out.append("s").append(value);
        }
    }

    // with its length, so no content can be mistaken for the next part
    private static void part(StringBuilder out, String text) {
        out.append(text.length()).append(':').append(text);
    }

    private static String number(Number number) {
        try {
            BigDecimal exact = number instanceof BigDecimal decimal ? decimal : new BigDecimal(number.toString());
            return exact.signum() == 0 ? "0" : exact.stripTrailingZeros().toString();
        } catch (NumberFormatException notFinite) {
            return number.toString();
        }
    }
}
