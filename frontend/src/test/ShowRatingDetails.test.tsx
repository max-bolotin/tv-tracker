import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { api } from '../api/client';
import { ShowDetail } from '../components/ShowDetail';
import type { TrackedShow } from '../types';

vi.mock('../api/client', () => ({
  api: {
    updatePersonalRating: vi.fn(),
    updateRatingAspects: vi.fn(),
  },
}));

const show: TrackedShow = {
  id: 'show/1',
  title: 'The Expanse',
  totalSeasons: 0,
  productionStatus: 'ENDED',
  watchStatus: 'FINISHED',
  seasons: [],
  personalRating: 9,
  ratingAspects: { story: 3, world: 2 },
};

describe('ShowDetail rating details', () => {
  it('prefills saved aspect selections and autosaves updated values', async () => {
    const updatedShow: TrackedShow = { ...show, ratingAspects: { story: 3, world: 2, pacing: 1 } };
    const onUpdate = vi.fn();
    vi.mocked(api.updateRatingAspects).mockResolvedValue(updatedShow);
    render(
      <ShowDetail
        show={show}
        onClose={vi.fn()}
        onUpdate={onUpdate}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'My Rating: 9.0/10' }));
    fireEvent.click(screen.getByRole('button', { name: 'Add details' }));
    expect(within(screen.getByRole('radiogroup', { name: 'Story' })).getByRole('radio', { name: 'Great' })).toHaveAttribute('aria-checked', 'true');
    expect(within(screen.getByRole('radiogroup', { name: 'World & atmosphere' })).getByRole('radio', { name: 'OK' })).toHaveAttribute('aria-checked', 'true');

    fireEvent.click(within(screen.getByRole('radiogroup', { name: 'Pacing' })).getByRole('radio', { name: 'Weak' }));
    await waitFor(() => {
      expect(api.updateRatingAspects).toHaveBeenCalledWith('show/1', { story: 3, world: 2, pacing: 1 });
    });
    await waitFor(() => {
      expect(onUpdate).toHaveBeenLastCalledWith(expect.objectContaining({
        ratingAspects: { story: 3, world: 2, pacing: 1 },
      }));
    });
  });

  it('keeps the modal open after saving a rating and then offers details', async () => {
    vi.mocked(api.updatePersonalRating).mockResolvedValue({ ...show, personalRating: 6 });
    render(
      <ShowDetail
        show={{ ...show, personalRating: null, ratingAspects: undefined }}
        onClose={vi.fn()}
        onUpdate={vi.fn()}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'My Rating' }));
    fireEvent.click(screen.getByRole('button', { name: 'Rate!' }));

    await waitFor(() => expect(api.updatePersonalRating).toHaveBeenCalledWith('show/1', 6));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Add details' })).toBeInTheDocument();
    const savedNotice = await screen.findByText('Saved');
    expect(savedNotice).toHaveClass('rating-saved-state');
    expect(savedNotice.parentElement).toHaveClass('rating-value-row');
  });
});
