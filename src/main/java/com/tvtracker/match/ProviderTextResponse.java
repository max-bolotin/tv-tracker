package com.tvtracker.match;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public record ProviderTextResponse(String provider, String content, int httpStatus,
                                   String finishReason, String usage) {
    private static final Logger log = LoggerFactory.getLogger(ProviderTextResponse.class);

    public void logRejected(String rejection) {
        log.warn("AI match provider={} status={} finish_reason={} usage={} rejection={}",
                provider, httpStatus, finishReason, usage, rejection);
    }
}
