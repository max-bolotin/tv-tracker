package com.tvtracker.match;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public record ProviderTextResponse(String provider, String content, int httpStatus,
                                   String finishReason, String usage) {
    private static final Logger log = LoggerFactory.getLogger(ProviderTextResponse.class);

    public void logRejected(String rejection) {
        String preview = content == null ? "" : content.substring(0, Math.min(200, content.length()))
                .replace('\r', ' ').replace('\n', ' ');
        log.debug("AI match provider={} status={} finish_reason={} usage={} message.content.empty={} "
                        + "content.preview={} rejection={}",
                provider, httpStatus, finishReason, usage, content == null || content.isBlank(), preview, rejection);
    }
}
