package com.tvtracker.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class TrackedShow {
    public String id;           // internal UUID
    public Long tmdbId;
    public MediaType mediaType = MediaType.TV;
    public Long tvmazeId;
    public String imdbId;
    public String title;
    public Integer firstAirYear; // e.g. 2020, used for disambiguation
    public String posterPath;   // relative path or full URL
    public String overview;
    public int totalSeasons;
    public ProductionStatus productionStatus = ProductionStatus.ONGOING;
    public WatchStatus watchStatus = WatchStatus.NOT_WATCHED;
    public List<Season> seasons = new ArrayList<>();
    public List<Actor> cast = new ArrayList<>();
    public String imdbRating;        // e.g. "8.2" or null
    public Double tmdbRating;        // TMDB user average, separate from IMDb
    public String rtRating;          // e.g. "94%" or null
    public Double personalRating;     // 0.0-10.0 in 0.5 increments, null if unset
    public Map<String, Integer> ratingAspects;
    public String ratingsUpdatedAt;  // ISO-8601 date string, null if never fetched
    public String ratingLastFetched; // new: alias / per-scheduler marker, ISO-8601, nullable
    public Instant metadataLastRefreshedAt;
    @JsonIgnore public List<String> matchGenres = new ArrayList<>();
    @JsonIgnore public List<String> matchCreators = new ArrayList<>();
    @JsonIgnore public List<String> matchNetworks = new ArrayList<>();

    public TrackedShow() {}

    /** Shallow-copies metadata fields; does NOT copy id/watchStatus/personalRating (caller sets those). */
    public TrackedShow metaCopy() {
        TrackedShow c = new TrackedShow();
        c.tmdbId = this.tmdbId;
        c.mediaType = this.mediaType;
        c.tvmazeId = this.tvmazeId;
        c.imdbId = this.imdbId;
        c.title = this.title;
        c.firstAirYear = this.firstAirYear;
        c.posterPath = this.posterPath;
        c.overview = this.overview;
        c.totalSeasons = this.totalSeasons;
        c.productionStatus = this.productionStatus;
        c.watchStatus = this.watchStatus;
        c.imdbRating = this.imdbRating;
        c.tmdbRating = this.tmdbRating;
        c.rtRating = this.rtRating;
        c.ratingsUpdatedAt = this.ratingsUpdatedAt;
        c.ratingLastFetched = this.ratingLastFetched;
        c.metadataLastRefreshedAt = this.metadataLastRefreshedAt;
        c.matchGenres = this.matchGenres == null ? new ArrayList<>() : new ArrayList<>(this.matchGenres);
        c.matchCreators = this.matchCreators == null ? new ArrayList<>() : new ArrayList<>(this.matchCreators);
        c.matchNetworks = this.matchNetworks == null ? new ArrayList<>() : new ArrayList<>(this.matchNetworks);
        c.cast = new ArrayList<>();
        if (this.cast != null) {
            for (Actor actor : this.cast) {
                c.cast.add(new Actor(actor.name, actor.profilePath, actor.linkUrl));
            }
        }
        c.seasons = new ArrayList<>();
        if (this.seasons != null) {
            for (Season s : this.seasons) {
                Season sc = new Season(s.number);
                sc.imdbRating = s.imdbRating;
                sc.rtRating = s.rtRating;
                sc.ratingsUpdatedAt = s.ratingsUpdatedAt;
                sc.episodes = new ArrayList<>();
                if (s.episodes != null) {
                    for (Episode e : s.episodes) {
                        Episode ec = new Episode(e.number, e.name, e.airDate);
                        ec.watched = e.watched;
                        sc.episodes.add(ec);
                    }
                }
                c.seasons.add(sc);
            }
        }
        return c;
    }

    // --- Tier recalculation logic ---
    public void recalculateStatus() {
        if (watchStatus == WatchStatus.DROPPED) return;

        boolean anyWatched = seasons.stream().anyMatch(s -> s.episodes != null && s.episodes.stream().anyMatch(e -> e.watched));
        boolean allWatched = seasons.stream()
                .filter(s -> s.episodes != null && !s.episodes.isEmpty())
                .allMatch(Season::allWatched);
        boolean hasAnyNonEmptySeason = seasons.stream()
                .anyMatch(s -> s.episodes != null && !s.episodes.isEmpty());
        allWatched = hasAnyNonEmptySeason && allWatched;

        if (!anyWatched) {
            watchStatus = WatchStatus.NOT_WATCHED;
        } else if (allWatched && productionStatus == ProductionStatus.ENDED) {
            watchStatus = WatchStatus.FINISHED;
        } else if (allWatched && productionStatus == ProductionStatus.ONGOING) {
            watchStatus = WatchStatus.UP_TO_DATE;
        } else {
            watchStatus = WatchStatus.WATCHING_NOW;
        }
    }

    // Getters/setters
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public Long getTmdbId() { return tmdbId; }
    public void setTmdbId(Long tmdbId) { this.tmdbId = tmdbId; }
    public MediaType getMediaType() { return mediaType; }
    @JsonSetter(value = "mediaType", nulls = Nulls.SKIP)
    public void setMediaType(MediaType mediaType) { this.mediaType = mediaType; }
    public Long getTvmazeId() { return tvmazeId; }
    public void setTvmazeId(Long tvmazeId) { this.tvmazeId = tvmazeId; }
    // Kept intentionally for future compatibility (e.g. storing IMDB ratings / integration).
    // Currently, the codebase accesses the public field directly, but these accessors
    // may be used by frameworks or future features. Do not remove unless refactoring
    // the model to use private fields and property access throughout.
    public String getImdbId() { return imdbId; }
    public void setImdbId(String imdbId) { this.imdbId = imdbId; }
    public String getImdbRating() { return imdbRating; }
    public void setImdbRating(String imdbRating) { this.imdbRating = imdbRating; }
    public Double getTmdbRating() { return tmdbRating; }
    public void setTmdbRating(Double tmdbRating) { this.tmdbRating = tmdbRating; }
    public String getRtRating() { return rtRating; }
    public void setRtRating(String rtRating) { this.rtRating = rtRating; }
    public Double getPersonalRating() { return personalRating; }
    public void setPersonalRating(Double personalRating) { this.personalRating = personalRating; }
    public Map<String, Integer> getRatingAspects() { return ratingAspects; }
    public void setRatingAspects(Map<String, Integer> ratingAspects) { this.ratingAspects = ratingAspects; }
    public String getRatingsUpdatedAt() { return ratingsUpdatedAt; }
    public void setRatingsUpdatedAt(String ratingsUpdatedAt) { this.ratingsUpdatedAt = ratingsUpdatedAt; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getPosterPath() { return posterPath; }
    public void setPosterPath(String posterPath) { this.posterPath = posterPath; }
    public String getOverview() { return overview; }
    public void setOverview(String overview) { this.overview = overview; }
    public int getTotalSeasons() { return totalSeasons; }
    public void setTotalSeasons(int totalSeasons) { this.totalSeasons = totalSeasons; }
    public ProductionStatus getProductionStatus() { return productionStatus; }
    public void setProductionStatus(ProductionStatus productionStatus) { this.productionStatus = productionStatus; }
    public WatchStatus getWatchStatus() { return watchStatus; }
    public void setWatchStatus(WatchStatus watchStatus) { this.watchStatus = watchStatus; }
    public List<Season> getSeasons() { return seasons; }
    public void setSeasons(List<Season> seasons) { this.seasons = seasons; }
    public List<Actor> getCast() { return cast; }
    public void setCast(List<Actor> cast) { this.cast = cast; }
}
