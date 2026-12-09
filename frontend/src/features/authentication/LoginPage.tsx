import { useEffect, useState, type FormEvent } from 'react';
import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import { Eye, EyeOff, FileCheck2, GitBranch, ShieldCheck } from 'lucide-react';
import { useAuth } from '../../contexts/AuthContext';
import { friendlyError } from '../../services/errors';
import { SESSION_NOTICE_KEY } from '../../services/api';
import { Logo } from '../../components/common/Logo';
import { Button } from '../../components/ui/Button';
import { Field, Input } from '../../components/ui/Input';
import { Alert } from '../../components/ui/Feedback';

export function LoginPage() {
  const { login, isAuthenticated } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [errors, setErrors] = useState<{ username?: string; password?: string }>({});
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [submitting, setSubmitting] = useState(false);

  useEffect(() => {
    try {
      const stored = window.sessionStorage.getItem(SESSION_NOTICE_KEY);
      if (stored) {
        setNotice(stored);
        window.sessionStorage.removeItem(SESSION_NOTICE_KEY);
      }
    } catch {
      // ignore
    }
  }, []);

  const redirectTo = (location.state as { from?: string } | null)?.from ?? '/dashboard';
  if (isAuthenticated) return <Navigate to={redirectTo} replace />;

  async function submit(event: FormEvent) {
    event.preventDefault();
    const nextErrors: typeof errors = {};
    if (!username.trim()) nextErrors.username = 'Enter your username or email.';
    if (!password) nextErrors.password = 'Enter your password.';
    setErrors(nextErrors);
    if (Object.keys(nextErrors).length) return;
    setSubmitting(true);
    setError('');
    try {
      await login(username.trim(), password);
      navigate(redirectTo, { replace: true });
    } catch (err) {
      setError(friendlyError(err, 'Sign-in failed. Please try again.'));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <main className="login-layout mx-auto grid min-h-dvh max-w-[1440px] items-center gap-5 px-4 py-5 sm:px-8 lg:grid-cols-[1.2fr_1fr] lg:gap-10 lg:p-8">
      <aside className="login-intro flex flex-col px-5 py-6 sm:px-8 lg:min-h-[min(720px,calc(100dvh-4rem))] lg:p-10 xl:p-12">
        <Logo />
        <div className="mt-7 max-w-md lg:my-auto lg:py-16">
          <h2 className="text-balance text-xl font-semibold leading-tight tracking-tight text-slate-950 lg:text-4xl">
            Digital evidence workspace
          </h2>
          <p className="mt-2 max-w-sm text-sm leading-relaxed text-slate-600 lg:mt-4 lg:text-base">
            Manage evidence, trace its chain of custody, and connect records across devices.
          </p>
          <ul className="mt-8 hidden space-y-2 text-sm font-medium text-slate-800 lg:block">
            <li className="login-capability"><ShieldCheck aria-hidden />Verify original evidence files</li>
            <li className="login-capability"><GitBranch aria-hidden />Compare devices and cases</li>
            <li className="login-capability"><FileCheck2 aria-hidden />Turn findings into reviewable reports</li>
          </ul>
        </div>
        <p className="hidden text-xs text-slate-600 lg:block">For authorized investigation staff. Sign-in activity is audited.</p>
      </aside>

      <section aria-labelledby="sign-in-heading" className="flex justify-center">
        <div className="surface-card login-form w-full max-w-lg px-5 py-7 sm:p-9 lg:p-10">
          <h1 id="sign-in-heading" className="text-3xl font-semibold tracking-tight text-slate-950">Sign in</h1>
          <p className="mt-2 text-sm leading-relaxed text-slate-600">Use your Forensight account to open your workspace.</p>

          <form onSubmit={submit} noValidate className="mt-8 space-y-5">
            {notice && <Alert tone="info">{notice}</Alert>}
            {error && <Alert tone="danger">{error}</Alert>}
            <Field label="Username or email" error={errors.username}>
              {(props) => (
                <Input {...props} name="username" autoComplete="username" autoCapitalize="none" spellCheck={false}
                  value={username} onChange={(event) => setUsername(event.target.value)} className="h-11" />
              )}
            </Field>
            <Field label="Password" error={errors.password}>
              {(props) => (
                <div className="relative">
                  <Input {...props} name="password" type={showPassword ? 'text' : 'password'} autoComplete="current-password"
                    value={password} onChange={(event) => setPassword(event.target.value)} className="h-11 pr-12" />
                  <button type="button" onClick={() => setShowPassword((value) => !value)}
                    aria-label={showPassword ? 'Hide password' : 'Show password'}
                    className="absolute inset-y-1 right-1 inline-flex w-10 items-center justify-center rounded text-slate-600 hover:bg-slate-100 hover:text-slate-900">
                    {showPassword ? <EyeOff className="h-4 w-4" aria-hidden /> : <Eye className="h-4 w-4" aria-hidden />}
                  </button>
                </div>
              )}
            </Field>
            <Button type="submit" className="!h-11 w-full" loading={submitting}>Sign in</Button>
          </form>

          <p className="mt-6 border-t border-slate-200 pt-4 text-sm leading-relaxed text-slate-600">
            <span className="font-medium text-slate-900">Need access?</span> Contact your Forensight administrator.
          </p>
          <p className="mt-4 text-xs text-slate-600 lg:hidden">For authorized investigation staff. Sign-in activity is audited.</p>
        </div>
      </section>
    </main>
  );
}
