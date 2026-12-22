import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AiProviderSettingsPage } from '../components/AiProviderSettingsPage';
import { MatchPanel } from '../components/MatchPanel';
import { ApiRequestError } from '../api/client';
import { api } from '../api/client';

describe('AI provider settings', () => {
  afterEach(() => vi.restoreAllMocks());

  it('tests and saves a provider without sending back the previously stored key', async () => {
    vi.spyOn(api, 'getAiProviderSettings').mockResolvedValue({
      providers: [{ id: 'groq', label: 'Groq' }],
      settings: {
        provider: 'groq',
        model: 'old-model',
        apiKeyConfigured: true,
        lastTestValid: true,
        lastTestMessage: 'Connection successful.',
        lastTestedAt: '2026-01-01T00:00:00Z',
      },
    });
    const save = vi.spyOn(api, 'saveAiProviderSettings').mockResolvedValue({
      settings: {
        provider: 'groq',
        model: 'new-model',
        apiKeyConfigured: true,
        lastTestValid: true,
        lastTestMessage: 'Connection successful.',
        lastTestedAt: '2026-01-02T00:00:00Z',
      },
      valid: true,
      message: 'Connection successful.',
    });

    render(<AiProviderSettingsPage onBack={vi.fn()} />);
    const model = await screen.findByDisplayValue('old-model');
    fireEvent.change(model, { target: { value: 'new-model' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save and test provider' }));

    await waitFor(() => expect(save).toHaveBeenCalledWith({
      provider: 'groq',
      model: 'new-model',
      apiKey: '',
    }));
    expect(await screen.findByText('Connection successful.')).toBeInTheDocument();
    expect(screen.getByText(/not encrypted/i)).toBeInTheDocument();
  });

  it('shows provider validation failures without hiding saved settings', async () => {
    vi.spyOn(api, 'getAiProviderSettings').mockResolvedValue({
      providers: [{ id: 'openai', label: 'OpenAI' }],
      settings: {
        provider: 'openai',
        model: 'gpt-test',
        apiKeyConfigured: true,
        lastTestValid: false,
        lastTestMessage: 'OpenAI rejected the API key.',
        lastTestedAt: '2026-01-01T00:00:00Z',
      },
    });

    render(<AiProviderSettingsPage onBack={vi.fn()} />);

    expect(await screen.findByDisplayValue('gpt-test')).toBeInTheDocument();
    expect(await screen.findByRole('alert')).toHaveTextContent('OpenAI rejected the API key.');
    expect(screen.getByPlaceholderText('Saved key hidden')).toBeInTheDocument();
  });
});

describe('heuristic provider fallback action', () => {
  afterEach(() => vi.restoreAllMocks());

  it('offers provider setup after a heuristic result', async () => {
    vi.spyOn(api, 'getMatch').mockRejectedValue(new ApiRequestError(404, ''));
    vi.spyOn(api, 'postMatch').mockResolvedValue({
      percent: 58,
      verdict: 'UNSURE',
      confidence: 'medium',
      reason: 'A heuristic estimate.',
      source: 'HEURISTIC',
      provider: null,
      cached: false,
      computedAt: '2026-01-01T00:00:00Z',
    });
    const onAddOwnProvider = vi.fn();

    render(<MatchPanel tmdbId={42} mediaType="tv" eligible onAddOwnProvider={onAddOwnProvider} />);
    fireEvent.click(screen.getByRole('button', { name: 'Will I love it?' }));

    fireEvent.click(await screen.findByRole('button', { name: 'Add your own AI provider' }));
    expect(onAddOwnProvider).toHaveBeenCalledOnce();
  });
});
