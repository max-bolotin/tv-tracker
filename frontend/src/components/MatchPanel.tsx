import { useEffect, useRef, useState } from 'react';
import { ApiRequestError, api } from '../api/client';
import type { MatchScoreResult } from '../types';

const WILL_I_LOVE_IT = 'Will I love it?';

interface Props {
  tmdbId?: number | null;
  mediaType: 'tv' | 'movie';
  eligible: boolean;
  onAddOwnProvider?: () => void;
}

export function MatchPanel({ tmdbId, mediaType, eligible, onAddOwnProvider }: Props) {
  const [result, setResult] = useState<MatchScoreResult | null>(null);
  const [loading, setLoading] = useState(false);
  const [hidden, setHidden] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const loadController = useRef<AbortController | null>(null);

  useEffect(() => {
    if (!eligible || tmdbId == null) return;
    if (mediaType === 'movie' && typeof api.getMovieMatch !== 'function') return;
    if (mediaType === 'tv' && typeof api.getMatch !== 'function') return;
    const controller = new AbortController();
    const request = mediaType === 'movie'
      ? api.getMovieMatch(tmdbId, controller.signal)
      : api.getMatch(tmdbId, 'tv', controller.signal);
    void request.then(setResult).catch((cause: unknown) => {
      if (cause instanceof ApiRequestError && cause.status === 403) setHidden(true);
      if (!(cause instanceof ApiRequestError) || cause.status !== 404) {
        if (cause instanceof ApiRequestError && cause.status !== 404) setError('Could not load match.');
      }
    });
    return () => controller.abort();
  }, [eligible, tmdbId, mediaType]);

  const compute = async (refresh = false) => {
    if (!eligible || tmdbId == null) return;
    if (mediaType === 'movie' && typeof api.postMovieMatch !== 'function') return;
    if (mediaType === 'tv' && typeof api.postMatch !== 'function') return;
    loadController.current?.abort();
    const controller = new AbortController();
    loadController.current = controller;
    const timeout = window.setTimeout(() => controller.abort(), 15_000);
    setLoading(true);
    setError(null);
    try {
      const next = mediaType === 'movie'
        ? await api.postMovieMatch(tmdbId, refresh, controller.signal)
        : await api.postMatch(tmdbId, 'tv', refresh, controller.signal);
      setResult(next);
    } catch (cause) {
      if (controller.signal.aborted) {
        setError('Reading your taste took too long. Retry.');
      } else if (cause instanceof ApiRequestError && cause.status === 403) {
        setHidden(true);
      } else {
        setError('Could not calculate a match. Retry.');
      }
    } finally {
      window.clearTimeout(timeout);
      setLoading(false);
    }
  };

  if (hidden || !eligible || tmdbId == null) return null;

  return (
    <div className="match-panel" aria-live="polite">
      {!result && !loading && (
        <button className="match-button" onClick={() => void compute(false)} aria-busy={loading}>
          {WILL_I_LOVE_IT}
        </button>
      )}
      {loading && (
        <div className="match-loading" aria-busy="true">
          <span>Reading your taste...</span>
          <span className="match-dots" aria-hidden="true"><i /><i /><i /></span>
        </div>
      )}
      {result && !loading && (
        <div className="match-result">
          <div className="match-ring" style={{ '--match-percent': `${result.percent * 3.6}deg` } as React.CSSProperties}>
            <strong>{result.percent}%</strong>
          </div>
          <div className="match-copy">
            <span className="match-source">
              {result.source === 'LLM' ? `AI match · ${result.provider ?? 'provider'}` : 'Heuristic estimate'}
            </span>
            <strong>{result.verdict.replace(/_/g, ' ')}</strong>
            {result.requiredRatings != null && result.ratingCount != null
              ? <p>Rate a few more shows to unlock this ({result.ratingCount} of {result.requiredRatings})</p>
              : <p>{result.reason}</p>}
            {result.providerWarning && <p className="match-provider-warning" role="alert">{result.providerWarning}</p>}
            {result.source === 'HEURISTIC' && (
              <button className="match-recalculate" onClick={() => onAddOwnProvider?.()}>
                Add your own AI provider
              </button>
            )}
            <button className="match-recalculate" onClick={() => void compute(true)}>Recalculate</button>
          </div>
        </div>
      )}
      {error && (
        <div className="match-error" role="alert">
          <span>{error}</span>
          <button onClick={() => void compute(false)}>Retry</button>
        </div>
      )}
    </div>
  );
}
