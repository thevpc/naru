package net.thevpc.naru.api.server;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * JSON-RPC stdio framing used by the ACP/IDE adapters. Reads both newline-delimited JSON
 * (ACP/IDE default) and LSP-style {@code Content-Length} frames, and writes one compact
 * JSON object per line.
 */
final class JsonRpcStdio {

    private final BufferedInputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();

    JsonRpcStdio(InputStream in, OutputStream out) {
        this.in = new BufferedInputStream(in);
        this.out = out;
    }

    NObjectElement read() throws IOException {
        while (true) {
            String first = readLine();
            if (first == null) return null;
            String trimmed = first.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                int length = parseLength(trimmed);
                String line;
                while ((line = readLine()) != null && !line.trim().isEmpty()) {
                    if (line.trim().toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                        length = parseLength(line.trim());
                    }
                }
                if (length < 0) throw new IOException("JSON-RPC frame has no valid Content-Length");
                byte[] bytes = in.readNBytes(length);
                if (bytes.length < length) return null;
                return parse(new String(bytes, StandardCharsets.UTF_8));
            }
            // newline-delimited JSON
            return parse(first);
        }
    }

    private int parseLength(String header) {
        int c = header.indexOf(':');
        if (c < 0) return -1;
        try {
            return Integer.parseInt(header.substring(c + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private NObjectElement parse(String json) throws IOException {
        try {
            NElement el = NElementReader.ofJson().read(json);
            NObjectElement o = el == null ? null : el.asObject().orNull();
            if (o == null) throw new IOException("JSON-RPC message is not a JSON object");
            return o;
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("invalid JSON-RPC message: " + e.getMessage(), e);
        }
    }

    private String readLine() throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) {
                if (buf.size() == 0) return null;
                return buf.toString(StandardCharsets.UTF_8);
            }
            if (b == '\n') {
                byte[] arr = buf.toByteArray();
                int len = arr.length;
                if (len > 0 && arr[len - 1] == '\r') len--;
                return new String(arr, 0, len, StandardCharsets.UTF_8);
            }
            buf.write(b);
        }
    }

    void write(NObjectElement message) {
        byte[] bytes = (compact(message) + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (writeLock) {
            try {
                out.write(bytes);
                out.flush();
            } catch (IOException ignored) {
                // a closed client is not an adapter failure
            }
        }
    }


    /** Compact JSON serializer (Nuts' JSON writer pretty-prints even in compact mode). */
    static String compact(NElement el) {
        if (el == null || el.isNull()) return "null";
        if (el.isAnyString()) return quote(el.asStringValue().orElse(""));
        if (el.isBoolean()) return Boolean.toString(Boolean.TRUE.equals(el.asBooleanValue().orNull()));
        if (el.isNumber()) {
            Number n = el.asNumberValue().orNull();
            return n == null ? "0" : n.toString();
        }
        if (el.isAnyArray()) {
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for (NElement child : el.asArray().get().children()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(compact(child));
            }
            return sb.append(']').toString();
        }
        if (el.isAnyObject()) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (net.thevpc.nuts.elem.NPairElement p : el.asObject().get().namedPairs()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(p.key().asStringValue().orElse(""))).append(':').append(compact(p.value()));
            }
            return sb.append('}').toString();
        }
        String s = el.asStringValue().orNull();
        return s == null ? quote(String.valueOf(el)) : quote(s);
    }

    private static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    static NObjectElement response(NElement id, NElement result) {
        return NElement.ofObjectBuilder()
                .set("jsonrpc", "2.0")
                .set("id", id == null ? NElement.ofNull() : id)
                .set("result", result == null ? NElement.ofNull() : result)
                .build();
    }

    static NObjectElement error(NElement id, int code, String message) {
        return NElement.ofObjectBuilder()
                .set("jsonrpc", "2.0")
                .set("id", id == null ? NElement.ofNull() : id)
                .set("error", NElement.ofObjectBuilder()
                        .set("code", code)
                        .set("message", message == null ? "error" : message)
                        .build())
                .build();
    }

    static NObjectElement notification(String method, NElement params) {
        return NElement.ofObjectBuilder()
                .set("jsonrpc", "2.0")
                .set("method", method)
                .set("params", params == null ? NElement.ofNull() : params)
                .build();
    }
}
