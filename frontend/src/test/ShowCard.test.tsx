import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { TrackedShow } from '../types';
import { ShowCard } from '../components/ShowCard';

const show: TrackedShow = {
  id: 'show-1',
  title: 'Tracked show',
  totalSeasons: 1,
  productionStatus: 'ONGOING',
  watchStatus: 'WATCHING_NOW',
  seasons: [],
};

describe('ShowCard', () => {
  it('exposes and invokes the remove action', () => {
    const onDelete = vi.fn();
    render(
      <ShowCard
        show={show}
        onClick={vi.fn()}
        onDelete={onDelete}
        onRefresh={vi.fn()}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Remove Tracked show' }));

    expect(onDelete).toHaveBeenCalledOnce();
  });

  it('shows TMDB rating as a labeled fallback when IMDb rating is unavailable', () => {
    render(
      <ShowCard
        show={{ ...show, tmdbRating: 7.8 }}
        onClick={vi.fn()}
        onDelete={vi.fn()}
        onRefresh={vi.fn()}
      />,
    );

    expect(screen.getByText('TMDB 7.8')).toBeInTheDocument();
  });

  it('prefers IMDb rating over the TMDB fallback', () => {
    render(
      <ShowCard
        show={{ ...show, imdbRating: '8.2', tmdbRating: 7.8 }}
        onClick={vi.fn()}
        onDelete={vi.fn()}
        onRefresh={vi.fn()}
      />,
    );

    expect(screen.getByText('IMDb 8.2')).toBeInTheDocument();
    expect(screen.queryByText('TMDB 7.8')).not.toBeInTheDocument();
  });
});
