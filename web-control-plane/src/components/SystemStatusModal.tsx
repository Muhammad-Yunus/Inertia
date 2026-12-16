import {useEffect, useState} from 'react';
import {
  Badge,
  Button,
  Dialog,
  DialogBody,
  DialogContent,
  DialogSurface,
  DialogTitle,
  Divider,
  MessageBar,
  MessageBarBody,
  Spinner,
  tokens,
} from '@fluentui/react-components';
import {ArrowSync24Regular, Dismiss24Regular, Server24Regular} from '@fluentui/react-icons';
import {ipsApi} from '../api/client';
import {IPS_TOKENS} from '../theme/fluentPurpleTheme';
import type {SystemStatus, User} from '../types/ips';

interface SystemStatusModalProps {
  open: boolean;
  user?: User | null;
  onClose: () => void;
}

interface HealthSummary {
  status: string;
  dbDialect: string;
  rustfsBucket: string;
  activeWsClients: number;
  telemetryUplinks: number;
}

export function SystemStatusModal({open, user, onClose}: SystemStatusModalProps) {
  const [status, setStatus] = useState<SystemStatus | null>(null);
  const [health, setHealth] = useState<HealthSummary | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  const isPrivileged = Boolean(user && (user.role === 'admin' || user.role === 'operator'));

  const load = async () => {
    setLoading(true);
    setError('');
    try {
      if (isPrivileged) {
        const res = await ipsApi.getSystemStatus();
        setStatus(res);
        setHealth(null);
      } else {
        const h = await ipsApi.getHealth();
        setHealth(h);
        setStatus(null);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to fetch system diagnostics');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (open) load();
  }, [open, isPrivileged]);

  return (
    <Dialog open={open} inertTrapFocus onOpenChange={(_, d) => !d.open && onClose()}>
      <DialogSurface
        style={{
          maxWidth: 520,
          borderRadius: '16px',
          backgroundColor: 'rgba(255, 255, 255, 0.96)',
          backdropFilter: 'blur(24px) saturate(160%)',
          border: `1px solid ${tokens.colorNeutralStroke2}`,
          boxShadow: tokens.shadow16,
        }}
      >
        <DialogBody>
          <DialogTitle
            action={<Button appearance="subtle" icon={<Dismiss24Regular />} onClick={onClose} aria-label="Close diagnostics" />}
          >
            <div className="flex items-center gap-2.5">
              <div
                className="w-8 h-8 rounded-xl flex items-center justify-center"
                style={{backgroundColor: IPS_TOKENS.lavenderSoft, color: IPS_TOKENS.brandPrimary}}
              >
                <Server24Regular />
              </div>
              <div>
                <div className="text-sm font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                  Infrastructure &amp; Telemetry Diagnostics
                </div>
                <div className="text-[11px] font-normal" style={{color: tokens.colorNeutralForeground3}}>
                  Live Go Backend, Database, RustFS S3 &amp; Google Maps Status
                </div>
              </div>
            </div>
          </DialogTitle>
          <DialogContent>
            {loading && !status && !health ? (
              <div className="py-8 flex justify-center">
                <Spinner size="medium" />
              </div>
            ) : error ? (
              <MessageBar intent="error" shape="rounded">
                <MessageBarBody>{error}</MessageBarBody>
              </MessageBar>
            ) : health ? (
              <div className="flex flex-col gap-3 mt-2 text-xs">
                <MessageBar intent="info" shape="rounded">
                  <MessageBarBody>
                    Signed in as <strong>{user?.role || 'guest'}</strong>. Full DB host and S3 endpoint metrics require Operator or Admin privileges.
                  </MessageBarBody>
                </MessageBar>
                <div
                  className="rounded-xl p-3.5 grid grid-cols-2 gap-y-2 items-center"
                  style={{
                    backgroundColor: tokens.colorNeutralBackground2,
                    border: `1px solid ${tokens.colorNeutralStroke2}`,
                  }}
                >
                  <span style={{color: tokens.colorNeutralForeground3}}>Backend Health:</span>
                  <div className="text-right">
                    <Badge appearance="tint" color="success" shape="rounded">{health.status.toUpperCase()}</Badge>
                  </div>
                  <span style={{color: tokens.colorNeutralForeground3}}>Database Engine:</span>
                  <span className="text-right font-semibold">{health.dbDialect.toUpperCase()}</span>
                  <span style={{color: tokens.colorNeutralForeground3}}>RustFS Bucket:</span>
                  <span className="text-right font-semibold">{health.rustfsBucket}</span>
                  <span style={{color: tokens.colorNeutralForeground3}}>Active Telemetry Streams:</span>
                  <span className="text-right font-semibold tabular-nums">{health.activeWsClients} WS / {health.telemetryUplinks} uplinks</span>
                </div>
              </div>
            ) : status ? (
              <div className="flex flex-col gap-3 mt-2 text-xs">
                <div
                  className="rounded-xl p-3.5 grid grid-cols-2 gap-y-2 items-center"
                  style={{
                    backgroundColor: tokens.colorNeutralBackground2,
                    border: `1px solid ${tokens.colorNeutralStroke2}`,
                  }}
                >
                  <span style={{color: tokens.colorNeutralForeground3}}>Database Dialect:</span>
                  <div className="text-right">
                    <Badge appearance="tint" color="brand" shape="rounded">
                      {status.dbDialect.toUpperCase()}
                    </Badge>
                  </div>
                  <span style={{color: tokens.colorNeutralForeground3}}>Database Target:</span>
                  <span className="text-right font-mono text-[11px] truncate">{status.dbHost}</span>
                  <span style={{color: tokens.colorNeutralForeground3}}>RustFS Bucket / Region:</span>
                  <span className="text-right font-semibold">{status.rustfsBucket} ({status.rustfsRegion})</span>
                  <span style={{color: tokens.colorNeutralForeground3}}>RustFS S3 Connection:</span>
                  <div className="text-right">
                    <Badge appearance="tint" color={status.rustfsS3Active ? 'success' : 'subtle'} shape="rounded">
                      {status.rustfsS3Active ? `Connected (${status.rustfsEndpoint})` : 'Local Confined Store'}
                    </Badge>
                  </div>
                  <span style={{color: tokens.colorNeutralForeground3}}>GMAPS_API_KEY:</span>
                  <div className="text-right">
                    <Badge appearance="tint" color={status.gmapsConfigured ? 'success' : 'subtle'} shape="rounded">
                      {status.gmapsConfigured ? 'Configured' : 'Graticule Mode'}
                    </Badge>
                  </div>
                </div>

                <Divider />

                <div className="grid grid-cols-3 gap-2.5">
                  <div
                    className="rounded-xl p-3"
                    style={{
                      backgroundColor: tokens.colorNeutralBackground1,
                      border: `1px solid ${tokens.colorNeutralStroke2}`,
                      boxShadow: tokens.shadow2,
                    }}
                  >
                    <div className="text-[11px]" style={{color: tokens.colorNeutralForeground3}}>HTTP Requests</div>
                    <div className="text-base font-bold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                      {status.metrics.httpRequests}
                    </div>
                    <div className="text-[10px] tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                      Avg {status.metrics.avgLatencyMs} ms
                    </div>
                  </div>
                  <div
                    className="rounded-xl p-3"
                    style={{
                      backgroundColor: tokens.colorNeutralBackground1,
                      border: `1px solid ${tokens.colorNeutralStroke2}`,
                      boxShadow: tokens.shadow2,
                    }}
                  >
                    <div className="text-[11px]" style={{color: tokens.colorNeutralForeground3}}>Telemetry Uplinks</div>
                    <div className="text-base font-bold tabular-nums" style={{color: IPS_TOKENS.brandPrimary}}>
                      {status.metrics.telemetryUplinks}
                    </div>
                    <div className="text-[10px] tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                      {status.metrics.activeWsClients} WS clients
                    </div>
                  </div>
                  <div
                    className="rounded-xl p-3"
                    style={{
                      backgroundColor: tokens.colorNeutralBackground1,
                      border: `1px solid ${tokens.colorNeutralStroke2}`,
                      boxShadow: tokens.shadow2,
                    }}
                  >
                    <div className="text-[11px]" style={{color: tokens.colorNeutralForeground3}}>Security / Uptime</div>
                    <div className="text-base font-bold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                      {status.metrics.uptimeSec}s
                    </div>
                    <div className="text-[10px] tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                      {status.metrics.authFailures} auth denials
                    </div>
                  </div>
                </div>

                <div className="flex justify-end">
                  <Button size="small" shape="rounded" appearance="outline" icon={<ArrowSync24Regular />} onClick={load} disabled={loading}>
                    Refresh Live Metrics
                  </Button>
                </div>
              </div>
            ) : null}
          </DialogContent>
        </DialogBody>
      </DialogSurface>
    </Dialog>
  );
}
