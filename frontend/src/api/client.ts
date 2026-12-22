import type { AiProviderSettingsPageData, AiProviderSettingsSaveResult, CurrentUser, MovieEntry, MoviePreview, MovieSearchResult, RatingAspects, TrackedShow, ShowSearchResult, WatchStatus, MovieStatus, MatchScoreResult } from '../types';

const BASE = '/api';

export class ApiRequestError extends Error {
  readonly status: number;
  readonly body: string;

  constructor(status: number, body: string) {
    super(`HTTP ${status}`);
    this.status = status;
    this.body = body;
    this.name = 'ApiRequestError';
  }
}

async function req<T>(path: string, options?: RequestInit): Promise<T> {
  const res = await fetch(BASE + path, options);
  if (!res.ok) throw new ApiRequestError(res.status, await res.text());
  if (res.status === 204) return undefined as T;
  const text = await res.text();
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new Error(`Non-JSON response (${res.status}): ${text.slice(0, 200)}`);
  }
}

export const api = {
  getMe: () => req<CurrentUser>('/me'),

  getShows: (status?: WatchStatus) =>
    req<TrackedShow[]>('/shows' + (status ? `?status=${status}` : '')),

  getShow: (id: string) => req<TrackedShow>(`/shows/${id}`),

  getShowDetails: (tmdbId?: number, tvmazeId?: number) => {
    const q: string[] = [];
    if (tmdbId) q.push(`tmdbId=${tmdbId}`);
    if (tvmazeId) q.push(`tvmazeId=${tvmazeId}`);
    return req<TrackedShow>(`/shows/details${q.length ? '?' + q.join('&') : ''}`);
  },

  searchShows: (q: string) => req<ShowSearchResult[]>(`/shows/search?q=${encodeURIComponent(q)}`),

  getMovies: () => req<MovieEntry[]>('/movies'),

  searchMovies: (q: string) => req<MovieSearchResult[]>(`/movies/search?q=${encodeURIComponent(q)}`),

  getMovieDetails: (tmdbId: number) =>
    req<MoviePreview>(`/movies/details?tmdbId=${tmdbId}`),

  addMovie: (tmdbId: number) =>
    req<{ movie: MovieEntry; created: boolean }>('/movies', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ tmdbId }),
    }),

  updateMovieStatus: (id: string, status: MovieStatus) =>
    req<MovieEntry>(`/movies/${encodeURIComponent(id)}/status`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ status }),
    }),

  updateMovieRating: (id: string, personalRating: number | null) =>
    req<MovieEntry>(`/movies/${encodeURIComponent(id)}/rating`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ personalRating }),
    }),

  updateMovieRatingAspects: (id: string, ratingAspects: RatingAspects) =>
    req<MovieEntry>(`/movies/${encodeURIComponent(id)}/rating-aspects`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ratingAspects }),
    }),

  deleteMovie: (id: string) => req<void>(`/movies/${encodeURIComponent(id)}`, { method: 'DELETE' }),

  refreshMovie: (id: string) => req<MovieEntry>(`/movies/${encodeURIComponent(id)}/refresh`, { method: 'POST' }),

  reorderMovies: (orderedIds: string[]) =>
    req<void>('/movies/reorder', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(orderedIds),
    }),

  addShow: (tmdbId?: number, tvmazeId?: number) =>
    req<TrackedShow>('/shows', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ tmdbId, tvmazeId }),
    }),

  deleteShow: (id: string) => req<void>(`/shows/${id}`, { method: 'DELETE' }),

  updateStatus: (id: string, status: WatchStatus) =>
    req<TrackedShow>(`/shows/${id}/status`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ status }),
    }),

  toggleEpisode: (id: string, season: number, episode: number, watched: boolean) =>
    req<TrackedShow>(`/shows/${id}/seasons/${season}/episodes/${episode}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ watched }),
    }),

  toggleSeason: (id: string, season: number, watched: boolean) =>
    req<TrackedShow>(`/shows/${id}/seasons/${season}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ watched }),
    }),

  toggleAllWatched: (id: string, watched: boolean) =>
    req<TrackedShow>(`/shows/${id}/watched`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ watched }),
    }),

  updatePersonalRating: (id: string, personalRating: number | null) =>
    req<TrackedShow>(`/shows/${id}/rating`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ personalRating }),
    }),

  updateRatingAspects: (id: string, ratingAspects: RatingAspects) =>
    req<TrackedShow>(`/shows/${encodeURIComponent(id)}/rating-aspects`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ratingAspects }),
    }),

  exportData: () => fetch(BASE + '/data/export').then(r => r.blob()),

  importData: (file: File) => {
    const form = new FormData();
    form.append('file', file);
    return req<{ showsImported: number; moviesImported: number; failedTitles: string[] }>('/data/import', { method: 'POST', body: form });
  },

  refresh: () => req<{ message: string; nextRefreshAt: string }>('/data/refresh', { method: 'POST' }),

  getPopular: (limit = 20) => req<ShowSearchResult[]>(`/shows/popular?limit=${limit}`),

  getMatch: (tmdbId: number, mediaType: 'tv' | 'movie', signal?: AbortSignal) =>
    req<MatchScoreResult>(`/shows/${tmdbId}/match?mediaType=${mediaType}`, { signal }),

  postMatch: (tmdbId: number, mediaType: 'tv' | 'movie', refresh = false, signal?: AbortSignal) =>
    req<MatchScoreResult>(`/shows/${tmdbId}/match?mediaType=${mediaType}&refresh=${refresh}`, {
      method: 'POST',
      signal,
    }),

  getMovieMatch: (tmdbId: number, signal?: AbortSignal) =>
    req<MatchScoreResult>(`/movies/${tmdbId}/match?mediaType=movie`, { signal }),

  postMovieMatch: (tmdbId: number, refresh = false, signal?: AbortSignal) =>
    req<MatchScoreResult>(`/movies/${tmdbId}/match?mediaType=movie&refresh=${refresh}`, {
      method: 'POST',
      signal,
    }),

  getAiProviderSettings: () => req<AiProviderSettingsPageData>('/ai-provider-settings'),

  saveAiProviderSettings: (settings: { provider: string; model: string; apiKey: string }) =>
    req<AiProviderSettingsSaveResult>('/ai-provider-settings', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(settings),
    }),

  clearAiProviderSettings: () => req<void>('/ai-provider-settings', { method: 'DELETE' }),

  refreshShow: (id: string, force = false) =>
    req<TrackedShow>(`/shows/${id}/refresh${force ? '?force=true' : ''}`, { method: 'POST' }),

  reorder: (orderedIds: string[]) =>
    req<void>('/shows/reorder', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(orderedIds),
    }),
};
