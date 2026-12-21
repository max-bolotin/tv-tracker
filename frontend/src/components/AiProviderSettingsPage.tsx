import { useEffect, useState } from 'react';
import { ApiRequestError, api } from '../api/client';
import type { AiProviderSettingsPageData } from '../types';

interface Props {
  onBack: () => void;
}

function messageFromError(error: unknown): string {
  if (!(error instanceof ApiRequestError)) return 'Could not save provider settings.';
  try {
    const body = JSON.parse(error.body) as { detail?: string; message?: string };
    return body.detail ?? body.message ?? `Request failed (${error.status}).`;
  } catch {
    return `Request failed (${error.status}).`;
  }
}

export function AiProviderSettingsPage({ onBack }: Props) {
  const [data, setData] = useState<AiProviderSettingsPageData | null>(null);
  const [provider, setProvider] = useState('');
  const [model, setModel] = useState('');
  const [apiKey, setApiKey] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [testResult, setTestResult] = useState<{ valid: boolean; message: string } | null>(null);

  useEffect(() => {
    let active = true;
    void api.getAiProviderSettings().then(result => {
      if (!active) return;
      setData(result);
      setProvider(result.settings.provider ?? result.providers[0]?.id ?? '');
      setModel(result.settings.model ?? '');
      if (result.settings.lastTestMessage) {
        setTestResult({
          valid: result.settings.lastTestValid === true,
          message: result.settings.lastTestMessage,
        });
      }
    }).catch(() => {
      if (active) setError('Could not load AI provider settings.');
    });
    return () => { active = false; };
  }, []);

  const save = async (event: React.FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    setTestResult(null);
    try {
      const result = await api.saveAiProviderSettings({ provider, model, apiKey });
      setData(current => current ? { ...current, settings: result.settings } : current);
      setApiKey('');
      setTestResult({ valid: result.valid, message: result.message });
    } catch (cause) {
      setError(messageFromError(cause));
    } finally {
      setBusy(false);
    }
  };

  const clear = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.clearAiProviderSettings();
      setApiKey('');
      setModel('');
      setTestResult(null);
      setData(current => current
        ? { ...current, settings: {
          provider: null,
          model: null,
          apiKeyConfigured: false,
          lastTestValid: null,
          lastTestMessage: null,
          lastTestedAt: null,
        } }
        : current);
    } catch (cause) {
      setError(messageFromError(cause));
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="ai-provider-page">
      <header className="ai-provider-header">
        <button type="button" onClick={onBack}>Back to TV Tracker</button>
        <h1>Your AI provider</h1>
      </header>
      <section className="ai-provider-card">
        <p>
          Add a provider to try after the built-in providers fail. Your key is never sent back to the browser
          after saving.
        </p>
        <p className="ai-provider-warning">
          For now, the key is only Base64-encoded in the server data folder, not encrypted. Anyone with access
          to those files can decode it. Do not use this on a publicly accessible server.
        </p>

        {data ? (
          <form onSubmit={save} className="ai-provider-form">
            <label>
              Provider
              <select value={provider} onChange={event => setProvider(event.target.value)} disabled={busy}>
                {data.providers.map(option => (
                  <option key={option.id} value={option.id}>{option.label}</option>
                ))}
              </select>
            </label>
            <label>
              Model
              <input
                value={model}
                onChange={event => setModel(event.target.value)}
                placeholder="e.g. provider-model-name"
                required
                disabled={busy}
              />
            </label>
            <label>
              API key {data.settings.apiKeyConfigured && <span>(saved; leave blank to keep)</span>}
              <input
                type="password"
                value={apiKey}
                onChange={event => setApiKey(event.target.value)}
                placeholder={data.settings.apiKeyConfigured ? 'Saved key hidden' : 'Enter API key'}
                autoComplete="new-password"
                required={!data.settings.apiKeyConfigured || provider !== data.settings.provider}
                disabled={busy}
              />
            </label>
            {testResult && (
              <p className={testResult.valid ? 'ai-provider-status success' : 'ai-provider-status error'}
                 role={testResult.valid ? 'status' : 'alert'}>
                {testResult.message}
              </p>
            )}
            {error && <p className="ai-provider-status error" role="alert">{error}</p>}
            <div className="ai-provider-actions">
              <button type="submit" disabled={busy}>{busy ? 'Testing…' : 'Save and test provider'}</button>
              {data.settings.apiKeyConfigured && (
                <button type="button" onClick={() => void clear()} disabled={busy}>Remove provider</button>
              )}
            </div>
          </form>
        ) : !error ? <p>Loading provider settings…</p> : null}
      </section>
    </main>
  );
}
