import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError, api } from '../api/client';
import { MatchPanel } from '../components/MatchPanel';
import type { MatchScoreResult } from '../types';

const score = (verdict: MatchScoreResult['verdict']): MatchScoreResult => ({
  percent: 72,
  verdict,
  confidence: 'medium',
  reason: 'A match result.',
  source: 'LLM',
  provider: 'groq',
  cached: false,
  computedAt: '2026-01-01T00:00:00Z',
});

describe('MatchPanel', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  it.each([
    ['LIKELY_FAVORITE', 'Likely a favorite'],
    ['LIKELY_LIKE', 'Likely a good fit'],
    ['UNSURE', 'Could go either way'],
    ['UNLIKELY', 'Probably not for you'],
  ] as const)('shows a friendly label for %s', async (verdict, label) => {
    vi.spyOn(api, 'getMatch').mockRejectedValue(new ApiRequestError(404, ''));
    vi.spyOn(api, 'postMatch').mockResolvedValue(score(verdict));

    render(<MatchPanel tmdbId={42} mediaType="tv" eligible />);
    fireEvent.click(screen.getByRole('button', { name: 'Will I love it?' }));

    expect(await screen.findByText(label)).toBeInTheDocument();
    expect(screen.getByText(/your rated titles and ratings are sent to the configured AI provider/i))
      .toBeInTheDocument();
  });

  it('shows a short message for candidate-unavailable responses', async () => {
    vi.spyOn(api, 'getMatch').mockRejectedValue(new ApiRequestError(404, ''));
    vi.spyOn(api, 'postMatch').mockRejectedValue(
      new ApiRequestError(503, '{"code":"CANDIDATE_UNAVAILABLE"}'),
    );

    render(<MatchPanel tmdbId={42} mediaType="tv" eligible />);
    fireEvent.click(screen.getByRole('button', { name: 'Will I love it?' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      "This title's details are temporarily unavailable. Try again later.",
    );
  });

  it('shows a short cooldown message for HTTP 429', async () => {
    vi.spyOn(api, 'getMatch').mockRejectedValue(new ApiRequestError(404, ''));
    vi.spyOn(api, 'postMatch').mockRejectedValue(new ApiRequestError(429, ''));

    render(<MatchPanel tmdbId={42} mediaType="tv" eligible />);
    fireEvent.click(screen.getByRole('button', { name: 'Will I love it?' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Please wait a moment before trying this match again.',
    );
  });

  it('checks the cached GET once after the 45-second POST timeout', async () => {
    vi.useFakeTimers();
    const getMatch = vi.spyOn(api, 'getMatch')
      .mockRejectedValueOnce(new ApiRequestError(404, ''))
      .mockResolvedValueOnce(score('LIKELY_FAVORITE'));
    vi.spyOn(api, 'postMatch').mockImplementation((_id, _type, _refresh, signal) =>
      new Promise((_resolve, reject) => {
        signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')), {
          once: true,
        });
      }));

    render(<MatchPanel tmdbId={42} mediaType="tv" eligible />);
    fireEvent.click(screen.getByRole('button', { name: 'Will I love it?' }));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(45_000);
    });

    expect(screen.getByText('Likely a favorite')).toBeInTheDocument();
    expect(getMatch).toHaveBeenCalledTimes(2);
    expect(getMatch).toHaveBeenLastCalledWith(42, 'tv', expect.anything());
  });

  it('aborts a timed-out recovery GET and ends the loading state', async () => {
    vi.useFakeTimers();
    const getMatch = vi.spyOn(api, 'getMatch')
      .mockRejectedValueOnce(new ApiRequestError(404, ''))
      .mockImplementationOnce((_id, _type, signal) =>
        new Promise((_resolve, reject) => {
          signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')), {
            once: true,
          });
        }));
    vi.spyOn(api, 'postMatch').mockImplementation((_id, _type, _refresh, signal) =>
      new Promise((_resolve, reject) => {
        signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')), {
          once: true,
        });
      }));

    render(<MatchPanel tmdbId={42} mediaType="tv" eligible />);
    fireEvent.click(screen.getByRole('button', { name: 'Will I love it?' }));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(45_000);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10_000);
    });

    expect(screen.getByRole('alert')).toHaveTextContent(
      'This match is taking longer than expected. Try again in a moment.',
    );
    expect(screen.queryByText('Reading your taste...')).not.toBeInTheDocument();
    expect(getMatch.mock.calls[1][2]?.aborted).toBe(true);
  });
});
