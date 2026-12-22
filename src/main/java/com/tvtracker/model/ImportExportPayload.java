package com.tvtracker.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonAlias;
import java.util.List;
import java.util.Map;

/** Human-friendly import/export format. */
public class ImportExportPayload {

    public Integer version;

    @JsonProperty("shows")
    public List<ImportShow> shows;

    @JsonProperty("watchlist_shows")
    public List<ImportShow> watchlistShows;

    @JsonProperty("up_to_date_shows")
    public List<ImportShow> upToDateShows;

    @JsonProperty("finished_shows")
    public List<ImportShow> finishedShows;

    @JsonProperty("stopped_shows")
    public List<ImportShow> stoppedShows;

    public List<MovieEntry> movies;

    public static class ImportShow {
        public String title;
        public Integer year;
        @JsonProperty("total_seasons")
        @JsonAlias("totalSeasons")
        public Integer totalSeasons;
        @JsonProperty("tmdb_id")        public Long tmdbId;
        @JsonProperty("tvmaze_id")      public Long tvmazeId;
        @JsonProperty("imdb_id")        public String imdbId;
        @JsonProperty("poster_path")    public String posterPath;
        public String overview;
        @JsonProperty("production_status") public String productionStatus;
        @JsonProperty("imdb_rating")
        @JsonAlias("imdbRating")
        public String imdbRating;
        @JsonProperty("tmdb_rating")
        @JsonAlias("tmdbRating")
        public Double tmdbRating;
        @JsonProperty("rt_rating")
        @JsonAlias("rtRating")
        public String rtRating;
        @JsonProperty("ratings_updated_at")
        @JsonAlias("ratingsUpdatedAt")
        public String ratingsUpdatedAt;
        @JsonProperty("rating_last_fetched")
        @JsonAlias("ratingLastFetched")
        public String ratingLastFetched;
        @JsonProperty("personal_rating")
        @JsonAlias("personalRating")
        public Double personalRating;
        public Map<String, Integer> ratingAspects;
        public List<Actor> cast;

        @JsonProperty("watched_seasons")
        public List<Integer> watchedSeasons;

        /** Full episode-level detail — present in exports, optional in hand-written imports */
        @JsonProperty("seasons")
        public List<SeasonDetail> seasons;

        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }
        public Integer getYear() { return year; }
        public void setYear(Integer year) { this.year = year; }
        public Long getTmdbId() { return tmdbId; }
        public void setTmdbId(Long tmdbId) { this.tmdbId = tmdbId; }
        public Long getTvmazeId() { return tvmazeId; }
        public void setTvmazeId(Long tvmazeId) { this.tvmazeId = tvmazeId; }
        public String getImdbId() { return imdbId; }
        public void setImdbId(String imdbId) { this.imdbId = imdbId; }
        public String getPosterPath() { return posterPath; }
        public void setPosterPath(String posterPath) { this.posterPath = posterPath; }
        public String getOverview() { return overview; }
        public void setOverview(String overview) { this.overview = overview; }
        public String getProductionStatus() { return productionStatus; }
        public void setProductionStatus(String productionStatus) { this.productionStatus = productionStatus; }
        public List<Integer> getWatchedSeasons() { return watchedSeasons; }
        public void setWatchedSeasons(List<Integer> watchedSeasons) { this.watchedSeasons = watchedSeasons; }
        public List<SeasonDetail> getSeasons() { return seasons; }
        public void setSeasons(List<SeasonDetail> seasons) { this.seasons = seasons; }
    }

    public static class SeasonDetail {
        public int number;
        public List<EpisodeDetail> episodes;
        @JsonProperty("imdb_rating")
        @JsonAlias("imdbRating")
        public String imdbRating;
        @JsonProperty("rt_rating")
        @JsonAlias("rtRating")
        public String rtRating;
        @JsonProperty("ratings_updated_at")
        @JsonAlias("ratingsUpdatedAt")
        public String ratingsUpdatedAt;

        public int getNumber() { return number; }
        public void setNumber(int number) { this.number = number; }
        public List<EpisodeDetail> getEpisodes() { return episodes; }
        public void setEpisodes(List<EpisodeDetail> episodes) { this.episodes = episodes; }
    }

    public static class EpisodeDetail {
        public int number;
        public String name;
        public boolean watched;
        @JsonProperty("air_date")
        public String airDate;

        public int getNumber() { return number; }
        public void setNumber(int number) { this.number = number; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public boolean isWatched() { return watched; }
        public void setWatched(boolean watched) { this.watched = watched; }
        public String getAirDate() { return airDate; }
        public void setAirDate(String airDate) { this.airDate = airDate; }
    }

    public List<ImportShow> getShows() { return shows; }
    public void setShows(List<ImportShow> shows) { this.shows = shows; }
    public List<ImportShow> getWatchlistShows() { return watchlistShows; }
    public void setWatchlistShows(List<ImportShow> watchlistShows) { this.watchlistShows = watchlistShows; }
    public List<ImportShow> getUpToDateShows() { return upToDateShows; }
    public void setUpToDateShows(List<ImportShow> upToDateShows) { this.upToDateShows = upToDateShows; }
    public List<ImportShow> getFinishedShows() { return finishedShows; }
    public void setFinishedShows(List<ImportShow> finishedShows) { this.finishedShows = finishedShows; }
    public List<ImportShow> getStoppedShows() { return stoppedShows; }
    public void setStoppedShows(List<ImportShow> stoppedShows) { this.stoppedShows = stoppedShows; }
}
