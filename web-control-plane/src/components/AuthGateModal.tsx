import {useEffect, useState, type FormEvent, type MouseEvent} from 'react';
import {
  Button,
  Dialog,
  DialogBody,
  DialogContent,
  DialogSurface,
  DialogTitle,
  Input,
  Label,
  MessageBar,
  MessageBarBody,
  Tab,
  TabList,
  tokens,
} from '@fluentui/react-components';
import {LockClosed24Regular, Mail24Regular, Person24Regular, ShieldCheckmark24Regular} from '@fluentui/react-icons';
import {ipsApi} from '../api/client';
import type {User} from '../types/ips';
import {IPS_TOKENS} from '../theme/fluentPurpleTheme';

interface AuthGateModalProps {
  open: boolean;
  blocking: boolean;
  requiresBootstrap?: boolean;
  currentUser: User | null;
  onAuthenticated: (user: User) => void;
  onLogout: () => void;
  onClose: () => void;
}

type AuthMode = 'login' | 'register';

const FULL_INPUT_STYLE = {minWidth: 0, width: '100%'} as const;
const FULL_NATIVE_INPUT_PROPS = {style: {minWidth: 0, width: '100%'}} as const;
const FULL_INPUT_ROOT_PROPS = {
  onMouseDown: (e: MouseEvent<HTMLSpanElement>) => {
    const input = e.currentTarget.querySelector('input');
    if (input && e.target !== input) {
      e.preventDefault();
      input.focus();
    }
  },
} as const;

export function AuthGateModal({
  open,
  blocking,
  requiresBootstrap = false,
  currentUser,
  onAuthenticated,
  onLogout,
  onClose,
}: AuthGateModalProps) {
  const [mode, setMode] = useState<AuthMode>(requiresBootstrap ? 'register' : 'login');
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    if (requiresBootstrap && !currentUser) {
      setMode('register');
    }
  }, [requiresBootstrap, currentUser]);

  const switchMode = (next: AuthMode) => {
    setMode(next);
    setError('');
    setPassword('');
    setConfirmPassword('');
    if (next === 'register') {
      setFullName('');
    }
  };

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setError('');

    if (mode === 'register') {
      const trimmedName = fullName.trim();
      const trimmedEmail = email.trim();
      if (!trimmedName) {
        setError('Full name is required');
        return;
      }
      if (password.length < 8) {
        setError('Password must be at least 8 characters');
        return;
      }
      if (password !== confirmPassword) {
        setError('Password confirmation does not match');
        return;
      }
      setLoading(true);
      try {
        const res = await ipsApi.register(trimmedName, trimmedEmail, password);
        setPassword('');
        setConfirmPassword('');
        onAuthenticated(res.user);
      } catch (err) {
        setError(err instanceof Error ? err.message : 'Registration failed');
      } finally {
        setLoading(false);
      }
      return;
    }

    setLoading(true);
    try {
      const res = await ipsApi.login(email.trim(), password);
      setPassword('');
      onAuthenticated(res.user);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Sign-in failed');
    } finally {
      setLoading(false);
    }
  };

  const headerContent = (
    <div className="flex items-center gap-2.5">
      <div
        className="w-9 h-9 rounded-xl flex items-center justify-center shrink-0"
        style={{backgroundColor: IPS_TOKENS.lavenderSoft, color: IPS_TOKENS.brandPrimary}}
      >
        <ShieldCheckmark24Regular />
      </div>
      <div>
        <div className="text-base font-semibold" style={{color: tokens.colorNeutralForeground1}}>
          Inertia IPS Control Plane
        </div>
        <div className="text-xs font-normal" style={{color: tokens.colorNeutralForeground3}}>
          Role-Based JWT Authentication · Go Backend
        </div>
      </div>
    </div>
  );

  const formContent = (
    <>
      {currentUser && (
        <div
          className="mb-3 p-3 rounded-xl flex items-center justify-between gap-2"
          style={{
            backgroundColor: '#F3F1FC',
            border: `1px solid ${tokens.colorBrandStroke2}`,
          }}
        >
          <div className="min-w-0">
            <div className="text-xs font-semibold truncate" style={{color: IPS_TOKENS.brandPrimary}}>
              Signed in as {currentUser.fullName}
            </div>
            <div className="text-[11px] truncate" style={{color: tokens.colorNeutralForeground3}}>
              {currentUser.email} · Role: <span className="font-semibold">{currentUser.role}</span>
            </div>
          </div>
          <Button size="small" shape="rounded" appearance="outline" onClick={onLogout}>
            Sign Out
          </Button>
        </div>
      )}

      <TabList
        size="medium"
        selectedValue={mode}
        onTabSelect={(_, d) => switchMode(d.value as AuthMode)}
        className="mb-3"
      >
        <Tab value="login">Sign In</Tab>
        <Tab value="register">Register User</Tab>
      </TabList>

      <form onSubmit={handleSubmit} className="flex flex-col gap-3">
        {mode === 'register' && (
          <div className="flex flex-col gap-1">
            <Label htmlFor="ips-fullname" size="small" style={{color: tokens.colorNeutralForeground2}}>
              Full Name
            </Label>
            <Input
              id="ips-fullname"
              appearance="filled-lighter"
              type="text"
              autoComplete="name"
              placeholder="e.g. Nadia Pratama"
              value={fullName}
              onChange={(_, d) => setFullName(d.value)}
              contentBefore={<Person24Regular />}
              root={FULL_INPUT_ROOT_PROPS}
              style={FULL_INPUT_STYLE}
              input={FULL_NATIVE_INPUT_PROPS}
              required
            />
          </div>
        )}

        <div className="flex flex-col gap-1">
          <Label htmlFor="ips-email" size="small" style={{color: tokens.colorNeutralForeground2}}>
            Email Address
          </Label>
          <Input
            id="ips-email"
            appearance="filled-lighter"
            type="email"
            autoComplete="email"
            placeholder="name@company.com"
            value={email}
            onChange={(_, d) => setEmail(d.value)}
            contentBefore={<Mail24Regular />}
            root={FULL_INPUT_ROOT_PROPS}
            style={FULL_INPUT_STYLE}
            input={FULL_NATIVE_INPUT_PROPS}
            required
          />
        </div>

        <div className="flex flex-col gap-1">
          <Label htmlFor="ips-pass" size="small" style={{color: tokens.colorNeutralForeground2}}>
            {mode === 'register' ? 'Password (min. 8 characters)' : 'Password'}
          </Label>
          <Input
            id="ips-pass"
            appearance="filled-lighter"
            type="password"
            autoComplete={mode === 'register' ? 'new-password' : 'current-password'}
            placeholder="Enter password"
            value={password}
            onChange={(_, d) => setPassword(d.value)}
            contentBefore={<LockClosed24Regular />}
            root={FULL_INPUT_ROOT_PROPS}
            style={FULL_INPUT_STYLE}
            input={FULL_NATIVE_INPUT_PROPS}
            required
          />
        </div>

        {mode === 'register' && (
          <div className="flex flex-col gap-1">
            <Label htmlFor="ips-confirm-pass" size="small" style={{color: tokens.colorNeutralForeground2}}>
              Confirm Password
            </Label>
            <Input
              id="ips-confirm-pass"
              appearance="filled-lighter"
              type="password"
              autoComplete="new-password"
              placeholder="Confirm password"
              value={confirmPassword}
              onChange={(_, d) => setConfirmPassword(d.value)}
              contentBefore={<LockClosed24Regular />}
              root={FULL_INPUT_ROOT_PROPS}
              style={FULL_INPUT_STYLE}
              input={FULL_NATIVE_INPUT_PROPS}
              required
            />
          </div>
        )}

        {error && (
          <MessageBar intent="error" shape="rounded">
            <MessageBarBody>{error}</MessageBarBody>
          </MessageBar>
        )}

        {mode === 'register' && (
          <MessageBar intent="info" shape="rounded">
            <MessageBarBody>
              {requiresBootstrap ? (
                <>
                  Initial workspace setup: the first registered account receives{' '}
                  <span className="font-semibold">admin</span> privileges.
                </>
              ) : (
                <>
                  New accounts receive <span className="font-semibold">field_user</span> permissions for
                  mobile telemetry &amp; indoor navigation.
                </>
              )}
            </MessageBarBody>
          </MessageBar>
        )}

        <div className="flex justify-end gap-2 mt-2">
          {!blocking && (
            <Button appearance="outline" shape="rounded" onClick={onClose} type="button">
              Cancel
            </Button>
          )}
          <Button appearance="primary" shape="rounded" type="submit" disabled={loading}>
            {loading
              ? mode === 'register'
                ? 'Creating Account...'
                : 'Authenticating...'
              : mode === 'register'
                ? 'Register & Sign In'
                : 'Authenticate & Connect'}
          </Button>
        </div>
      </form>
    </>
  );

  if (blocking) {
    if (!open) return null;
    return (
      <div
        role="region"
        aria-label="Inertia IPS Authentication"
        className="fixed inset-0 z-50 flex items-center justify-center p-4"
        style={{
          backgroundColor: 'rgba(24, 22, 48, 0.36)',
          backdropFilter: 'blur(6px)',
        }}
      >
        <div
          className="w-full p-6"
          style={{
            maxWidth: 460,
            borderRadius: '16px',
            backgroundColor: 'rgba(255, 255, 255, 0.96)',
            backdropFilter: 'blur(24px) saturate(160%)',
            border: `1px solid ${tokens.colorNeutralStroke2}`,
            boxShadow: tokens.shadow16,
          }}
        >
          <div className="mb-3">{headerContent}</div>
          {formContent}
        </div>
      </div>
    );
  }

  return (
    <Dialog open={open} modalType="modal" inertTrapFocus onOpenChange={(_, d) => !d.open && onClose()}>
      <DialogSurface
        style={{
          maxWidth: 460,
          borderRadius: '16px',
          backgroundColor: 'rgba(255, 255, 255, 0.96)',
          backdropFilter: 'blur(24px) saturate(160%)',
          border: `1px solid ${tokens.colorNeutralStroke2}`,
          boxShadow: tokens.shadow16,
        }}
      >
        <DialogBody>
          <DialogTitle>{headerContent}</DialogTitle>
          <DialogContent>{formContent}</DialogContent>
        </DialogBody>
      </DialogSurface>
    </Dialog>
  );
}
