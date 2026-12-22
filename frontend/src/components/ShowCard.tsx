import { useState } from 'react';
import type { TrackedShow } from '../types';

const STATUS_LABELS: Record<string, string> = {
  WATCHING_NOW: 'Watching Now',
  NOT_WATCHED: 'Not Watched',
  UP_TO_DATE: 'Up to Date',
  FINISHED: 'Finished',
  DROPPED: 'Dropped',
};

interface Props {
  show: TrackedShow;
  onClick: () => void;
  onDelete: () => void;
  onRefresh: () => Promise<void>;
}

export function ShowCard({ show, onClick, onDelete, onRefresh }: Props) {
  const [refreshing, setRefreshing] = useState(false);

  const handleClick = (e: React.MouseEvent) => {
    if ((e.target as HTMLElement).closest('button')) return;
    onClick();
  };

  const handleRefresh = async (e: React.MouseEvent) => {
    e.stopPropagation();
    setRefreshing(true);
    try {
      await onRefresh();
    } finally {
      setRefreshing(false);
    }
  };

  return (
    <div className="show-card" onClick={handleClick}>
      {show.posterPath
        ? <img src={show.posterPath} alt={show.title} />
        : <div className="poster-placeholder">{show.title[0]}</div>
      }
      <div className="card-info">
        <h3>{show.title}</h3>
        <span className="seasons-count">{show.totalSeasons} season{show.totalSeasons !== 1 ? 's' : ''}</span>
        <span className={`badge production-${show.productionStatus.toLowerCase()}`}>
          {show.productionStatus === 'ONGOING' ? 'Ongoing' : 'Ended'}
        </span>
        <span className={`badge status-${show.watchStatus.toLowerCase()}`}>
          {STATUS_LABELS[show.watchStatus]}
        </span>
        {(show.personalRating != null || show.imdbRating || show.tmdbRating != null || show.rtRating) && (
          <div className="card-ratings">
            {show.personalRating != null && <span className="rating-personal">★ {show.personalRating.toFixed(1).replace(/\.0$/, '')}/10</span>}
            {show.imdbRating && <span className="rating-imdb">IMDb {show.imdbRating}</span>}
            {!show.imdbRating && show.tmdbRating != null && (
              <span className="rating-tmdb">TMDB {show.tmdbRating.toFixed(1)}</span>
            )}
            {show.rtRating && <span className="rating-rt">🍅 {show.rtRating}</span>}
          </div>
        )}
      </div>
      <button
        className={`refresh-card-btn${refreshing ? ' spinning' : ''}`}
        onClick={handleRefresh}
        title="Refresh metadata"
        disabled={refreshing}
      >⟳</button>
      <button
        className="delete-btn"
        onClick={e => { e.stopPropagation(); onDelete(); }}
        title="Remove"
        aria-label={`Remove ${show.title}`}
      >✕</button>
    </div>
  );
}
