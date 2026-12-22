import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { MovieDetail } from '../components/MovieDetail';
import { api } from '../api/client';
import type { MovieEntry, MoviePreview } from '../types';

vi.mock('../api/client', () => ({
  api: {
    updateMovieRating: vi.fn(),
    updateMovieRatingAspects: vi.fn(),
  },
}));

const movie: MovieEntry = {
  id: 'movie/1',
  tmdbId: 1,
  title: 'Arrival',
  status: 'PLANNED',
};
const preview: MoviePreview = {
  tmdbId: 1,
  title: 'Arrival',
  status: 'PLANNED',
};

describe('MovieDetail personal rating', () => {
  it('shows match prediction for an unrated, unwatched search preview', () => {
    render(
      <MovieDetail
        movie={preview}
        onClose={vi.fn()}
        onUpdate={vi.fn()}
        onDelete={vi.fn()}
      />,
    );

    expect(screen.getByRole('button', { name: 'Will I love it?' })).toBeInTheDocument();
  });

  it('keeps an unset rating null unless the slider is changed', () => {
    vi.mocked(api.updateMovieRating).mockResolvedValue(movie);
    render(
      <MovieDetail
        movie={movie}
        onClose={vi.fn()}
        onUpdate={vi.fn()}
        onDelete={vi.fn()}
        tracked
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'My Rating' }));
    expect(screen.getByText('Not rated')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Rate!' }));

    expect(api.updateMovieRating).toHaveBeenCalledWith('movie/1', null);
  });

  it('allows choosing an explicit zero rating from an unset rating', () => {
    vi.mocked(api.updateMovieRating).mockResolvedValue(movie);
    render(
      <MovieDetail
        movie={movie}
        onClose={vi.fn()}
        onUpdate={vi.fn()}
        onDelete={vi.fn()}
        tracked
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'My Rating' }));
    fireEvent.click(screen.getByRole('button', { name: 'Set rating to 0' }));
    expect(screen.getByText('0/10')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Rate!' }));

    expect(api.updateMovieRating).toHaveBeenCalledWith('movie/1', 0);
  });

  it('links Rotten Tomatoes score to a title search', () => {
    render(
      <MovieDetail
        movie={{ ...movie, rottenTomatoesScore: '94%' }}
        onClose={vi.fn()}
        onUpdate={vi.fn()}
        onDelete={vi.fn()}
      />,
    );

    const link = screen.getByRole('link', { name: '🍅 94%' });
    expect(link).toHaveAttribute(
      'href',
      'https://www.rottentomatoes.com/search?search=Arrival',
    );
    expect(link).toHaveAttribute('target', '_blank');
  });

  it('does not create a default rating and saves null when cleared', async () => {
    vi.mocked(api.updateMovieRating).mockResolvedValue(movie);
    render(
      <MovieDetail
        movie={{ ...movie, personalRating: 8 }}
        onClose={vi.fn()}
        onUpdate={vi.fn()}
        onDelete={vi.fn()}
        tracked
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'My Rating: 8.0/10' }));
    fireEvent.click(screen.getByRole('button', { name: 'Clear rating' }));
    expect(screen.getByText('Not rated')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Rate!' }));

    expect(api.updateMovieRating).toHaveBeenCalledWith('movie/1', null);
  });

  it('opens saved movie details and autosaves updated selections to local movie data', async () => {
    const updatedMovie: MovieEntry = {
      ...movie,
      personalRating: 8,
      ratingAspects: { story: 3, pacing: 1 },
    };
    const onUpdate = vi.fn();
    vi.mocked(api.updateMovieRatingAspects).mockResolvedValue(updatedMovie);
    render(
      <MovieDetail
        movie={{ ...movie, personalRating: 8, ratingAspects: { story: 3 } }}
        onClose={vi.fn()}
        onUpdate={onUpdate}
        onDelete={vi.fn()}
        tracked
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'My Rating: 8.0/10' }));
    fireEvent.click(screen.getByRole('button', { name: 'Add details' }));
    expect(within(screen.getByRole('radiogroup', { name: 'Story' })).getByRole('radio', { name: 'Great' })).toHaveAttribute('aria-checked', 'true');
    fireEvent.click(within(screen.getByRole('radiogroup', { name: 'Pacing' })).getByRole('radio', { name: 'Weak' }));

    await waitFor(() => {
      expect(api.updateMovieRatingAspects).toHaveBeenCalledWith('movie/1', { story: 3, pacing: 1 });
    });
    await waitFor(() => {
      expect(onUpdate).toHaveBeenLastCalledWith(expect.objectContaining({
        ratingAspects: { story: 3, pacing: 1 },
      }));
    });
  });
});
