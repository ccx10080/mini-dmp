package com.minidmp.governance.security.watermark;

import com.minidmp.governance.security.spi.WatermarkCodec;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 基于 Unicode 零宽字符的隐形数字水印编解码器：
 * - 使用 U+200B (ZERO WIDTH SPACE) 表示比特 0；
 * - 使用 U+200C (ZERO WIDTH NON-JOINER) 表示比特 1；
 * - 使用 U+200D (ZERO WIDTH JOINER) 作为帧起止定界符；
 * - 帧尾附加 8-bit CRC 校验和，确保复制粘贴到 Excel / 飞书 / 钉钉 / 邮件后仍可准确无损溯源。
 */
@Component
public class ZeroWidthWatermarkCodec implements WatermarkCodec {

    private static final char BIT_ZERO = '\u200B';
    private static final char BIT_ONE = '\u200C';
    private static final char SENTINEL = '\u200D';

    @Override
    public String codecName() {
        return "ZERO_WIDTH_UNICODE_CRC8";
    }

    @Override
    public String embed(String visibleText, String payload) {
        String base = visibleText == null ? "" : strip(visibleText);
        if (payload == null || payload.isBlank()) {
            return base;
        }
        String encoded = encodePayload(payload);
        if (base.isEmpty()) {
            return encoded;
        }
        // 将零宽水印帧嵌入首字符之后，避免首尾 trim() 误删水印
        int insertPos = Math.min(1, base.length());
        return base.substring(0, insertPos) + encoded + base.substring(insertPos);
    }

    @Override
    public Optional<String> extract(String text) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        int start = text.indexOf(SENTINEL);
        while (start >= 0) {
            int end = text.indexOf(SENTINEL, start + 1);
            if (end < 0) break;
            String frame = text.substring(start + 1, end);
            Optional<String> decoded = decodeFrame(frame);
            if (decoded.isPresent()) {
                return decoded;
            }
            start = text.indexOf(SENTINEL, end);
        }
        return Optional.empty();
    }

    @Override
    public String strip(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != BIT_ZERO && c != BIT_ONE && c != SENTINEL) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private String encodePayload(String payload) {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        int crc = crc8(bytes);
        StringBuilder sb = new StringBuilder((bytes.length + 1) * 8 + 2);
        sb.append(SENTINEL);
        for (byte b : bytes) {
            appendByte(sb, b & 0xFF);
        }
        appendByte(sb, crc);
        sb.append(SENTINEL);
        return sb.toString();
    }

    private Optional<String> decodeFrame(String frame) {
        StringBuilder bits = new StringBuilder(frame.length());
        for (int i = 0; i < frame.length(); i++) {
            char c = frame.charAt(i);
            if (c == BIT_ZERO) bits.append('0');
            else if (c == BIT_ONE) bits.append('1');
        }
        if (bits.length() < 16 || bits.length() % 8 != 0) {
            return Optional.empty();
        }
        int totalBytes = bits.length() / 8;
        byte[] raw = new byte[totalBytes - 1];
        for (int i = 0; i < totalBytes - 1; i++) {
            raw[i] = (byte) Integer.parseInt(bits.substring(i * 8, (i + 1) * 8), 2);
        }
        int expectedCrc = Integer.parseInt(bits.substring((totalBytes - 1) * 8, totalBytes * 8), 2);
        if (crc8(raw) != expectedCrc) {
            return Optional.empty();
        }
        return Optional.of(new String(raw, StandardCharsets.UTF_8));
    }

    private void appendByte(StringBuilder sb, int val) {
        for (int bit = 7; bit >= 0; bit--) {
            sb.append(((val >> bit) & 1) == 1 ? BIT_ONE : BIT_ZERO);
        }
    }

    private int crc8(byte[] data) {
        int crc = 0;
        for (byte b : data) {
            crc ^= (b & 0xFF);
            for (int i = 0; i < 8; i++) {
                crc = (crc & 0x80) != 0 ? ((crc << 1) ^ 0x07) & 0xFF : (crc << 1) & 0xFF;
            }
        }
        return crc;
    }
}
