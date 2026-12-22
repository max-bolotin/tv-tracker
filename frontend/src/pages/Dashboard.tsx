import {useEffect, useRef, useState, useMemo, useCallback} from 'react';
import type {TrackedShow, WatchStatus, CurrentUser, MovieEntry, MoviePreview, MovieSearchResult} from '../types';
import type {ShowSearchResult} from '../types';
import {api} from '../api/client';
import {DraggableGrid} from '../components/DraggableGrid';
import {ShowDetail} from '../components/ShowDetail';
import {SearchBar, type SearchBarHandle} from '../components/SearchBar';
import {SearchPreview} from '../components/SearchPreview';
import {ScrollToTop} from '../components/ScrollToTop';
import {RefreshButton} from '../components/RefreshButton';
import {ThemeSwitcher} from '../components/ThemeSwitcher';
import {useMobileMenu} from '../hooks/useMobileMenu';
import {MovieLibrary} from '../components/MovieLibrary';
import {MovieDetail} from '../components/MovieDetail';
import {AiProviderSettingsPage} from '../components/AiProviderSettingsPage';
import {trackedForResult} from '../utils/trackedShowMatcher';
import * as React from "react";

type DashboardTab = WatchStatus | 'ALL' | 'POPULAR' | 'MOVIES';

const STATUS_ORDER: WatchStatus[] = [
  'WATCHING_NOW', 'NOT_WATCHED', 'UP_TO_DATE', 'FINISHED', 'DROPPED',
];

const STATUS_LABELS: Record<WatchStatus, string> = {
  WATCHING_NOW: 'Watching Now',
  NOT_WATCHED: 'Not Watched',
  UP_TO_DATE: 'Up to Date',
  FINISHED: 'Finished',
  DROPPED: 'Dropped',
};

const TABS: { label: string; value: DashboardTab }[] = [
  {label: 'Trending now', value: 'POPULAR'},
  {label: 'My Shows (All)', value: 'ALL'},
  {label: 'Watching Now', value: 'WATCHING_NOW'},
  {label: 'Not Watched', value: 'NOT_WATCHED'},
  {label: 'Up to Date', value: 'UP_TO_DATE'},
  {label: 'Finished', value: 'FINISHED'},
  {label: 'Dropped', value: 'DROPPED'},
  {label: 'My Movies', value: 'MOVIES'},
];

export function Dashboard() {
  const [allShows, setAllShows] = useState<TrackedShow[]>([]);
  const [movies, setMovies] = useState<MovieEntry[]>([]);
  const [tab, setTab] = useState<DashboardTab>(() => {
    try {
      return (localStorage.getItem('tab') as any) || 'POPULAR';
    } catch {
      return 'POPULAR';
    }
  });

  useEffect(() => {
    try {
      localStorage.setItem('tab', tab as string);
    } catch {
    }
  }, [tab]);
  const [popularShows, setPopularShows] = useState<ShowSearchResult[]>([]);
  const popularRef = useRef<HTMLDivElement | null>(null);
  const [popularRows, setPopularRows] = useState(0); // number of rows currently requested
  const MIN_POPULAR = 20;
  const [selected, setSelected] = useState<TrackedShow | null>(null);
  const [selectedMovie, setSelectedMovie] = useState<MovieEntry | MoviePreview | null>(null);
  const [aiProviderSettingsOpen, setAiProviderSettingsOpen] = useState(false);
  const [preview, setPreview] = useState<ShowSearchResult | null>(null);
  const searchResultsOpen = useRef(false);
  const [currentUser, setCurrentUser] = useState<CurrentUser | null>(null);
  const [authLoading, setAuthLoading] = useState(true);
  const importRef = useRef<HTMLInputElement>(null);
  const searchBarRef = useRef<SearchBarHandle>(null);
  const reorderTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const localWrites = useRef(0);
  const silentRefreshes = useRef(new Set<string>());
  const movieDetailsLoading = useRef(new Set<string>());
  const {isOpen: menuOpen, openMenu: openMobileMenu, closeMenu: closeMobileMenu} = useMobileMenu();
  const [slideDir, setSlideDir] = useState<'left'|'right'|null>(null);
  const slideTimer = useRef<ReturnType<typeof setTimeout>|null>(null);

  const openModal = useCallback((open: () => void) => {
    open();
    if (history.state?.searchModal) history.replaceState({modal: true}, '');
    else history.pushState({modal: true}, '');
  }, []);

  function dedupeShows(shows: any[]) {
    const seen = new Set<string | number>();
    const out: any[] = [];
    for (const s of shows) {
      const id = s.tmdbId ?? s.tvmazeId ?? (s.title || '').toLowerCase();
      if (id == null) continue;
      if (seen.has(id)) continue;
      seen.add(id);
      out.push(s);
    }
    return out;
  }

  useEffect(() => {
    api.getMe()
    .then(user => {
      setCurrentUser(user);
      const post = localStorage.getItem('postLoginTab');
      if (user && post) {
        setTab(post as any);
        localStorage.removeItem('postLoginTab');
      }
    })
    .catch(() => setCurrentUser(null))
    .finally(() => setAuthLoading(false));
  }, []);

  useEffect(() => {
    if (!currentUser) return;
    let mounted = true;
    (async () => {
      try {
        const shows = await api.getShows();
        if (!mounted) return;
        setAllShows(shows);
        api.getMovies().then(trackedMovies => {
          if (!mounted) return;
          setMovies(currentMovies => {
            const moviesById = new Map(trackedMovies.map(movie => [movie.id, movie]));
            currentMovies.forEach(movie => moviesById.set(movie.id, movie));
            return [...moviesById.values()];
          });
        }).catch(error => {
          console.error('Failed to load movies', error);
        });

        const pending = localStorage.getItem('postLoginAdd');
        if (!pending) return;
        localStorage.removeItem('postLoginAdd');
        const parsed = JSON.parse(pending);
        // Check if it is already tracked
        if (parsed.mediaType === 'movie') {
          const added = await api.addMovie(parsed.tmdbId);
          if (!mounted) return;
          setMovies(prev => prev.some(movie => movie.id === added.movie.id)
            ? prev
            : [added.movie, ...prev]);
          setTab('MOVIES');
          openModal(() => setSelectedMovie(added.movie));
          return;
        }
        const existing = (() => {
          const byId = shows.find(s => (parsed.tmdbId && s.tmdbId === parsed.tmdbId) || (parsed.tvmazeId && s.tvmazeId === parsed.tvmazeId));
          if (byId) return byId;
          const title = parsed.title?.toLowerCase().trim();
          if (title) return shows.find(s => s.title && s.title.toLowerCase().trim() === title) ?? null;
          return null;
        })();

        if (existing) {
          // Open card and show a non-blocking toast that it's already tracked
          setTab(existing.watchStatus || 'ALL');
          openModal(() => setSelected(existing));
          setImportToast(`Show already tracked: ${existing.title}`);
          setTimeout(() => setImportToast(null), 5000);
          return;
        }

        try {
          const created = await api.addShow(parsed.tmdbId, parsed.tvmazeId);
          if (!mounted) return;
          // Deduplicate: if already present in allShows, open existing instead of inserting duplicate
          setAllShows(prev => {
            const exists = prev.find(s => (created.tmdbId && s.tmdbId === created.tmdbId) || (created.tvmazeId && s.tvmazeId === created.tvmazeId) || (created.title && s.title && s.title.toLowerCase().trim() === created.title.toLowerCase().trim()));
            if (exists) {
              // open existing after state update below by returning same array (no-op)
              setTab(exists.watchStatus || 'ALL');
              openModal(() => setSelected(exists));
              setImportToast(`Show already tracked: ${exists.title}`);
              setTimeout(() => setImportToast(null), 5000);
              return prev;
            }
            // not present — insert at head
            setTab(created.watchStatus || 'ALL');
            openModal(() => setSelected(created));
            setImportToast(`Added show: ${created.title}`);
            setTimeout(() => setImportToast(null), 5000);
            return [created, ...prev];
          });
        } catch (err) {
          console.error('Failed to add pending show after login', err);
        }
      } catch (err) {
        console.error(err);
      }
    })();
    return () => {
      mounted = false;
    };
  }, [currentUser, openModal]);

  function computeCols(width: number): number {
    if (width < 540) return 3;
    if (width < 768) return 4;
    return Math.max(1, Math.floor(width / (160 + 16)));
  }

  useEffect(() => {
    if (tab !== 'POPULAR') return;

    function fetchPopular(currentRows: number) {
      const container = popularRef.current || document.documentElement;
      const width = container.getBoundingClientRect().width || window.innerWidth;
      const cols = computeCols(width);
      const rowsNeeded = Math.max(1, Math.ceil(MIN_POPULAR / cols));
      const rows = Math.max(rowsNeeded, currentRows);
      const limit = rows * cols;
      setPopularRows(rows);
      // Request one extra row so we always have enough to fill the last row completely
      api.getPopular(limit + cols).then(shows => {
        const unique = dedupeShows(shows);
        // Trim to exactly `limit` (full rows)
        if (unique.length > 0) setPopularShows(unique.slice(0, limit));
      }).catch(error => {
        console.warn('Failed to refresh popular shows; keeping the last displayed list.', error);
      });
    }

    // Defer so the grid DOM is painted and popularRef has the correct width
    const t = setTimeout(() => fetchPopular(popularRows), 50);
    const onResize = () => fetchPopular(popularRows);
    window.addEventListener('resize', onResize);
    return () => { clearTimeout(t); window.removeEventListener('resize', onResize); };
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tab]);

  useEffect(() => {
    if (!currentUser) return;
    const es = new EventSource('/api/events');
    es.addEventListener('data-changed', () => {
      if (localWrites.current > 0) {
        localWrites.current--;
        return;
      }
      api.getShows().then(shows => setAllShows(shows));
    });
    es.addEventListener('movies-changed', () => {
      api.getMovies().then(updatedMovies => {
        setMovies(updatedMovies);
        setSelectedMovie(previous => {
          if (!previous?.id) return previous;
          return updatedMovies.find(movie => movie.id === previous.id) ?? null;
        });
      }).catch(error => {
        console.error('Failed to refresh movies after update event', error);
      });
    });
    return () => es.close();
  }, [currentUser]);

  const closeAll = useCallback(() => {
    setSelected(null);
    setPreview(null);
    setSelectedMovie(null);
  }, []);

  const refreshShowSilently = useCallback(async (show: TrackedShow) => {
    if (!show.id || silentRefreshes.current.has(show.id)) return;
    silentRefreshes.current.add(show.id);
    try {
      const updated = await api.refreshShow(show.id);
      setAllShows(prev => prev.map(s => s.id === show.id ? updated : s));
      setSelected(prev => prev && prev.id === show.id ? updated : prev);
    } catch (err) {
      console.debug('[silent-refresh] failed for', show.title, err);
    } finally {
      silentRefreshes.current.delete(show.id);
    }
  }, []);

  const handleSelectShow = (show: TrackedShow) => {
    openModal(() => setSelected(show));
    void refreshShowSilently(show);
  };
  const handlePreview = (result: ShowSearchResult) => openModal(() => setPreview(result));

  const handleCloseModal = () => {
    // If we pushed a history entry, go back (which fires popstate → closeAll)
    // If history state doesn't have modal flag (e.g. direct URL), just close
    if (history.state?.modal) history.back();
    else closeAll();
  };

  const visibleShows = useMemo(() => {
    if (tab === 'ALL') return allShows;
    if (tab === 'POPULAR' || tab === 'MOVIES') return [];
    return allShows.filter(s => s.watchStatus === tab as WatchStatus);
  }, [allShows, tab]);

  const groups = useMemo(() => {
    if (tab !== 'ALL') return null;
    return STATUS_ORDER
    .map(status => ({status, shows: allShows.filter(s => s.watchStatus === status)}))
    .filter(g => g.shows.length > 0);
  }, [allShows, tab]);

  const [authPromptPayload, setAuthPromptPayload] = useState<ShowSearchResult | null>(null);
  const [authMoviePromptPayload, setAuthMoviePromptPayload] = useState<MovieSearchResult | null>(null);

  const handleAdd = async (result: ShowSearchResult): Promise<TrackedShow | undefined> => {
    if (!currentUser) {
      // show a small confirmation modal asking the user to sign in first
      setAuthPromptPayload(result);
      return;
    }

    try {
      localWrites.current++;
      const show = await api.addShow(result.tmdbId, result.tvmazeId);
      setAllShows(prev => [show, ...prev]);
      return show;
    } catch (e) {
      localWrites.current--;
      alert('Failed to add show. Check console.');
      console.error(e);
      return undefined;
    }
  };

  const handleTrackMovie = async (result: MovieSearchResult): Promise<MovieEntry | undefined> => {
    if (!currentUser) {
      setAuthMoviePromptPayload(result);
      return undefined;
    }
    try {
      const added = await api.addMovie(result.tmdbId);
      setMovies(prev => prev.some(movie => movie.id === added.movie.id)
        ? prev.map(movie => movie.id === added.movie.id ? added.movie : movie)
        : [added.movie, ...prev]);
      return added.movie;
    } catch (error) {
      console.error('Failed to add movie', error);
      setImportToast('Failed to add movie. Please try again.');
      return undefined;
    }
  };

  const handlePreviewMovie = async (result: MovieSearchResult) => {
    const trackedMovie = movies.find(movie => movie.tmdbId === result.tmdbId);
    if (trackedMovie) {
      openModal(() => setSelectedMovie(trackedMovie));
      return;
    }
    try {
      const details = await api.getMovieDetails(result.tmdbId);
      openModal(() => setSelectedMovie(details));
    } catch (error) {
      console.error('Failed to load movie details', error);
      setImportToast('Could not load movie details. Please try again.');
    }
  };

  const handleSelectMovie = (movie: MovieEntry) => {
    openModal(() => setSelectedMovie(movie));
    if ((movie.overview && movie.cast?.length) || movieDetailsLoading.current.has(movie.id)) return;

    movieDetailsLoading.current.add(movie.id);
    api.getMovieDetails(movie.tmdbId)
      .then(details => {
        const mergeDetails = (current: MovieEntry): MovieEntry => ({
          ...current,
          overview: current.overview ?? details.overview,
          cast: current.cast?.length ? current.cast : details.cast,
          poster: current.poster ?? details.poster,
          imdbId: current.imdbId ?? details.imdbId,
        });
        setMovies(previous => previous.map(entry => entry.id === movie.id ? mergeDetails(entry) : entry));
        setSelectedMovie(previous => {
          if (!previous || previous.id !== movie.id) return previous;
          return {
            ...previous,
            overview: previous.overview ?? details.overview,
            cast: previous.cast?.length ? previous.cast : details.cast,
            poster: previous.poster ?? details.poster,
            imdbId: previous.imdbId ?? details.imdbId,
          };
        });
      })
      .catch(error => {
        console.error(`Failed to load missing details for ${movie.title}`, error);
      })
      .finally(() => movieDetailsLoading.current.delete(movie.id));
  };

  const handleMovieUpdate = (updated: MovieEntry) => {
    setMovies(prev => prev.map(movie => movie.id === updated.id ? updated : movie));
    setSelectedMovie(updated);
  };

  const handleMovieStatusChange = async (target: MovieEntry) => {
    try {
      const updated = await api.updateMovieStatus(target.id, target.status);
      setMovies(prev => prev.map(movie => movie.id === updated.id ? updated : movie));
      setSelectedMovie(prev => prev?.id === updated.id ? updated : prev);
    } catch (error) {
      console.error('Failed to update movie status', error);
      setImportToast('Failed to update movie status. Please try again.');
    }
  };

  const handleMovieDelete = async (movie: MovieEntry) => {
    try {
      await api.deleteMovie(movie.id);
      setMovies(prev => prev.filter(entry => entry.id !== movie.id));
      setSelectedMovie(prev => prev?.id === movie.id ? null : prev);
    } catch (error) {
      console.error('Failed to remove movie', error);
      setImportToast('Failed to remove movie. Please try again.');
    }
  };

  const handleMovieRefresh = async (movie: MovieEntry) => {
    try {
      const updated = await api.refreshMovie(movie.id);
      setMovies(prev => prev.map(entry => entry.id === updated.id ? updated : entry));
      setSelectedMovie(prev => prev?.id === updated.id ? updated : prev);
    } catch (error) {
      console.error('Failed to refresh movie', error);
      setImportToast('Failed to refresh movie. Please try again.');
    }
  };

  const handleMovieReorder = (ordered: MovieEntry[]) => {
    setMovies(ordered);
    void api.reorderMovies(ordered.map(movie => movie.id)).catch(error => {
      console.error('Failed to reorder movies', error);
      setImportToast('Failed to reorder movies. Please try again.');
      api.getMovies().then(setMovies).catch(error => {
        console.error('Failed to reload movies after reorder failure', error);
      });
    });
  };

  const cancelAuthPrompt = () => {
    setAuthPromptPayload(null);
    setAuthMoviePromptPayload(null);
  };
  const continueAuthPrompt = () => {
    if (!authPromptPayload && !authMoviePromptPayload) return;
    // persist desired add across OAuth redirect
    if (authMoviePromptPayload) {
      localStorage.setItem('postLoginAdd', JSON.stringify({
        mediaType: 'movie',
        tmdbId: authMoviePromptPayload.tmdbId,
        title: authMoviePromptPayload.title,
      }));
      localStorage.setItem('postLoginTab', 'MOVIES');
    } else if (authPromptPayload) {
      localStorage.setItem('postLoginAdd', JSON.stringify({
        mediaType: 'show',
        tmdbId: authPromptPayload.tmdbId,
        tvmazeId: authPromptPayload.tvmazeId,
        title: authPromptPayload.title,
      }));
      localStorage.setItem('postLoginTab', 'ALL');
    }
    setAuthPromptPayload(null);
    setAuthMoviePromptPayload(null);
    handleSignIn(authMoviePromptPayload ? 'MOVIES' : 'ALL');
  };

  const handleDelete = async (id: string) => {
    localWrites.current++;
    await api.deleteShow(id);
    setAllShows(prev => prev.filter(s => s.id !== id));
    if (selected?.id === id) setSelected(null);
  };

  // Called by ShowDetail just before it fires an API write, so SSE suppresses the echo.
  const handleBeforeWrite = useCallback(() => { localWrites.current++; }, []);

  const handleUpdate = (updated: TrackedShow) => {
    setAllShows(prev => {
      const idx = prev.findIndex(s => s.id === updated.id);
      if (idx === -1) return prev;
      const old = prev[idx];
      if (old.watchStatus !== updated.watchStatus) {
        const next = prev.filter(s => s.id !== updated.id);
        return [updated, ...next];
      }
      const next = [...prev];
      next[idx] = updated;
      return next;
    });
    // Do NOT call setSelected here - ShowDetail manages its own optimistic state.
    // Calling setSelected would re-trigger the initialShow sync effect and overwrite
    // in-flight optimistic updates, breaking checkbox toggles.
  };

  const handleReorder = useCallback((reordered: TrackedShow[]) => {
    setAllShows(reordered);
    if (reorderTimer.current) clearTimeout(reorderTimer.current);
    reorderTimer.current = setTimeout(() => {
      localWrites.current++;
      api.reorder(reordered.map(s => s.id));
    }, 400);
  }, []);

  const handleExport = async () => {
    const blob = await api.exportData();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'tv-tracker-export.json';
    a.click();
    URL.revokeObjectURL(url);
  };

  const [importing, setImporting] = useState(false);
  const [importToast, setImportToast] = useState<string | null>(() => {
    const msg = sessionStorage.getItem('importToast');
    if (msg) {
      sessionStorage.removeItem('importToast');
      return msg;
    }
    return null;
  });

  // listen for generic in-app toast events (e.g. refresh success/failure)
  // Note: reuses importToast state — a new toast will replace any currently visible one
  const toastTimer = useRef<number | null>(null);
  useEffect(() => {
    const h = (e: CustomEvent<string | { message: string; durationMs?: number }>) => {
      // clear previous timer
      if (toastTimer.current) window.clearTimeout(toastTimer.current);
      const detail = e.detail;
      const message = typeof detail === 'string' ? detail : detail.message;
      const durationMs = typeof detail === 'string' ? 10000 : detail.durationMs ?? 10000;
      setImportToast(message);
      toastTimer.current = window.setTimeout(() => setImportToast(null), durationMs);
    };
    window.addEventListener('app-toast', h as EventListener);
    return () => {
      window.removeEventListener('app-toast', h as EventListener);
      if (toastTimer.current) window.clearTimeout(toastTimer.current);
    };
  }, []);

  const handleImport = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    // Frontend file size limit check (configurable via Vite env VITE_MAX_UPLOAD_BYTES)
    const maxBytes = Number(import.meta.env.VITE_MAX_UPLOAD_BYTES) || 52428800;
    if (file.size > maxBytes) {
      alert(`Selected file is too large (${(file.size / 1024 / 1024).toFixed(1)} MB). Maximum allowed is ${(maxBytes / 1024 / 1024).toFixed(1)} MB.`);
      e.target.value = '';
      return;
    }
    const confirmed = window.confirm(
      'Import this file? Any show sections or movies included in it will replace the corresponding existing data. Sections omitted from the file will be left unchanged.'
    );
    if (!confirmed) {
      e.target.value = '';
      return;
    }
    e.target.value = '';
    setImporting(true);
    try {
      const result = await api.importData(file);
      console.info('[Import] complete:', result);
      const importedMessage = `Imported ${result.showsImported} shows and ${result.moviesImported} movies.`;
      sessionStorage.setItem('importToast', importedMessage);
      window.location.reload();
    } catch (err) {
      console.error('[Import] failed:', err);
      setImporting(false);
      setImportToast('Import failed. Check the file and try again.');
    }
  };

  const handleRefreshShow = async (id: string) => {
    try {
      const updated = await api.refreshShow(id, true);
      setAllShows(prev => prev.map(s => s.id === id ? updated : s));
      if (selected?.id === id) setSelected(updated);
    } catch (error) {
      console.warn('Manual show refresh failed; keeping stored metadata.', error);
      window.dispatchEvent(new CustomEvent('app-toast', {
        detail: { message: 'Could not refresh this show. Existing data was kept.', durationMs: 4000 },
      }));
    }
  };


  const handleSignIn = (targetTab?: string) => {
    // Remember desired tab after login (frontend-only). Backend redirects to frontend root.
    if (targetTab) localStorage.setItem('postLoginTab', targetTab);
    const isLocal = window.location.hostname === 'localhost' || window.location.hostname === '127.0.0.1';
    const backend = isLocal ? 'http://localhost:8080' : '';
    window.location.href = backend + '/oauth2/authorization/google';
  };

  const handleSignOut = async () => {
    await fetch('/logout', {method: 'POST', credentials: 'same-origin'});
    setCurrentUser(null);
    setAllShows([]);
  };

  // On mount: establish POPULAR as the history root, then push myShows if starting on a My Shows tab.
  // This ensures back always lands on POPULAR regardless of how the user arrived.
  const historyBootstrapped = useRef(false);
  useEffect(() => {
    if (historyBootstrapped.current) return;
    historyBootstrapped.current = true;
    const startTab = tab;
    // Replace current entry with the POPULAR root
    history.replaceState({ popular: true }, '');
    if (startTab !== 'POPULAR') {
      // Push a single myShows entry on top
      history.pushState({ myShows: true }, '');
    }
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const TAB_VALUES = TABS.map(t => t.value);
  const tabRefs = useRef<Map<string, HTMLButtonElement>>(new Map());

  useEffect(() => {
    tabRefs.current.get(tab as string)?.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'center' });
  }, [tab]);

  const switchTab = useCallback((newTab: DashboardTab, dir: 'left'|'right') => {
    if (slideTimer.current) clearTimeout(slideTimer.current);
    setSlideDir(dir);
    setTab(newTab);
    searchBarRef.current?.clearQuery();
    slideTimer.current = setTimeout(() => setSlideDir(null), 260);
  }, []);

  const handleTabClick = useCallback((newTab: DashboardTab) => {
    if (newTab === tab) return;
    const idx = TAB_VALUES.indexOf(newTab);
    const curIdx = TAB_VALUES.indexOf(tab);
    const dir: 'left'|'right' = idx > curIdx ? 'left' : 'right';
    if (newTab === 'POPULAR') {
      if (history.state?.myShows) history.back();
    } else {
      if (!history.state?.myShows) history.pushState({ myShows: true }, '');
      else history.replaceState({ myShows: true }, '');
    }
    switchTab(newTab, dir);
  }, [tab, TAB_VALUES, switchTab]);

  // Keep a ref to tab so the popstate handler always sees the current value
  const tabRef = useRef(tab);
  useEffect(() => { tabRef.current = tab; }, [tab]);

  // Back button handler
  useEffect(() => {
    const onPop = (e: PopStateEvent) => {
      if (e.state?.ratingModalReturn) return;
      if (searchResultsOpen.current) {
        searchResultsOpen.current = false;
        return;
      }
      if (selected || preview || selectedMovie) { closeAll(); return; }
      if (e.state?.myShows) {
        // landed on myShows entry — nothing to do, tab state is already correct
        return;
      }
      // landed on popular root (or unknown) — go to POPULAR
      if (tabRef.current !== 'POPULAR') {
        switchTab('POPULAR', 'right');
        // Re-push the myShows entry so the next back goes to popular root again
        // (browser already popped to popular root, so we just stay here)
      }
    };
    window.addEventListener('popstate', onPop, true);
    return () => window.removeEventListener('popstate', onPop, true);
  }, [selected, preview, selectedMovie, switchTab, closeAll]);

  // Swipe: only active when touch starts inside the grid, not in modal or tabs row
  const swipeTouchStart = useRef<number | null>(null);
  const swipeTouchStartY = useRef<number | null>(null);
  const swipeInGrid = useRef(false);
  const handleGridTouchStart = (e: React.TouchEvent) => {
    const inGrid = !!(e.target as HTMLElement).closest('.show-grid,.popular-grid,.auth-gate,.empty');
    swipeInGrid.current = inGrid;
    if (!inGrid) return;
    swipeTouchStart.current = e.touches[0].clientX;
    swipeTouchStartY.current = e.touches[0].clientY;
  };
  const handleGridTouchEnd = (e: React.TouchEvent) => {
    if (!swipeInGrid.current || swipeTouchStart.current === null) return;
    const dx = e.changedTouches[0].clientX - swipeTouchStart.current;
    const dy = e.changedTouches[0].clientY - (swipeTouchStartY.current ?? 0);
    swipeTouchStart.current = null;
    swipeTouchStartY.current = null;
    swipeInGrid.current = false;
    if (Math.abs(dx) < 60 || Math.abs(dx) < Math.abs(dy) * 2) return;
    if (selected || preview) return;
    const idx = TAB_VALUES.indexOf(tab);
    if (dx < 0 && idx < TAB_VALUES.length - 1) switchTab(TAB_VALUES[idx + 1], 'left');
    if (dx > 0 && idx > 0) switchTab(TAB_VALUES[idx - 1], 'right');
  };

  const gridProps = {
    shows: allShows,
    tab: tab === 'MOVIES' ? 'ALL' : tab,
    onReorder: handleReorder,
    onSelect: handleSelectShow,
    onDelete: handleDelete,
    onRefresh: handleRefreshShow
  };

  if (aiProviderSettingsOpen) {
    return <AiProviderSettingsPage onBack={() => setAiProviderSettingsOpen(false)} />;
  }

  if ((tab as any) === 'POPULAR') {
    return (
        <div className="dashboard" onTouchStart={handleGridTouchStart} onTouchEnd={handleGridTouchEnd}>
          <header className="app-header">
            <h1>📺 TV Tracker</h1>
            <nav className="header-nav">
              <ThemeSwitcher/>
              <input ref={importRef} type="file" accept=".json" style={{display: 'none'}}
                     onChange={handleImport}/>
              {currentUser ? (
                  <>
                    <div className="user-pill">
                      {currentUser.picture ? (
                          <img src={currentUser.picture} alt={currentUser.name}
                               className="user-avatar"/>
                      ) : (
                          <div
                              className="avatar-initials">{(currentUser.name || '').split(' ').map(s => s[0]).filter(Boolean).slice(0, 2).join('').toUpperCase()}</div>
                      )}
                      <span className="user-name">{currentUser.name}</span>
                    </div>
                  </>
              ) : (
                  <button onClick={() => handleSignIn()}>Sign in with Google</button>
              )}
              <button className="hamburger" onClick={() => menuOpen ? closeMobileMenu() : openMobileMenu()}
                      aria-label={menuOpen ? 'Close menu' : 'Open menu'} aria-expanded={menuOpen}>☰
              </button>
              {menuOpen && (
                  <>
                    <div className="mobile-menu-backdrop" onClick={closeMobileMenu}/>
                    <div className="mobile-menu">
                      <button onClick={() => { closeMobileMenu(); handleExport(); }}>Export</button>
                      <button onClick={() => { closeMobileMenu(); importRef.current?.click(); }}>Import</button>
                      <RefreshButton
                        onDone={() => {
                          closeMobileMenu();
                          void api.getShows().then(setAllShows);
                        }}
                        label="Refresh"
                      />
                      <div className="mobile-menu-theme-switch"><ThemeSwitcher/></div>
                      {currentUser ? (
                          <button onClick={() => { closeMobileMenu(); handleSignOut(); }}>Log out</button>
                      ) : (
                          <button onClick={() => { closeMobileMenu(); handleSignIn(); }}>Sign in</button>
                      )}
                    </div>
                  </>
              )}
            </nav>
          </header>

          <SearchBar
            ref={searchBarRef}
            onAdd={handleAdd}
            onPreview={handlePreview}
            onResultsOpenChange={isOpen => { searchResultsOpen.current = isOpen; }}
            mode={tab === 'MOVIES' ? 'movies' : 'shows'}
            onAddMovie={handleTrackMovie}
            onPreviewMovie={handlePreviewMovie}
            trackedMovies={movies}
          />

          <div className="tabs">
            {TABS.map(t => (
                <button
                    key={t.value}
                    ref={el => { if (el) tabRefs.current.set(t.value, el); else tabRefs.current.delete(t.value); }}
                    className={tab === t.value ? 'tab active' : 'tab'}
                    onClick={() => handleTabClick(t.value)}
                >
                  {t.label}
                </button>
            ))}
          </div>

          <div className={`popular-grid${slideDir ? ` slide-${slideDir}` : ''}`} ref={el => {
            popularRef.current = el;
          }}>
            {popularShows.map(p => (
                <div key={p.tmdbId} className="popular-card" onClick={() => handlePreview(p)}>
                  {p.posterPath && <img src={p.posterPath} alt={p.title}/>}
                  <div className="popular-title">{p.title}</div>
                </div>
            ))}
          </div>
          <div style={{textAlign: 'center', marginTop: '1rem'}}>
            <button className="auth-button" onClick={() => {
              const container = popularRef.current || document.documentElement;
              const width = container.getBoundingClientRect().width || window.innerWidth;
              const cols = computeCols(width);
              const nextRows = Math.max(1, popularRows) + 1;
              const nextLimit = nextRows * cols;
              setPopularRows(nextRows);
              api.getPopular(nextLimit + cols).then(shows => {
                const unique = dedupeShows(shows);
                setPopularShows(unique.slice(0, nextLimit));
              }).catch(() => setPopularShows([]));
            }}>Explore more
            </button>
          </div>

          <ScrollToTop/>

          {selected && (
              <ShowDetail
                  show={selected}
                  onClose={handleCloseModal}
                  onUpdate={handleUpdate}
                  onBeforeWrite={handleBeforeWrite}
                  onUntrack={currentUser ? () => handleDelete(selected.id) : undefined}
                  onAddOwnProvider={() => setAiProviderSettingsOpen(true)}
              />
          )}

          {preview && (
              <SearchPreview
                  result={preview}
                  onClose={handleCloseModal}
                  onTrack={handleAdd}
                  trackedShow={trackedForResult(preview, allShows)}
                  onUpdate={handleUpdate}
                  onAddOwnProvider={() => setAiProviderSettingsOpen(true)}
              />
          )}

          {(authPromptPayload || authMoviePromptPayload) && (
              <div className="modal-overlay" onClick={cancelAuthPrompt}>
                <div className="modal" onClick={e => e.stopPropagation()}>
                  <h3>Sign in required</h3>
                  <p>You need to sign in with your Google account to track {authMoviePromptPayload ? 'movies' : 'shows'}. Continue to sign
                    in?</p>
                  <div style={{
                    display: 'flex',
                    gap: 8,
                    justifyContent: 'flex-end',
                    marginTop: '1rem'
                  }}>
                    <button onClick={cancelAuthPrompt}>Cancel</button>
                    <button className="auth-button" onClick={continueAuthPrompt}>Continue</button>
                  </div>
                </div>
              </div>
          )}

        </div>
    );
  }

  if (authLoading) {
    return (
        <div className="dashboard" onTouchStart={handleGridTouchStart} onTouchEnd={handleGridTouchEnd}>
          <header className="app-header">
            <h1>📺 TV Tracker</h1>
          </header>
          <div className="auth-gate">
            <p>Loading…</p>
          </div>
        </div>
    );
  }

  if (!currentUser) {
    return (
        <div className="dashboard" onTouchStart={handleGridTouchStart} onTouchEnd={handleGridTouchEnd}>
          <header className="app-header">
            <h1>📺 TV Tracker</h1>
            <nav className="header-nav">
              <button onClick={() => handleSignIn()}>Sign in with Google</button>
              <ThemeSwitcher/>
              <button className="hamburger" onClick={() => menuOpen ? closeMobileMenu() : openMobileMenu()}
                      aria-label={menuOpen ? 'Close menu' : 'Open menu'} aria-expanded={menuOpen}>☰
              </button>
              {menuOpen && (
                  <>
                    <div className="mobile-menu-backdrop" onClick={closeMobileMenu}/>
                    <div className="mobile-menu">
                      <button onClick={() => { closeMobileMenu(); handleSignIn(); }}>Sign in</button>
                      <div className="mobile-menu-theme-switch"><ThemeSwitcher/></div>
                    </div>
                  </>
              )}
            </nav>
          </header>

          <SearchBar
            ref={searchBarRef}
            onAdd={handleAdd}
            onPreview={handlePreview}
            onResultsOpenChange={isOpen => { searchResultsOpen.current = isOpen; }}
            mode={tab === 'MOVIES' ? 'movies' : 'shows'}
            onAddMovie={handleTrackMovie}
            onPreviewMovie={handlePreviewMovie}
            trackedMovies={movies}
          />

          <div className="tabs">
            {TABS.map(t => (
                <button
                    key={t.value}
                    ref={el => { if (el) tabRefs.current.set(t.value, el); else tabRefs.current.delete(t.value); }}
                    className={tab === t.value ? 'tab active' : 'tab'}
                    onClick={() => handleTabClick(t.value)}
                >
                  {t.label}
                </button>
            ))}
          </div>

          {(tab as any) === 'POPULAR' ? (
              <div className="popular-grid">
                {popularShows.map(p => (
                    <div key={p.tmdbId ?? p.tvmazeId ?? p.title} className="popular-card"
                         onClick={() => handlePreview(p)}>
                      {p.posterPath && <img src={p.posterPath} alt={p.title}/>}
                      <div className="popular-title">{p.title}</div>
                    </div>
                ))}
              </div>
          ) : (
              <div className="auth-gate">
                <h2>Sign in to continue</h2>
                <p>Use your Google account to access your personal {tab === 'MOVIES' ? 'movie' : 'TV'} library.</p>
                <button className="auth-button" onClick={() => handleSignIn(tab as string)}>Continue
                  with Google
                </button>
              </div>
          )}

          {selected && (
              <ShowDetail
                  show={selected}
                  onClose={handleCloseModal}
                  onUpdate={handleUpdate}
                  onBeforeWrite={handleBeforeWrite}
                  onUntrack={currentUser ? () => handleDelete(selected.id) : undefined}
                  onAddOwnProvider={() => setAiProviderSettingsOpen(true)}
              />
          )}

          {preview && (
              <SearchPreview
                  result={preview}
                  onClose={handleCloseModal}
                  onTrack={handleAdd}
                  trackedShow={trackedForResult(preview, allShows)}
                  onUpdate={handleUpdate}
                  onAddOwnProvider={() => setAiProviderSettingsOpen(true)}
              />
          )}

          {(authPromptPayload || authMoviePromptPayload) && (
              <div className="modal-overlay" onClick={cancelAuthPrompt}>
                <div className="modal" onClick={e => e.stopPropagation()}>
                  <h3>Sign in required</h3>
                  <p>You need to sign in with your Google account to track {authMoviePromptPayload ? 'movies' : 'shows'}. Continue to sign
                    in?</p>
                  <div style={{
                    display: 'flex',
                    gap: 8,
                    justifyContent: 'flex-end',
                    marginTop: '1rem'
                  }}>
                    <button onClick={cancelAuthPrompt}>Cancel</button>
                    <button className="auth-button" onClick={continueAuthPrompt}>Continue</button>
                  </div>
                </div>
              </div>
          )}
        </div>
    );
  }

  return (
      <div className="dashboard" onTouchStart={handleGridTouchStart} onTouchEnd={handleGridTouchEnd}>
        <header className="app-header">
          <h1>📺 TV Tracker</h1>
          <nav className="header-nav">
            <ThemeSwitcher/>
            <input ref={importRef} type="file" accept=".json" style={{display: 'none'}}
                   onChange={handleImport}/>
            <div className="user-pill">
              {currentUser.picture ? (
                  <img src={currentUser.picture} alt={currentUser.name} className="user-avatar"/>
              ) : (
                  <div
                      className="avatar-initials">{(currentUser.name || '').split(' ').map(s => s[0]).filter(Boolean).slice(0, 2).join('').toUpperCase()}</div>
              )}
              <span className="user-name">{currentUser.name}</span>
            </div>
            <button className="hamburger" onClick={() => menuOpen ? closeMobileMenu() : openMobileMenu()}
                    aria-label={menuOpen ? 'Close menu' : 'Open menu'} aria-expanded={menuOpen}>☰
            </button>
            {menuOpen && (
                <>
                  <div className="mobile-menu-backdrop" onClick={closeMobileMenu}/>
                  <div className="mobile-menu">
                    <button onClick={() => { closeMobileMenu(); handleExport(); }}>Export</button>
                    <button onClick={() => { closeMobileMenu(); importRef.current?.click(); }}>Import</button>
                    <RefreshButton
                      onDone={() => {
                        closeMobileMenu();
                        void api.getShows().then(setAllShows);
                      }}
                      label="Refresh"
                    />
                    <div className="mobile-menu-theme-switch"><ThemeSwitcher/></div>
                    <button onClick={() => { closeMobileMenu(); handleSignOut(); }}>Log out</button>
                  </div>
                </>
            )}
          </nav>
        </header>

        <SearchBar
          ref={searchBarRef}
          onAdd={handleAdd}
          onPreview={handlePreview}
          onResultsOpenChange={isOpen => { searchResultsOpen.current = isOpen; }}
          mode={tab === 'MOVIES' ? 'movies' : 'shows'}
          onAddMovie={handleTrackMovie}
          onPreviewMovie={handlePreviewMovie}
          trackedMovies={movies}
        />

        <div className="tabs">
          {TABS.map(t => (
              <button
                  key={t.value}
                  ref={el => { if (el) tabRefs.current.set(t.value, el); else tabRefs.current.delete(t.value); }}
                  className={tab === t.value ? 'tab active' : 'tab'}
                  onClick={() => handleTabClick(t.value)}
              >
                {t.label}
              </button>
          ))}
        </div>

        <div className={`tab-content${slideDir ? ` slide-${slideDir}` : ''}`}>
          {tab === 'MOVIES' ? (
              <MovieLibrary
                movies={movies}
                onSelect={handleSelectMovie}
                onStatusChange={handleMovieStatusChange}
                onDelete={handleMovieDelete}
                onRefresh={handleMovieRefresh}
                onReorder={handleMovieReorder}
              />
          ) : groups ? (
              groups.length === 0
                  ? <p className="empty">No shows yet. Search and add one!</p>
                  : groups.map((g, i) => (
                      <div key={g.status}>
                        {i > 0 && <hr className="section-divider"/>}
                        <h2 className="section-heading">{STATUS_LABELS[g.status]}</h2>
                        <DraggableGrid {...gridProps} visibleShows={g.shows}/>
                      </div>
                  ))
          ) : (
              visibleShows.length === 0
                  ? <p className="empty">No shows here yet.</p>
                  : <DraggableGrid {...gridProps} visibleShows={visibleShows}/>
          )}
        </div>

        {selected && (
            <ShowDetail
                show={selected}
                onClose={handleCloseModal}
                onUpdate={handleUpdate}
                onBeforeWrite={handleBeforeWrite}
                onUntrack={currentUser ? () => handleDelete(selected.id) : undefined}
                onAddOwnProvider={() => setAiProviderSettingsOpen(true)}
            />
        )}

        {selectedMovie && (
            <MovieDetail
              movie={selectedMovie}
              onClose={handleCloseModal}
              onUpdate={handleMovieUpdate}
              onDelete={() => {
                if (selectedMovie.id) {
                  void handleMovieDelete({...selectedMovie, id: selectedMovie.id});
                }
              }}
              tracked={movies.some(movie => movie.id === selectedMovie.id)}
              onTrack={() => handleTrackMovie({
                tmdbId: selectedMovie.tmdbId,
                title: selectedMovie.title,
              })}
              onAddOwnProvider={() => setAiProviderSettingsOpen(true)}
            />
        )}

        {preview && (
            <SearchPreview
                result={preview}
                onClose={handleCloseModal}
                onTrack={handleAdd}
                trackedShow={trackedForResult(preview, allShows)}
                onUpdate={handleUpdate}
                onAddOwnProvider={() => setAiProviderSettingsOpen(true)}
            />
        )}

        {(authPromptPayload || authMoviePromptPayload) && (
            <div className="modal-overlay" onClick={cancelAuthPrompt}>
              <div className="modal" onClick={e => e.stopPropagation()}>
                <h3>Sign in required</h3>
                <p>You need to sign in with your Google account to track {authMoviePromptPayload ? 'movies' : 'shows'}. Continue to sign
                  in?</p>
                <div style={{
                  display: 'flex',
                  gap: 8,
                  justifyContent: 'flex-end',
                  marginTop: '1rem'
                }}>
                  <button onClick={cancelAuthPrompt}>Cancel</button>
                  <button className="auth-button" onClick={continueAuthPrompt}>Continue</button>
                </div>
              </div>
            </div>
        )}

        <ScrollToTop/>

        {importToast && (
            <div className="import-toast" onClick={() => setImportToast(null)}>
              ⚠️ {importToast}
            </div>
        )}

        {importing && (
            <div className="import-overlay">
              <div className="import-spinner"/>
              <p>Importing…</p>
            </div>
        )}
      </div>
  );
}
