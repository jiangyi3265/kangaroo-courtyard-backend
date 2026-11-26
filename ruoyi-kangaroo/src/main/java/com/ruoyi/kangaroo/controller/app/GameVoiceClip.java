package com.ruoyi.kangaroo.controller.app;

import java.util.Base64;
import org.springframework.http.*;
import com.ruoyi.common.exception.ServiceException;

final class GameVoiceClip {
    private GameVoiceClip() {}
    static ResponseEntity<byte[]> response(String value) {
        int at = value.indexOf(';');
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff").contentType(MediaType.parseMediaType(value.substring(0, at)))
                .body(Base64.getDecoder().decode(value.substring(at + 1)));
    }
    static String audioMime(byte[] b)
    {
        if (b.length >= 12)
        {
            if ((b[0] == 'I' && b[1] == 'D' && b[2] == '3') || ((b[0] & 255) == 255 && (b[1] & 224) == 224)) return "audio/mpeg";
            if (b[0] == 0x1a && b[1] == 0x45 && b[2] == (byte) 0xdf && b[3] == (byte) 0xa3) return "audio/webm";
            if (b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return "audio/mp4";
            if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'A') return "audio/wav";
        }
        throw new ServiceException("录音格式不支持，请重新录制", 400);
    }
}
