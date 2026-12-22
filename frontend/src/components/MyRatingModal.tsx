import { useCallback, useEffect, useRef, useState } from 'react';
import type { KeyboardEvent as ReactKeyboardEvent } from 'react';
import type { RatingAspectKey, RatingAspects, RatingAspectValue } from '../types';

type RatedEntity = {
  personalRating?: number | null;
  ratingAspects?: RatingAspects | null;
};

interface Props<T extends RatedEntity> {
  entityKey: string;
  title: string;
  isOpen: boolean;
  record: T;
  defaultRating: number | null;
  allowClearRating?: boolean;
  saveRating: (rating: number | null) => Promise<T>;
  saveAspects: (ratingAspects: RatingAspects) => Promise<T>;
  onUpdate: (record: T) => void;
  onClose: () => void;
}

const ASPECTS: { key: RatingAspectKey; label: string }[] = [
  { key: 'story', label: 'Story' },
  { key: 'pacing', label: 'Pacing' },
  { key: 'characters', label: 'Characters' },
  { key: 'world', label: 'World & atmosphere' },
  { key: 'tone', label: 'Tone & humor' },
  { key: 'fidelity', label: 'Faithful to the original (if adapted)' },
];

const OPTIONS: { value: RatingAspectValue | undefined; label: string }[] = [
  { value: undefined, label: 'N/A' },
  { value: 1, label: 'Weak' },
  { value: 2, label: 'OK' },
  { value: 3, label: 'Great' },
];

function aspectMap(value: RatingAspects | null | undefined): RatingAspects {
  return value ? { ...value } : {};
}

function storedAspects(value: RatingAspects): RatingAspects | undefined {
  return Object.keys(value).length > 0 ? value : undefined;
}

function RatingAspectsPanel({
  values,
  onChange,
  saveState,
}: {
  values: RatingAspects;
  onChange: (key: RatingAspectKey, value: RatingAspectValue | undefined) => void;
  saveState: 'idle' | 'saving' | 'saved' | 'error';
}) {
  return (
    <section className="rating-aspects-panel" aria-label="Optional rating details">
      <p className="rating-aspects-hint">
        Optional. Your answers help the AI predict what you&apos;ll love next.
      </p>
      <div className="rating-aspect-rows">
        {ASPECTS.map(({ key, label }) => {
          const selected = values[key];
          return (
            <fieldset className="rating-aspect-row" key={key}>
              <legend>{label}</legend>
              <div className="rating-aspect-options" role="radiogroup" aria-label={label}>
                {OPTIONS.map((option, index) => {
                  const checked = selected === option.value;
                  return (
                    <button
                      type="button"
                      role="radio"
                      aria-checked={checked}
                      tabIndex={checked || (selected == null && index === 0) ? 0 : -1}
                      className={`rating-aspect-option${checked ? ' selected' : ''}`}
                      key={option.label}
                      onClick={() => onChange(key, checked ? undefined : option.value)}
                      onKeyDown={(event: ReactKeyboardEvent<HTMLButtonElement>) => {
                        const nextIndex = event.key === 'ArrowRight' || event.key === 'ArrowDown'
                          ? (index + 1) % OPTIONS.length
                          : event.key === 'ArrowLeft' || event.key === 'ArrowUp'
                            ? (index + OPTIONS.length - 1) % OPTIONS.length
                            : -1;
                        if (nextIndex >= 0) {
                          event.preventDefault();
                          const next = OPTIONS[nextIndex];
                          onChange(key, next.value);
                          event.currentTarget.parentElement
                            ?.querySelectorAll<HTMLButtonElement>('[role="radio"]')[nextIndex]
                            ?.focus();
                        } else if (event.key === ' ') {
                          event.preventDefault();
                          onChange(key, checked ? undefined : option.value);
                        }
                      }}
                    >
                      {option.label}
                    </button>
                  );
                })}
              </div>
            </fieldset>
          );
        })}
      </div>
      <p className={`rating-aspect-save-state ${saveState}`} role={saveState === 'error' ? 'alert' : 'status'}>
        {saveState === 'saving' && 'Saving…'}
        {saveState === 'saved' && 'Saved'}
        {saveState === 'error' && 'Could not save details. Change an answer to retry.'}
      </p>
    </section>
  );
}

export function MyRatingModal<T extends RatedEntity>({
  entityKey,
  title,
  isOpen,
  record,
  defaultRating,
  allowClearRating = false,
  saveRating,
  saveAspects,
  onUpdate,
  onClose,
}: Props<T>) {
  const [rating, setRating] = useState<number | null>(record.personalRating ?? defaultRating);
  const [ratingSaved, setRatingSaved] = useState(record.personalRating != null);
  const [ratingSaveNotice, setRatingSaveNotice] = useState(false);
  const [detailsOpen, setDetailsOpen] = useState(false);
  const [aspectValues, setAspectValues] = useState<RatingAspects>(() => aspectMap(record.ratingAspects));
  const [aspectSaveState, setAspectSaveState] = useState<'idle' | 'saving' | 'saved' | 'error'>('idle');
  const [savingRating, setSavingRating] = useState(false);
  const [ratingError, setRatingError] = useState<string | null>(null);

  const latestAspects = useRef(aspectMap(record.ratingAspects));
  const localAspectsChanged = useRef(false);
  const recordRef = useRef(record);
  const saveRatingRef = useRef(saveRating);
  const saveAspectsRef = useRef(saveAspects);
  const updateRef = useRef(onUpdate);
  const closeRef = useRef(onClose);
  const historyEntryActive = useRef(false);
  const historyBackPending = useRef(false);
  const ratingSaveNoticeTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const queue = useRef<{
    inFlight: boolean;
    pending: RatingAspects | null;
    timer: ReturnType<typeof setTimeout> | null;
  }>({ inFlight: false, pending: null, timer: null });

  recordRef.current = record;
  saveRatingRef.current = saveRating;
  saveAspectsRef.current = saveAspects;
  updateRef.current = onUpdate;
  closeRef.current = onClose;

  const updateRecord = useCallback((updated: T) => {
    recordRef.current = updated;
    updateRef.current(updated);
  }, []);

  const flushAspectSave = useCallback(async () => {
    const pending = queue.current;
    if (pending.inFlight || pending.pending == null) return;
    if (pending.timer) clearTimeout(pending.timer);
    pending.timer = null;
    pending.inFlight = true;

    let target = pending.pending;
    pending.pending = null;
    let retries = 0;
    while (true) {
      try {
        const response = await saveAspectsRef.current(target);
        const latest = latestAspects.current;
        updateRecord({ ...response, ratingAspects: storedAspects(latest) } as T);
        const next = pending.pending;
        if (next != null) {
          if (pending.timer) clearTimeout(pending.timer);
          pending.timer = null;
          pending.pending = null;
          target = next;
          retries = 0;
          continue;
        }
        pending.inFlight = false;
        localAspectsChanged.current = false;
        setAspectSaveState('saved');
        return;
      } catch (error) {
        console.error('Failed to save rating details', error);
        const next = pending.pending;
        if (next != null) {
          if (pending.timer) clearTimeout(pending.timer);
          pending.timer = null;
          pending.pending = null;
          target = next;
          retries = 0;
          continue;
        }
        if (retries < 1) {
          retries += 1;
          continue;
        }
        pending.inFlight = false;
        setAspectSaveState('error');
        return;
      }
    }
  }, [updateRecord]);

  const enqueueAspectSave = useCallback((values: RatingAspects) => {
    const pending = queue.current;
    pending.pending = { ...values };
    if (pending.timer) clearTimeout(pending.timer);
    pending.timer = setTimeout(() => {
      pending.timer = null;
      void flushAspectSave();
    }, 250);
  }, [flushAspectSave]);

  const handleAspectChange = (key: RatingAspectKey, value: RatingAspectValue | undefined) => {
    const next = { ...latestAspects.current };
    if (value == null) delete next[key];
    else next[key] = value;
    latestAspects.current = next;
    localAspectsChanged.current = true;
    setAspectValues(next);
    setAspectSaveState('saving');
    updateRecord({ ...recordRef.current, ratingAspects: storedAspects(next) } as T);
    enqueueAspectSave(next);
  };

  const handleRatingSave = async () => {
    if (savingRating || (rating == null && !allowClearRating)) return;
    setSavingRating(true);
    setRatingError(null);
    try {
      const response = await saveRatingRef.current(rating);
      if (rating == null) {
        const pending = queue.current;
        const hadPendingSave = pending.inFlight || pending.pending != null || pending.timer != null;
        latestAspects.current = {};
        setAspectValues({});
        setDetailsOpen(false);
        localAspectsChanged.current = hadPendingSave;
        if (hadPendingSave) {
          setAspectSaveState('saving');
          enqueueAspectSave({});
        }
      }
      updateRecord({
        ...response,
        ratingAspects: rating == null ? undefined : storedAspects(latestAspects.current),
      } as T);
      setRating(response.personalRating ?? null);
      setRatingSaved(response.personalRating != null);
      setRatingSaveNotice(response.personalRating != null);
      if (ratingSaveNoticeTimer.current) clearTimeout(ratingSaveNoticeTimer.current);
      if (response.personalRating != null) {
        ratingSaveNoticeTimer.current = setTimeout(() => {
          setRatingSaveNotice(false);
          ratingSaveNoticeTimer.current = null;
        }, 1800);
      }
      setAspectSaveState(queue.current.inFlight || queue.current.pending != null ? 'saving' : 'idle');
    } catch (error) {
      console.error('Failed to save personal rating', error);
      setRatingError('Could not save your rating. Please try again.');
    } finally {
      setSavingRating(false);
    }
  };

  useEffect(() => {
    if (!isOpen) return;
    if (!localAspectsChanged.current) {
      const currentRecord = recordRef.current;
      const values = aspectMap(currentRecord.ratingAspects);
      latestAspects.current = values;
      setAspectValues(values);
    }
    const currentRecord = recordRef.current;
    setRating(currentRecord.personalRating ?? defaultRating);
    setRatingSaved(currentRecord.personalRating != null);
    setRatingSaveNotice(false);
    setDetailsOpen(false);
    setRatingError(null);
    if (ratingSaveNoticeTimer.current) {
      clearTimeout(ratingSaveNoticeTimer.current);
      ratingSaveNoticeTimer.current = null;
    }
  }, [defaultRating, entityKey, isOpen]);

  useEffect(() => () => {
    if (ratingSaveNoticeTimer.current) clearTimeout(ratingSaveNoticeTimer.current);
  }, []);

  useEffect(() => {
    if (!isOpen || historyEntryActive.current) return;
    const current = window.history.state && typeof window.history.state === 'object'
      ? window.history.state
      : {};
    window.history.replaceState(
      { ...current, ratingModalReturn: true },
      '',
      window.location.href,
    );
    window.history.pushState(
      { ...current, ratingModal: entityKey },
      '',
      window.location.href,
    );
    historyEntryActive.current = true;
  }, [entityKey, isOpen]);

  useEffect(() => {
    const onPopState = () => {
      if (!historyEntryActive.current) return;
      const shouldClose = !historyBackPending.current;
      historyEntryActive.current = false;
      historyBackPending.current = false;
      const current = window.history.state;
      if (current && typeof current === 'object' && current.ratingModalReturn) {
        const cleaned = { ...current };
        delete cleaned.ratingModalReturn;
        window.history.replaceState(cleaned, '', window.location.href);
      }
      if (shouldClose) closeRef.current();
    };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);

  const closeModal = useCallback(() => {
    if (historyEntryActive.current
      && !historyBackPending.current
      && window.history.state?.ratingModal === entityKey) {
      historyBackPending.current = true;
      closeRef.current();
      window.history.back();
      return;
    }
    historyEntryActive.current = false;
    closeRef.current();
  }, [entityKey]);

  useEffect(() => {
    if (!isOpen) return;
    const onKeyDown = (event: globalThis.KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        closeModal();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [isOpen, closeModal]);

  if (!isOpen) return null;

  return (
    <div
      className="rating-modal-backdrop"
      onClick={event => {
        event.stopPropagation();
        closeModal();
      }}
    >
      <div
        className="rating-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="my-rating-title"
        onClick={event => event.stopPropagation()}
      >
        <button type="button" className="modal-close" onClick={closeModal} aria-label="Close personal rating">✕</button>
        <h3 id="my-rating-title">{title}</h3>
        <div className="rating-editor">
          <input
            type="range"
            min={0}
            max={10}
            step={0.5}
            value={rating ?? 0}
            onChange={event => setRating(Number(event.target.value))}
            aria-label="Personal rating"
          />
          <div className="rating-scale-labels" aria-hidden="true">
            <span>0</span><span>2</span><span>4</span><span>6</span><span>8</span><span>10</span>
          </div>
          <div className="rating-value-row">
            <div className="rating-value-display">
              {rating == null ? 'Not rated' : `${rating.toFixed(1).replace(/\.0$/, '')}/10`}
            </div>
            <span className={`rating-saved-state${ratingSaveNotice ? ' visible' : ''}`} role="status">
              {ratingSaveNotice ? 'Saved' : ''}
            </span>
          </div>
        </div>
        {ratingSaved && (
          <button
            type="button"
            className="secondary-action rating-details-toggle"
            aria-expanded={detailsOpen}
            onClick={() => setDetailsOpen(value => !value)}
          >
            {detailsOpen ? 'Hide details' : 'Add details'}
          </button>
        )}
        {detailsOpen && (
          <RatingAspectsPanel
            values={aspectValues}
            onChange={handleAspectChange}
            saveState={aspectSaveState}
          />
        )}
        {ratingError && <p className="rating-error" role="alert">{ratingError}</p>}
        <div className="rating-modal-actions">
          {allowClearRating && rating == null && (
            <button type="button" className="secondary-action" onClick={() => setRating(0)}>
              Set rating to 0
            </button>
          )}
          {allowClearRating && (
            <button type="button" className="secondary-action" onClick={() => setRating(null)}>
              Clear rating
            </button>
          )}
          <button type="button" className="secondary-action" onClick={closeModal}>Close</button>
          <button
            type="button"
            className="primary-action"
            disabled={savingRating}
            onClick={() => void handleRatingSave()}
          >
            Rate!
          </button>
        </div>
      </div>
    </div>
  );
}
