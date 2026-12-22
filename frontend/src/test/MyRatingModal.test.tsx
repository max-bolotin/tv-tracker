import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MyRatingModal } from '../components/MyRatingModal';
import type { RatingAspects } from '../types';

interface RatingRecord {
  personalRating?: number | null;
  ratingAspects?: RatingAspects;
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(res => { resolve = res; });
  return { promise, resolve };
}

describe('MyRatingModal rating details', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.useRealTimers();
    window.history.replaceState({}, '', window.location.href);
  });

  it('labels the fidelity row for adapted titles and keeps its key', async () => {
    const saveAspects = vi.fn(async (ratingAspects: RatingAspects) => ({
      personalRating: 8,
      ratingAspects,
    }));
    render(
      <MyRatingModal
        entityKey="show:1"
        title="My Rating"
        isOpen
        record={{ personalRating: 8 }}
        defaultRating={6}
        saveRating={async personalRating => ({ personalRating })}
        saveAspects={saveAspects}
        onUpdate={vi.fn()}
        onClose={vi.fn()}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Add details' }));
    fireEvent.click(
      within(screen.getByRole('radiogroup', { name: 'Faithful to the original (if adapted)' }))
        .getByRole('radio', { name: 'Great' }),
    );

    await waitFor(() => expect(saveAspects).toHaveBeenCalledWith({ fidelity: 3 }));
  });

  it.each(['X button', 'Close button', 'outside click', 'Escape', 'browser Back'])(
    'closes on %s',
    closeMethod => {
      vi.spyOn(window.history, 'back').mockImplementation(() => {});
      const onClose = vi.fn();
      render(
        <MyRatingModal
          entityKey="show:1"
          title="My Rating"
          isOpen
          record={{ personalRating: 8 }}
          defaultRating={6}
          saveRating={async personalRating => ({ personalRating })}
          saveAspects={async ratingAspects => ({ personalRating: 8, ratingAspects })}
          onUpdate={vi.fn()}
          onClose={onClose}
        />,
      );

      if (closeMethod === 'X button') {
        fireEvent.click(screen.getByRole('button', { name: 'Close personal rating' }));
      } else if (closeMethod === 'Close button') {
        fireEvent.click(screen.getByRole('button', { name: 'Close' }));
      } else if (closeMethod === 'outside click') {
        fireEvent.click(document.querySelector('.rating-modal-backdrop')!);
      } else if (closeMethod === 'Escape') {
        fireEvent.keyDown(window, { key: 'Escape' });
      } else {
        fireEvent(window, new PopStateEvent('popstate', { state: { ratingModalReturn: true } }));
      }
      if (closeMethod !== 'browser Back') {
        fireEvent(window, new PopStateEvent('popstate', { state: { ratingModalReturn: true } }));
      }

      expect(onClose).toHaveBeenCalledOnce();
    },
  );

  it('coalesces updates while saving and completes a queued save after closing', async () => {
    vi.useFakeTimers();
    const firstRequest = deferred<RatingRecord>();
    const saveAspects = vi.fn<(aspects: RatingAspects) => Promise<RatingRecord>>()
      .mockReturnValueOnce(firstRequest.promise)
      .mockImplementation(async aspects => ({ personalRating: 8, ratingAspects: aspects }));
    const onUpdate = vi.fn();

    function Harness() {
      const [isOpen, setIsOpen] = useState(true);
      return (
        <>
          {!isOpen && <button onClick={() => setIsOpen(true)}>Reopen</button>}
          <MyRatingModal
            entityKey="show:1"
            title="My Rating"
            isOpen={isOpen}
            record={{ personalRating: 8 }}
            defaultRating={6}
            saveRating={async personalRating => ({ personalRating })}
            saveAspects={saveAspects}
            onUpdate={onUpdate}
            onClose={() => setIsOpen(false)}
          />
        </>
      );
    }

    render(<Harness />);
    fireEvent.click(screen.getByRole('button', { name: 'Add details' }));
    fireEvent.click(within(screen.getByRole('radiogroup', { name: 'Story' })).getByRole('radio', { name: 'Great' }));
    await act(async () => { vi.advanceTimersByTime(250); });
    expect(saveAspects).toHaveBeenCalledTimes(1);
    expect(saveAspects).toHaveBeenLastCalledWith({ story: 3 });

    fireEvent.click(within(screen.getByRole('radiogroup', { name: 'Pacing' })).getByRole('radio', { name: 'Weak' }));
    await act(async () => { vi.advanceTimersByTime(250); });
    expect(saveAspects).toHaveBeenCalledTimes(1);

    await act(async () => {
      firstRequest.resolve({ personalRating: 8, ratingAspects: { story: 3 } });
      await firstRequest.promise;
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(saveAspects).toHaveBeenCalledTimes(2);
    expect(saveAspects).toHaveBeenLastCalledWith({ story: 3, pacing: 1 });
    expect(document.querySelector('.rating-aspect-save-state')).toHaveTextContent('Saved');

    fireEvent.click(within(screen.getByRole('radiogroup', { name: 'Characters' })).getByRole('radio', { name: 'OK' }));
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    await act(async () => { vi.advanceTimersByTime(250); });
    expect(saveAspects).toHaveBeenCalledTimes(3);
    expect(saveAspects).toHaveBeenLastCalledWith({ story: 3, pacing: 1, characters: 2 });
  });
});
