export type WatchStatus = 'WATCHING_NOW' | 'NOT_WATCHED' | 'UP_TO_DATE' | 'FINISHED' | 'DROPPED';
export type ProductionStatus = 'ONGOING' | 'ENDED';
export type MovieStatus = 'PLANNED' | 'WATCHED';
export type RatingAspectKey = 'story' | 'pacing' | 'characters' | 'world' | 'tone' | 'fidelity';
export type RatingAspectValue = 1 | 2 | 3;
export type RatingAspects = Partial<Record<RatingAspectKey, RatingAspectValue>>;

export interface MovieEntry {
  id: string;
  tmdbId: number;
  imdbId?: string;
  title: string;
  overview?: string;
  releaseDate?: string;
  runtime?: number;
  poster?: string;
  cast?: Actor[];
  imdbRating?: string;
  rottenTomatoesScore?: string;
  personalRating?: number | null;
  ratingAspects?: RatingAspects | null;
  status: MovieStatus;
  watchedDate?: string;
  lastRefreshedAt?: string;
}

export interface MoviePreview extends Omit<MovieEntry, 'id'> {
  id?: string;
}

export interface MovieSearchResult {
  tmdbId: number;
  title: string;
  releaseDate?: string;
  poster?: string;
  overview?: string;
}

export interface Episode {
  number: number;
  name: string;
  watched: boolean;
  airDate?: string; // ISO-8601, e.g. "2024-03-15", absent if unknown
}

export interface Season {
  number: number;
  episodes: Episode[];
  imdbRating?: string;
  rtRating?: string;
}

export interface Actor {
  name: string;
  profilePath?: string;
  linkUrl?: string;
}

export interface TrackedShow {
  id: string;
  tmdbId?: number;
  tvmazeId?: number;
  imdbId?: string;
  title: string;
  posterPath?: string;
  overview?: string;
  totalSeasons: number;
  productionStatus: ProductionStatus;
  watchStatus: WatchStatus;
  seasons: Season[];
  cast?: Actor[];
  imdbRating?: string;
  tmdbRating?: number | null;
  rtRating?: string;
  personalRating?: number | null;
  ratingAspects?: RatingAspects | null;
}

export interface ShowSearchResult {
  tmdbId?: number;
  tvmazeId?: number;
  imdbId?: string;
  title: string;
  posterPath?: string;
  overview?: string;
  totalSeasons: number;
  productionStatus?: ProductionStatus;
}

export interface CurrentUser {
  id: string;
  name: string;
  email?: string | null;
  picture?: string | null;
}

export interface MatchScoreResult {
  percent: number;
  verdict: 'LIKELY_FAVORITE' | 'LIKELY_LIKE' | 'UNSURE' | 'UNLIKELY';
  confidence: 'low' | 'medium' | 'high';
  reason: string;
  source: 'LLM' | 'HEURISTIC';
  provider?: string | null;
  cached: boolean;
  computedAt: string;
  ratingCount?: number | null;
  requiredRatings?: number | null;
  providerWarning?: string | null;
}

export interface AiProviderOption {
  id: string;
  label: string;
}

export interface AiProviderSettings {
  provider: string | null;
  model: string | null;
  apiKeyConfigured: boolean;
  lastTestValid: boolean | null;
  lastTestMessage: string | null;
  lastTestedAt: string | null;
}

export interface AiProviderSettingsPageData {
  providers: AiProviderOption[];
  settings: AiProviderSettings;
}

export interface AiProviderSettingsSaveResult {
  settings: AiProviderSettings;
  valid: boolean;
  message: string;
}
