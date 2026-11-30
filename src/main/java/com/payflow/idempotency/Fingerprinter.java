package com.payflow.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * FR-4.1 / FR-4.2: Idempotency-Key format (16-64 of A-Za-z0-9_-) and the
 * SHA-256 fingerprint over method, path and canonical request body
 * (JSON re-serialized with recursively sorted keys and no whitespace).
 */
@Component
public class Fingerprinter {

    public static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    private final ObjectMapper mapper = new ObjectMapper()
            .disable(SerializationFeature.INDENT_OUTPUT);

    public void requireValidKey(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) {
            throw new ApiProblemException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key must be 16-64 characters from A-Z a-z 0-9 _ -");
        }
    }

    public String fingerprint(String method, String path, String body) {
        String canonicalBody = canonicalize(body);
        String material = method + "\n" + path + "\n" + canonicalBody;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(material.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    String canonicalize(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode root = mapper.readTree(body);
            JsonNode canonical = sortNode(root);
            return mapper.writeValueAsString(canonical);
        } catch (Exception e) {
            // Non-JSON bodies canonicalize by trimmed text
            return body.trim();
        }
    }

    private JsonNode sortNode(JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> f = fields.next();
                sorted.put(f.getKey(), sortNode(f.getValue()));
            }
            ObjectNode out = mapper.createObjectNode();
            sorted.forEach(out::set);
            return out;
        }
        if (node.isArray()) {
            var out = mapper.createArrayNode();
            node.forEach(child -> out.add(sortNode(child)));
            return out;
        }
        return node;
    }
}
