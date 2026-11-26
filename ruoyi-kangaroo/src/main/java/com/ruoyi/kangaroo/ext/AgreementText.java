package com.ruoyi.kangaroo.ext;

import org.springframework.web.util.HtmlUtils;

/** Measures the text a reader can see in a rich-text agreement. */
public final class AgreementText {
    private AgreementText() { }

    public static boolean hasMinimumText(String html, int minimum) {
        String body = html.replaceAll("(?s)<!--.*?-->", "")
                .replaceAll("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>", "")
                .replaceAll("<[^>]*>", "")
                .replaceAll("(?i)&nbsp;", " ");
        return HtmlUtils.htmlUnescape(body).codePoints()
                .filter(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c)
                        && Character.getType(c) != Character.FORMAT && !Character.isISOControl(c))
                .limit(minimum).count() == minimum;
    }
}
