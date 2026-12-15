import {useState} from 'react';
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
  currentUser: User | null;
  onAuthenticated: (user: User) => void;
  onLogout: () => void;
  onClose: () => void;
}

type AuthMode = 'login' | 'register';

const DEMO_ACCOUNTS = [
  {label: 'Admin', email: 'admin@ips.local', pass: 'Admin123!'},
  {label: 'Operator', email: 'operator@ips.local', pass: 'Operator123!'},
  {label: 'Field User', email: 'yunus@ips.local', pass: 'User123!'},
];

const FULL_INPUT_STYLE = {minWidth: 0, width: '100%'} as const;
const FULL_NATIVE_INPUT_PROPS = {style: {minWidth: 0, width: '100%'}} as const;

export function AuthGateModal({open, blocking, currentUser, onAuthenticated, onLogout, onClose}: AuthGateModalProps) {
  const [mode, setMode] = useState<AuthMode>('login');
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('admin@ips.local');
  const [password, setPassword] = useState('Admin123!');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  const switchMode = (next: AuthMode) => {
    setMode(next);
    setError('');
    if (next === 'register') {
      setFullName('');
      setEmail('');
      setPassword('');
      setConfirmPassword('');
    } else {
      setEmail('admin@ips.local');
      setPassword('Admin123!');
      setConfirmPassword('');
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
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
      onAuthenticated(res.user);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Sign-in failed');
    } finally {
      setLoading(false);
    }
  };

  return (
    <Dialog open={open} modalType={blocking ? 'alert' : 'modal'} onOpenChange={(_, d) => !d.open && !blocking && onClose()}>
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
          <DialogTitle>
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
          </DialogTitle>

          <DialogContent>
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
                    placeholder="e.g. Nadia Pratama"
                    value={fullName}
                    onChange={(_, d) => setFullName(d.value)}
                    contentBefore={<Person24Regular />}
                    style={FULL_INPUT_STYLE}
                    input={FULL_NATIVE_INPUT_PROPS}
                    required
                  />
                </div>
              )}

              <div className="flex flex-col gap-1">
                <Label htmlFor="ips-email" size="small" style={{color: tokens.colorNeutralForeground2}}>
                  {mode === 'register' ? 'Email Address' : 'Operator / Mobile Account Email'}
                </Label>
                <Input
                  id="ips-email"
                  appearance="filled-lighter"
                  type="email"
                  placeholder="name@company.com"
                  value={email}
                  onChange={(_, d) => setEmail(d.value)}
                  contentBefore={<Mail24Regular />}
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
                  value={password}
                  onChange={(_, d) => setPassword(d.value)}
                  contentBefore={<LockClosed24Regular />}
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
                    value={confirmPassword}
                    onChange={(_, d) => setConfirmPassword(d.value)}
                    contentBefore={<LockClosed24Regular />}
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

              {mode === 'login' ? (
                <div className="pt-1">
                  <div className="text-[11px] font-medium mb-1.5" style={{color: tokens.colorNeutralForeground3}}>
                    Pre-Seeded Accounts:
                  </div>
                  <div className="grid grid-cols-3 gap-1.5">
                    {DEMO_ACCOUNTS.map((acc) => (
                      <button
                        key={acc.email}
                        type="button"
                        onClick={() => {
                          setEmail(acc.email);
                          setPassword(acc.pass);
                        }}
                        className="text-left p-2 rounded-xl border border-[#ECE9FA] bg-[#F8F7FD] hover:border-[#6B2D9E] hover:bg-[#ECE9FA] transition-colors cursor-pointer"
                      >
                        <div className="text-[11px] font-semibold text-[#6B2D9E]">{acc.label}</div>
                        <div className="text-[10px] text-[#616161] truncate">{acc.email}</div>
                      </button>
                    ))}
                  </div>
                </div>
              ) : (
                <MessageBar intent="info" shape="rounded">
                  <MessageBarBody>
                    New accounts receive <span className="font-semibold">field_user</span> permissions for mobile telemetry &amp; indoor navigation.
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
          </DialogContent>
        </DialogBody>
      </DialogSurface>
    </Dialog>
  );
}
