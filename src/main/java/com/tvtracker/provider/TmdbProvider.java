package com.tvtracker.provider;

import static org.slf4j.LoggerFactory.getLogger;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.tvtracker.exception.MovieNotFoundException;
import com.tvtracker.exception.UpstreamServiceException;
import com.tvtracker.model.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Component
public class TmdbProvider implements MetadataProvider {

    private final String apiKey;
    private final String baseUrl;
    private final String imageBaseUrl;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private final ObjectMapper mapper;

    public TmdbProvider(
            @Value("${app.tmdb.api-key}") String apiKey,
            @Value("${app.tmdb.base-url}") String baseUrl,
            @Value("${app.tmdb.image-base-url}") String imageBaseUrl,
            ObjectMapper mapper) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.imageBaseUrl = imageBaseUrl;
        this.mapper = mapper;
    }

    @jakarta.annotation.PostConstruct
    void logConfigStatus() {
        getLogger(TmdbProvider.class)
            .info("TMDB provider configured={}", isConfigured());
    }

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    public List<MovieSearchResult> searchMovies(String query) {
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/search/movie")
                    .queryParam("api_key", apiKey)
                    .queryParam("query", query)
                    .queryParam("include_adult", false)
                    .queryParam("language", "en-US")
                    .build()
                    .encode()
                    .toUriString();
            JsonNode root = get(url);
            List<MovieSearchResult> results = new ArrayList<>();
            for (JsonNode item : root.path("results")) {
                MovieSearchResult result = new MovieSearchResult();
                result.tmdbId = item.path("id").asLong();
                result.title = item.path("title").asText();
                result.releaseDate = textOrNull(item.path("release_date"));
                String posterPath = textOrNull(item.path("poster_path"));
                result.poster = posterPath == null ? null : imageBaseUrl + posterPath;
                result.overview = textOrNull(item.path("overview"));
                results.add(result);
            }
            return results;
        } catch (UpstreamServiceException e) {
            throw e;
        } catch (Exception e) {
            throw new UpstreamServiceException("TMDB movie search failed", e);
        }
    }

    public MovieEntry fetchMovieDetails(long tmdbId) {
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/movie/" + tmdbId)
                    .queryParam("api_key", apiKey)
                    .queryParam("append_to_response", "credits,external_ids")
                    .queryParam("language", "en-US")
                    .build()
                    .encode()
                    .toUriString();
            JsonNode root = getMovie(url, tmdbId);
            if (root.path("id").asLong(-1) != tmdbId) {
                throw new MovieNotFoundException(String.valueOf(tmdbId));
            }

            MovieEntry movie = new MovieEntry();
            movie.tmdbId = tmdbId;
            movie.title = textOrNull(root.path("title"));
            movie.overview = textOrNull(root.path("overview"));
            movie.matchGenres = names(root.path("genres"));
            movie.releaseDate = textOrNull(root.path("release_date"));
            int runtime = root.path("runtime").asInt(0);
            movie.runtime = runtime > 0 ? runtime : null;
            String posterPath = textOrNull(root.path("poster_path"));
            movie.poster = posterPath == null ? null : imageBaseUrl + posterPath;

            String externalImdbId = textOrNull(root.path("external_ids").path("imdb_id"));
            movie.imdbId = externalImdbId != null ? externalImdbId : textOrNull(root.path("imdb_id"));

            JsonNode cast = root.path("credits").path("cast");
            if (cast.isArray()) {
                for (JsonNode item : cast) {
                    if (movie.cast.size() >= 5) {
                        break;
                    }
                    String name = textOrNull(item.path("name"));
                    if (name == null) {
                        continue;
                    }
                    long personId = item.path("id").asLong(0);
                    String profilePath = textOrNull(item.path("profile_path"));
                    movie.cast.add(new Actor(
                            name,
                            profilePath == null ? null : imageBaseUrl + profilePath,
                            buildActorLink(personId)));
                }
            }
            return movie;
        } catch (MovieNotFoundException | UpstreamServiceException e) {
            throw e;
        } catch (Exception e) {
            throw new UpstreamServiceException("TMDB fetchMovieDetails failed for id=" + tmdbId, e);
        }
    }

    @Override
    public List<ShowSearchResult> search(String query) {
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/search/tv")
                    .queryParam("api_key", apiKey)
                    .queryParam("query", query)
                    .toUriString();
            JsonNode root = get(url);
            List<ShowSearchResult> results = new ArrayList<>();
            for (JsonNode item : root.path("results")) {
                ShowSearchResult r = new ShowSearchResult();
                r.tmdbId = item.path("id").asLong();
                r.title = item.path("name").asText();
                r.overview = item.path("overview").asText();
                String poster = item.path("poster_path").asText(null);
                r.posterPath = poster != null ? imageBaseUrl + poster : null;
                String firstAir = item.path("first_air_date").asText(null);
                if (firstAir != null && firstAir.length() >= 4) {
                    try { r.firstAirYear = Integer.parseInt(firstAir.substring(0, 4)); } catch (Exception ignored) {}
                }
                results.add(r);
            }
            return results;
        } catch (Exception e) {
            throw new RuntimeException("TMDB search failed", e);
        }
    }

    @Override
    public TrackedShow fetchDetails(long tmdbId) {
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/tv/" + tmdbId)
                    .queryParam("api_key", apiKey)
                    .toUriString();
            JsonNode root = get(url);

            TrackedShow show = new TrackedShow();
            show.tmdbId = tmdbId;
            show.title = root.path("name").asText();
            show.overview = root.path("overview").asText();
            double voteAverage = root.path("vote_average").asDouble(0);
            if (root.path("vote_count").asInt(0) > 0 && voteAverage > 0 && voteAverage <= 10) {
                show.tmdbRating = voteAverage;
            }
            show.matchGenres = names(root.path("genres"));
            show.matchCreators = names(root.path("created_by"));
            show.matchNetworks = names(root.path("networks"));
            String firstAir = root.path("first_air_date").asText(null);
            if (firstAir != null && firstAir.length() >= 4) {
                try { show.firstAirYear = Integer.parseInt(firstAir.substring(0, 4)); } catch (Exception ignored) {}
            }
            // Prefer to enumerate seasons from the 'seasons' array so we include any season entries
            JsonNode seasonsArr = root.path("seasons");
            String poster = root.path("poster_path").asText(null);
            show.posterPath = poster != null ? imageBaseUrl + poster : null;
            String status = root.path("status").asText("");
            show.productionStatus = status.equalsIgnoreCase("Ended") || status.equalsIgnoreCase("Canceled")
                    ? ProductionStatus.ENDED : ProductionStatus.ONGOING;

            if (seasonsArr.isArray()) {
                for (JsonNode sNode : seasonsArr) {
                    int sNum = sNode.path("season_number").asInt();
                    Season season = fetchSeason(tmdbId, sNum);
                    // If fetchSeason failed, still include an empty Season to preserve seasonal info
                    if (season == null) season = new Season(sNum);
                    show.seasons.add(season);
                }
            } else {
                // Fallback to number_of_seasons
                show.totalSeasons = root.path("number_of_seasons").asInt();
                for (int s = 1; s <= show.totalSeasons; s++) {
                    Season season = fetchSeason(tmdbId, s);
                    if (season == null) season = new Season(s);
                    show.seasons.add(season);
                }
            }
            show.totalSeasons = show.seasons.size();
            List<Actor> fetchedCast = fetchCast(tmdbId);
            show.cast = fetchedCast;
            logDebugCast(tmdbId, fetchedCast);
            return show;
        } catch (Exception e) {
            throw new RuntimeException("TMDB fetchDetails failed for id=" + tmdbId, e);
        }
    }

    /** Returns the IMDb ID (e.g. "tt0944947") for a TMDB show, or null if unavailable. */
    public String fetchImdbId(long tmdbId) {
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/tv/" + tmdbId + "/external_ids")
                    .queryParam("api_key", apiKey)
                    .toUriString();
            JsonNode root = get(url);
            String id = root.path("imdb_id").asText(null);
            return (id != null && !id.isBlank()) ? id : null;
        } catch (Exception e) {
            return null;
        }
    }

    public DossierSourceMetadata fetchDossierMetadata(String mediaType, long tmdbId) {
        String type = "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
        JsonNode details = getDossierEndpoint(type + "/" + tmdbId, tmdbId, "details");
        JsonNode keywordRoot = getDossierEndpoint(type + "/" + tmdbId + "/keywords", tmdbId, "keywords");
        JsonNode reviewRoot = getDossierEndpoint(type + "/" + tmdbId + "/reviews?page=1", tmdbId, "reviews");

        JsonNode keywordNodes = "movie".equals(type) ? keywordRoot.path("keywords") : keywordRoot.path("results");
        if (!keywordNodes.isArray()) keywordNodes = keywordRoot.path("keywords");
        List<String> keywords = new ArrayList<>();
        if (keywordNodes.isArray()) {
            for (JsonNode keyword : keywordNodes) {
                String name = textOrNull(keyword.path("name"));
                if (name != null) keywords.add(name);
            }
        }

        List<String> reviews = new ArrayList<>();
        JsonNode reviewNodes = reviewRoot.path("results");
        if (reviewNodes.isArray()) {
            for (JsonNode review : reviewNodes) {
                String content = textOrNull(review.path("content"));
                if (content == null) continue;
                reviews.add(content.substring(0, Math.min(350, content.length())));
                if (reviews.size() == 3) break;
            }
        }

        return new DossierSourceMetadata(
                textOrNull(details.path("tagline")),
                textOrNull(details.path("status")),
                "tv".equals(type) ? positiveOrNull(details.path("number_of_seasons")) : null,
                "tv".equals(type) ? positiveOrNull(details.path("number_of_episodes")) : null,
                names(details.path("genres")),
                keywords,
                reviews);
    }

    public Optional<TitleMetadata> fetchTitleMetadata(String mediaType, long tmdbId) {
        if (!isConfigured() || tmdbId <= 0) return Optional.empty();
        String type = "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
        JsonNode details = getDossierEndpoint(type + "/" + tmdbId, tmdbId, "title details");
        JsonNode keywordRoot = getDossierEndpoint(type + "/" + tmdbId + "/keywords", tmdbId, "title keywords");
        JsonNode keywordNodes = "movie".equals(type) ? keywordRoot.path("keywords") : keywordRoot.path("results");
        if (!keywordNodes.isArray()) keywordNodes = keywordRoot.path("keywords");
        if (details.path("id").asLong(-1) != tmdbId || !keywordNodes.isArray()) return Optional.empty();
        return Optional.of(new TitleMetadata(names(details.path("genres")), names(keywordNodes)));
    }

    public record TitleMetadata(List<String> genres, List<String> keywords) {
        public TitleMetadata {
            genres = genres == null ? List.of() : List.copyOf(genres);
            keywords = keywords == null ? List.of() : List.copyOf(keywords);
        }
    }

    private JsonNode getDossierEndpoint(String path, long tmdbId, String source) {
        if (!isConfigured()) return mapper.createObjectNode();
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/" + path)
                    .queryParam("api_key", apiKey)
                    .queryParam("language", "en-US")
                    .build()
                    .encode()
                    .toUriString();
            return get(url);
        } catch (Exception e) {
            getLogger(TmdbProvider.class).debug(
                    "TMDB dossier {} fetch failed for title {} ({})", source, tmdbId, e.getClass().getSimpleName());
            return mapper.createObjectNode();
        }
    }

    static String buildActorLink(long personId) {
        return personId > 0 ? "https://www.themoviedb.org/person/" + personId : null;
    }

    public List<Actor> fetchCast(long tmdbId) {
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/tv/" + tmdbId + "/credits")
                    .queryParam("api_key", apiKey)
                    .toUriString();
            JsonNode root = get(url);
            List<Actor> cast = new ArrayList<>();
            for (JsonNode item : root.path("cast")) {
                if (cast.size() >= 5) break;
                String name = item.path("name").asText(null);
                if (name == null || name.isBlank()) continue;
                long personId = item.path("id").asLong(0);
                String profilePath = item.path("profile_path").asText(null);
                cast.add(new Actor(name, profilePath != null ? imageBaseUrl + profilePath : null,
                    buildActorLink(personId)));
            }
            return cast;
        } catch (Exception e) {
            return List.of();
        }
    }

    private void logDebugCast(long tmdbId, List<Actor> cast) {
        if (cast == null || cast.isEmpty()) {
            getLogger(TmdbProvider.class)
                .debug("TMDB credits fetch for show tmdbId={} returned no cast entries", tmdbId);
            return;
        }
        getLogger(TmdbProvider.class)
            .debug("TMDB credits fetch for show tmdbId={} returned {} cast entries", tmdbId, cast.size());
    }

    // Made public so callers can attempt to re-fetch individual seasons when needed
    public Season fetchSeason(long tmdbId, int seasonNumber) {
        try {
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/tv/" + tmdbId + "/season/" + seasonNumber)
                    .queryParam("api_key", apiKey)
                    .toUriString();
            JsonNode root = get(url);
            Season season = new Season(seasonNumber);
            JsonNode eps = root.path("episodes");
            if (eps.isArray()) {
                for (JsonNode ep : eps) {
                    String airDate = ep.path("air_date").asText(null);
                    int epNum = ep.path("episode_number").asInt(0);
                    if (epNum == 0) epNum = ep.path("number").asInt(0);
                    String name = ep.path("name").asText(null);
                    if (name == null) name = ep.path("title").asText("");
                    if (epNum > 0) season.episodes.add(new Episode(epNum, name, airDate));
                }
            }
            return season;
        } catch (Exception e) {
            // On error return an empty season (do not drop season entry)
            return new Season(seasonNumber);
        }
    }

    @Override
    public List<Long> fetchRecentlyUpdatedIds() {
        try {
            String yesterday = LocalDate.now().minusDays(1).toString();
            String url = UriComponentsBuilder.fromUriString(baseUrl + "/tv/changes")
                    .queryParam("api_key", apiKey)
                    .queryParam("start_date", yesterday)
                    .toUriString();
            JsonNode root = get(url);
            List<Long> ids = new ArrayList<>();
            for (JsonNode item : root.path("results")) {
                ids.add(item.path("id").asLong());
            }
            return ids;
        } catch (Exception e) {
            throw new RuntimeException("TMDB fetchRecentlyUpdatedIds failed", e);
        }
    }

    public List<ShowSearchResult> fetchPopular(int limit) {
        try {
            List<ShowSearchResult> results = new ArrayList<>();
            int page = 1;
            while (results.size() < limit) {
                String url = UriComponentsBuilder.fromUriString(baseUrl + "/tv/popular")
                        .queryParam("api_key", apiKey)
                        .queryParam("page", page)
                        .toUriString();
                JsonNode root = get(url);
                JsonNode arr = root.path("results");
                if (!arr.isArray() || arr.isEmpty()) break;
                for (JsonNode item : arr) {
                    if (results.size() >= limit) break;
                    ShowSearchResult r = new ShowSearchResult();
                    r.tmdbId = item.path("id").asLong();
                    r.title = item.path("name").asText();
                    r.overview = item.path("overview").asText();
                    String poster = item.path("poster_path").asText(null);
                    r.posterPath = poster != null ? imageBaseUrl + poster : null;
                    // totalSeasons and productionStatus are not available in list responses; leave defaults
                    results.add(r);
                }
                // if we've exhausted this page and still need more, increment page. TMDB pages up to total_pages
                page++;
                // safety guard: don't loop forever
                if (page > 10) break; // avoid too many pages in case of bad API
            }
            return results;
        } catch (Exception e) {
            throw new RuntimeException("TMDB fetchPopular failed", e);
        }
    }

    private JsonNode get(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT).GET().build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) throw new RuntimeException("HTTP " + resp.statusCode());
        return mapper.readTree(resp.body());
    }

    private JsonNode getMovie(String url, long tmdbId) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT).GET().build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 404) {
            throw new MovieNotFoundException(String.valueOf(tmdbId));
        }
        if (resp.statusCode() != 200) {
            throw new UpstreamServiceException("TMDB movie request failed with HTTP " + resp.statusCode());
        }
        return mapper.readTree(resp.body());
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText();
        return value.isBlank() ? null : value;
    }

    private static Integer positiveOrNull(JsonNode node) {
        int value = node == null || node.isMissingNode() || node.isNull() ? 0 : node.asInt(0);
        return value > 0 ? value : null;
    }

    private static List<String> names(JsonNode nodes) {
        List<String> names = new ArrayList<>();
        if (nodes != null && nodes.isArray()) {
            for (JsonNode node : nodes) {
                String name = textOrNull(node.path("name"));
                if (name != null) names.add(name);
            }
        }
        return names;
    }
}
