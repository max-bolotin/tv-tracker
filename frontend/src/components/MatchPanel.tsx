import { useEffect, useRef, useState } from 'react';
import { ApiRequestError, api } from '../api/client';
import type { MatchScoreResult } from '../types';

const WILL_I_LOVE_IT = 'Will I love it?';
const TIMEOUT_MESSAGE = 'This match is taking longer than expected. Try again in a moment.';
const RECOVERY_TIMEOUT_MS = 10_000;

const verdictLabels: Record<MatchScoreResult['verdict'], string> = {
  LIKELY_FAVORITE: 'Likely a favorite',
  LIKELY_LIKE: 'Likely a good fit',
  UNSURE: 'Could go either way',
  UNLIKELY: 'Probably not for you',
};

interface Props {
  tmdbId?: number | null;
  mediaType: 'tv' | 'movie';
  eligible: boolean;
  onAddOwnProvider?: () => void;
}

function getMatch(id: number, type: Props['mediaType'], signal?: AbortSignal) {
  return type === 'movie' ? api.getMovieMatch(id, signal) : api.getMatch(id, 'tv', signal);
}

function postMatch(id: number, type: Props['mediaType'], refresh: boolean, signal: AbortSignal) {
  return type === 'movie'
    ? api.postMovieMatch(id, refresh, signal)
    : api.postMatch(id, 'tv', refresh, signal);
}

export function MatchPanel({ tmdbId, mediaType, eligible, onAddOwnProvider }: Props) {
  const [result, setResult] = useState<MatchScoreResult | null>(null);
  const [loading, setLoading] = useState(false);
  const [hidden, setHidden] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const loadController = useRef<AbortController | null>(null);
  const recoveryController = useRef<AbortController | null>(null);

  useEffect(() => {
    if (!eligible || tmdbId == null) return;
    if (mediaType === 'movie' && typeof api.getMovieMatch !== 'function') return;
    if (mediaType === 'tv' && typeof api.getMatch !== 'function') return;
    const controller = new AbortController();
    const request = getMatch(tmdbId, mediaType, controller.signal);
    void request.then(setResult).catch((cause: unknown) => {
      if (controller.signal.aborted) return;
      if (cause instanceof ApiRequestError && cause.status === 403) setHidden(true);
      else if (!(cause instanceof ApiRequestError) || cause.status !== 404) {
        setError(messageForError(cause, 'Could not load match.'));
      }
    });
    return () => {
      controller.abort();
      loadController.current?.abort();
      loadController.current = null;
      recoveryController.current?.abort();
      recoveryController.current = null;
    };
  }, [eligible, tmdbId, mediaType]);

  const compute = async (refresh = false) => {
    if (!eligible || tmdbId == null) return;
    if (mediaType === 'movie' && typeof api.postMovieMatch !== 'function') return;
    if (mediaType === 'tv' && typeof api.postMatch !== 'function') return;
    loadController.current?.abort();
    recoveryController.current?.abort();
    recoveryController.current = null;
    const controller = new AbortController();
    loadController.current = controller;
    let timedOut = false;
    const timeout = window.setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, 45_000);
    setLoading(true);
    setError(null);
    try {
      const next = await postMatch(tmdbId, mediaType, refresh, controller.signal);
      setResult(next);
    } catch (cause) {
      if (timedOut) {
        const recovery = new AbortController();
        recoveryController.current = recovery;
        const recoveryTimeout = window.setTimeout(() => recovery.abort(), RECOVERY_TIMEOUT_MS);
        try {
          const cached = await getMatch(tmdbId, mediaType, recovery.signal);
          if (loadController.current === controller && recoveryController.current === recovery) setResult(cached);
        } catch (recoveryCause) {
          if (loadController.current !== controller || recoveryController.current !== recovery) return;
          if (recovery.signal.aborted) {
            setError(TIMEOUT_MESSAGE);
          } else if (recoveryCause instanceof ApiRequestError && recoveryCause.status === 403) {
            setHidden(true);
          } else if (recoveryCause instanceof ApiRequestError && recoveryCause.status === 404) {
            setError(TIMEOUT_MESSAGE);
          } else {
            setError(messageForError(recoveryCause, TIMEOUT_MESSAGE));
          }
        } finally {
          window.clearTimeout(recoveryTimeout);
          if (recoveryController.current === recovery) recoveryController.current = null;
        }
      } else if (controller.signal.aborted) {
        return;
      } else if (cause instanceof ApiRequestError && cause.status === 403) {
        setHidden(true);
      } else {
        setError(messageForError(cause, 'Could not calculate a match. Retry.'));
      }
    } finally {
      window.clearTimeout(timeout);
      if (loadController.current === controller) {
        loadController.current = null;
        setLoading(false);
      }
    }
  };

  if (hidden || !eligible || tmdbId == null) return null;

  return (
    <div className="match-panel" aria-live="polite">
      <p className="match-privacy-notice">
        To generate an AI match, your rated titles and ratings are sent to the configured AI provider.
      </p>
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
            <strong>{verdictLabels[result.verdict]}</strong>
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

function messageForError(cause: unknown, fallback: string): string {
  if (!(cause instanceof ApiRequestError)) return fallback;
  if (cause.status === 429) return 'Please wait a moment before trying this match again.';
  if (cause.status === 503 && isCandidateUnavailable(cause.body)) {
    return "This title's details are temporarily unavailable. Try again later.";
  }
  return fallback;
}

function isCandidateUnavailable(body: string): boolean {
  try {
    return (JSON.parse(body) as { code?: string }).code === 'CANDIDATE_UNAVAILABLE';
  } catch {
    return false;
  }
}
