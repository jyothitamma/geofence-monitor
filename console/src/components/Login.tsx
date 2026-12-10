import { useState, type FormEvent } from 'react';
import { api, ApiError } from '../api';
import type { Session } from '../types';

export function Login({ onLogin, notice }: { onLogin: (s: Session) => void; notice?: string }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const r = await api.login(username, password);
      if (r.user.role === 'INGEST') {
        setError('This account is for the feed only. Sign in as an operator or supervisor.');
        return;
      }
      onLogin({ token: r.accessToken, username: r.user.username, role: r.user.role });
    } catch (err) {
      setError(err instanceof ApiError && err.status === 401
        ? 'Unknown username or wrong password.'
        : 'The server cannot be reached. Try again in a moment.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="login">
      <form onSubmit={submit} aria-labelledby="login-title">
        <h1 id="login-title">Zone monitor</h1>
        {notice && <p className="notice" role="status">{notice}</p>}
        <label htmlFor="username">Username</label>
        <input id="username" autoComplete="username" value={username} onChange={(e) => setUsername(e.target.value)} required autoFocus />
        <label htmlFor="password">Password</label>
        <input id="password" type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required />
        {error && <p className="error" role="alert">{error}</p>}
        <button type="submit" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
      </form>
    </main>
  );
}
