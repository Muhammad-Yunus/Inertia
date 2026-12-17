import {useEffect, useState} from 'react';
import {
  Button,
  MessageBar,
  MessageBarActions,
  MessageBarBody,
  tokens,
} from '@fluentui/react-components';
import {
  ArrowDownload24Regular,
  CloudArrowUp24Regular,
  Dismiss24Regular,
  Document24Regular,
} from '@fluentui/react-icons';
import {ipsApi} from '../api/client';
import {FLUENT_SURFACES, IPS_TOKENS} from '../theme/fluentPurpleTheme';
import type {BuildingBundle, BundleSnapshot} from '../types/ips';

interface BundleExportPageProps {
  bundle: BuildingBundle;
  canEdit?: boolean;
  onRefreshBundle: () => Promise<void>;
}

export function BundleExportPage({bundle, canEdit = true, onRefreshBundle}: BundleExportPageProps) {
  const [snapshots, setSnapshots] = useState<BundleSnapshot[]>([]);
  const [busy, setBusy] = useState(false);
  const [statusMsg, setStatusMsg] = useState<{intent: 'success' | 'error'; text: string} | null>(null);

  const loadSnapshots = async (buildingId = bundle.building.id, isCancelled?: () => boolean) => {
    try {
      const list = await ipsApi.listSnapshots(buildingId);
      if (!isCancelled?.()) {
        setSnapshots(list);
      }
    } catch {
      // ignore
    }
  };

  useEffect(() => {
    let cancelled = false;
    loadSnapshots(bundle.building.id, () => cancelled);
    return () => {
      cancelled = true;
    };
  }, [bundle.building.id]);

  const handlePublish = async () => {
    if (!canEdit) return;
    setBusy(true);
    setStatusMsg(null);
    try {
      const res = await ipsApi.publishBundle(bundle.building.id);
      setStatusMsg({
        intent: 'success',
        text: `Published Bundle v${res.snapshot.version} to RustFS (${res.snapshot.storageKey})`,
      });
      await loadSnapshots();
      await onRefreshBundle();
    } catch (err) {
      setStatusMsg({
        intent: 'error',
        text: err instanceof Error ? err.message : 'Publish failed',
      });
    } finally {
      setBusy(false);
    }
  };

  const handleDownloadJson = () => {
    const blob = new Blob([JSON.stringify(bundle, null, 2)], {type: 'application/json'});
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'building_bundle.json';
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="flex flex-col flex-1 min-w-0 h-full overflow-hidden">
      <header
        className="flex items-center justify-between px-4 py-3 gap-3 shrink-0"
        style={FLUENT_SURFACES.acrylicHeader}
      >
        <div className="min-w-0">
          <h1 className="text-[15px] font-semibold truncate" style={{color: tokens.colorNeutralForeground1}}>
            Offline Bundle Export &amp; RustFS S3 Snapshots
          </h1>
          <p className="text-[12px] truncate" style={{color: tokens.colorNeutralForeground3}}>
            Package floors, Helmert matrices, wall polygons, A* nav graphs, and QR/Wi-Fi anchors into building_bundle.json
          </p>
        </div>
        <div className="flex items-center gap-2 shrink-0">
          <Button appearance="outline" shape="rounded" icon={<ArrowDownload24Regular />} onClick={handleDownloadJson}>
            Download JSON
          </Button>
          <Button
            appearance="primary"
            shape="rounded"
            icon={<CloudArrowUp24Regular />}
            onClick={handlePublish}
            disabled={busy || !canEdit}
            title={!canEdit ? 'Publishing snapshots requires Operator or Admin role' : undefined}
          >
            Publish Snapshot to RustFS
          </Button>
        </div>
      </header>

      {!canEdit && (
        <div className="px-4 pt-3">
          <MessageBar intent="info" shape="rounded">
            <MessageBarBody>
              Read-only access: your account role cannot publish new RustFS snapshots, but you can inspect and download bundles.
            </MessageBarBody>
          </MessageBar>
        </div>
      )}

      {statusMsg && (
        <div className="px-4 pt-3">
          <MessageBar intent={statusMsg.intent} shape="rounded">
            <MessageBarBody>{statusMsg.text}</MessageBarBody>
            <MessageBarActions
              containerAction={
                <Button
                  appearance="transparent"
                  size="small"
                  icon={<Dismiss24Regular />}
                  aria-label="Dismiss status"
                  onClick={() => setStatusMsg(null)}
                />
              }
            />
          </MessageBar>
        </div>
      )}

      <div className="grid grid-cols-12 gap-3.5 p-3.5 flex-1 min-h-0 overflow-hidden">
        <div className="col-span-5 flex flex-col gap-3.5 min-h-0">
          <div className="grid grid-cols-2 gap-3 text-[12px]">
            <div className="p-3.5" style={FLUENT_SURFACES.elevatedCard}>
              <div style={{color: tokens.colorNeutralForeground3}}>Bundle Version</div>
              <div className="text-[20px] font-bold tabular-nums mt-0.5" style={{color: IPS_TOKENS.brandPrimary}}>
                v{bundle.bundleVersion}
              </div>
            </div>
            <div className="p-3.5" style={FLUENT_SURFACES.elevatedCard}>
              <div style={{color: tokens.colorNeutralForeground3}}>Floors Packaged</div>
              <div className="text-[20px] font-bold tabular-nums mt-0.5" style={{color: tokens.colorNeutralForeground1}}>
                {bundle.floors.length} Levels
              </div>
            </div>
            <div className="p-3.5" style={FLUENT_SURFACES.elevatedCard}>
              <div style={{color: tokens.colorNeutralForeground3}}>Nav Graph</div>
              <div className="text-[15px] font-semibold tabular-nums mt-1" style={{color: tokens.colorNeutralForeground1}}>
                {bundle.nodes.length} nodes / {bundle.edges.length} edges
              </div>
            </div>
            <div className="p-3.5" style={FLUENT_SURFACES.elevatedCard}>
              <div style={{color: tokens.colorNeutralForeground3}}>Walls &amp; Anchors</div>
              <div className="text-[15px] font-semibold tabular-nums mt-1" style={{color: tokens.colorNeutralForeground1}}>
                {bundle.walls.length} walls / {bundle.anchors.length} anchors
              </div>
            </div>
          </div>

          <div className="flex flex-col flex-1 min-h-0 overflow-hidden" style={FLUENT_SURFACES.elevatedCard}>
            <div
              className="px-4 py-3 text-[13px] font-semibold tabular-nums"
              style={{borderBottom: `1px solid ${tokens.colorNeutralStroke2}`, color: tokens.colorNeutralForeground1}}
            >
              Published Bundle Snapshots ({snapshots.length})
            </div>
            <div className="flex-1 overflow-y-auto divide-y divide-[#F0EFF8]">
              {snapshots.length === 0 ? (
                <div className="p-4 text-[12px]" style={{color: tokens.colorNeutralForeground3}}>
                  No published snapshots yet. Click “Publish Snapshot to RustFS” to archive a versioned bundle.
                </div>
              ) : (
                snapshots.map((s) => (
                  <div key={s.id} className="px-4 py-3 flex items-center justify-between text-[12px]">
                    <div className="flex items-center gap-2.5">
                      <Document24Regular primaryFill={IPS_TOKENS.brandPrimary} />
                      <div>
                        <div className="font-semibold" style={{color: tokens.colorNeutralForeground1}}>Bundle v{s.version}</div>
                        <div className="text-[11px] font-mono truncate max-w-[260px]" style={{color: tokens.colorNeutralForeground3}}>
                          {s.storageKey}
                        </div>
                      </div>
                    </div>
                    <div className="text-right text-[11px] tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                      <div>{s.nodeCount}N / {s.edgeCount}E</div>
                      <div>{new Date(s.createdAt).toLocaleTimeString()}</div>
                    </div>
                  </div>
                ))
              )}
            </div>
          </div>
        </div>

        <div className="col-span-7 flex flex-col min-h-0 overflow-hidden" style={FLUENT_SURFACES.elevatedCard}>
          <div
            className="px-4 py-3 flex items-center justify-between"
            style={{borderBottom: `1px solid ${tokens.colorNeutralStroke2}`}}
          >
            <span className="text-[13px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
              Offline Android Bundle Preview (building_bundle.json)
            </span>
            <span className="text-[11px] font-mono" style={{color: tokens.colorNeutralForeground3}}>
              Spatial Graph Ready
            </span>
          </div>
          <pre
            className="flex-1 overflow-auto p-4 text-[11px] leading-[16px] font-mono"
            style={{backgroundColor: tokens.colorNeutralBackground2, color: tokens.colorNeutralForeground1}}
          >
            {JSON.stringify(bundle, null, 2)}
          </pre>
        </div>
      </div>
    </div>
  );
}
