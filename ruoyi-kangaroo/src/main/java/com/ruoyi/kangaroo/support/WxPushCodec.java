package com.ruoyi.kangaroo.support;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.*;
import org.w3c.dom.*;
import com.fasterxml.jackson.databind.ObjectMapper;

final class WxPushCodec {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static boolean verified(String supplied, String token, String timestamp, String nonce, String encrypted) throws Exception {
        if (supplied == null || token == null || token.isEmpty() || timestamp == null || nonce == null) return false;
        return MessageDigest.isEqual(utf8(supplied), utf8(signature(token, timestamp, nonce, encrypted)));
    }

    static String signature(String token, String timestamp, String nonce, String encrypted) throws Exception {
        List<String> parts = new ArrayList<>(Arrays.asList(token, timestamp, nonce));
        if (encrypted != null) parts.add(encrypted);
        Collections.sort(parts);
        byte[] hash = MessageDigest.getInstance("SHA-1").digest(utf8(String.join("", parts)));
        return org.apache.commons.codec.binary.Hex.encodeHexString(hash); 
    }

    private static Cipher cipher(String key, int mode) throws Exception {
        byte[] raw = Base64.getDecoder().decode(key);
        if (raw.length != 32) throw new GeneralSecurityException();
        Cipher aes = Cipher.getInstance("AES/CBC/NoPadding");
        aes.init(mode, new SecretKeySpec(raw, "AES"), new IvParameterSpec(raw, 0, 16));
        return aes;
    }

    static String encrypt(String message, String key, String appId) throws Exception {
        if (appId == null || appId.isEmpty()) throw new GeneralSecurityException();
        byte[] random = new byte[16], body = utf8(message), id = utf8(appId);
        RANDOM.nextBytes(random);
        int length = 20 + body.length + id.length, pad = 32 - length % 32;
        byte[] packet = new byte[length + pad];
        ByteBuffer.wrap(packet).put(random).putInt(body.length).put(body).put(id);
        Arrays.fill(packet, length, packet.length, (byte)pad);
        return Base64.getEncoder().encodeToString(cipher(key, Cipher.ENCRYPT_MODE).doFinal(packet));
    }

    static String decrypt(String encrypted, String key, String appId) throws Exception {
        byte[] data = cipher(key, Cipher.DECRYPT_MODE).doFinal(Base64.getDecoder().decode(encrypted));
        if (data.length < 32 || data.length % 32 != 0 || appId == null || appId.isEmpty()) throw new GeneralSecurityException();
        int pad = data[data.length - 1] & 255;
        if (pad < 1 || pad > 32) throw new GeneralSecurityException();
        for (int i = data.length-pad; i < data.length; i++) if (data[i] != pad) throw new GeneralSecurityException();
        int n = ByteBuffer.wrap(data, 16, 4).getInt();
        if (n < 0 || n > data.length-pad-20 ||
                !Arrays.equals(utf8(appId), Arrays.copyOfRange(data, 20+n, data.length-pad))) throw new GeneralSecurityException();
        return new String(data, 20, n, StandardCharsets.UTF_8);
    }

    static Map<String,String> parse(String body, boolean json) throws Exception {
        Map<String,String> fields = new LinkedHashMap<>();
        if (json) {
            com.fasterxml.jackson.databind.JsonNode root = JSON.readTree(body);
            if (!root.isObject()) throw new IOException();
            root.fields().forEachRemaining(e -> { if (e.getValue().isValueNode()) fields.put(e.getKey(), e.getValue().asText()); });
        } else {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
            Element root = f.newDocumentBuilder().parse(new ByteArrayInputStream(utf8(body))).getDocumentElement();
            if (!"xml".equals(root.getTagName())) throw new IOException();
            for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling())
                if (n instanceof Element) fields.put(n.getNodeName(), n.getTextContent());
        }
        return fields;
    }

    static String format(Map<String,Object> fields, boolean json) throws Exception {
        if (json) return JSON.writeValueAsString(fields);
        StringWriter out = new StringWriter();
        XMLStreamWriter xml = XMLOutputFactory.newFactory().createXMLStreamWriter(out);
        xml.writeStartElement("xml");
        for (Map.Entry<String,Object> e : fields.entrySet()) {
            xml.writeStartElement(e.getKey());
            xml.writeCharacters(e.getValue().toString());
            xml.writeEndElement();
        }
        xml.writeEndElement();
        xml.close();
        return out.toString();
    }
}
