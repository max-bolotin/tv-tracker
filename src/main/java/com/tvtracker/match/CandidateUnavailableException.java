package com.tvtracker.match;

public class CandidateUnavailableException extends RuntimeException {
    public CandidateUnavailableException(long tmdbId, String mediaType, Throwable cause) {
        super("Could not load candidate metadata for " + mediaType + ":" + tmdbId, cause);
    }
}
