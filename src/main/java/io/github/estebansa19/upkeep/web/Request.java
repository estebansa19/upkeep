package io.github.estebansa19.upkeep.web;

import java.util.HashMap;
import java.util.Map;

/** What a page sent: the query and the JSON body, as plain values. */
record Request(Map<String, String> query, Map<String, Object> body) {
    /** A mistake in the request, explained to the person using the page. */
    static final class Bad extends RuntimeException {
        private static final long serialVersionUID = 1;
        Bad(String message) { super(message); }
    }

    String text(String name) {
        Object v = body.containsKey(name) ? body.get(name) : query.get(name);
        if (v == null) throw new Bad("\"" + name + "\" is missing");
        return String.valueOf(v);
    }

    int number(String name) {
        try { return (int) Double.parseDouble(text(name)); } catch (NumberFormatException e) { throw new Bad("\"" + name + "\" should be a number"); }
    }

    boolean yes(String name) { return Boolean.parseBoolean(text(name)); }

    /** The object under {@code name}, with text values. */
    Map<String, String> texts(String name) {
        if (!(body.get(name) instanceof Map<?, ?> m)) throw new Bad("\"" + name + "\" is missing");
        Map<String, String> out = new HashMap<>();
        m.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
        return out;
    }
}
