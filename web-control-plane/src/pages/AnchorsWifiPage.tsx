import {useEffect, useMemo, useState, type FormEvent, type MouseEvent} from 'react';
import {
  Badge,
  Button,
  Dropdown,
  Input,
  Label,
  MessageBar,
  MessageBarActions,
  MessageBarBody,
  Option,
  Tab,
  TabList,
  Table,
  TableBody,
  TableCell,
  TableHeader,
  TableHeaderCell,
  TableRow,
  tokens,
} from '@fluentui/react-components';
import {Add24Regular, Delete24Regular, Dismiss24Regular, Edit24Regular, QrCode24Regular, Search24Regular, Wifi124Regular} from '@fluentui/react-icons';
import {ipsApi} from '../api/client';
import {FLUENT_SURFACES} from '../theme/fluentPurpleTheme';
import type {Anchor, BuildingBundle} from '../types/ips';

interface AnchorsWifiPageProps {
  bundle: BuildingBundle;
  canEdit?: boolean;
  onRefreshBundle: () => Promise<void>;
}

const COMPACT_INPUT_STYLE = {minWidth: 0, width: '100%'} as const;
const COMPACT_NATIVE_INPUT_PROPS = {style: {minWidth: 0, width: '100%'}} as const;
const COMPACT_INPUT_ROOT_PROPS = {
  onMouseDown: (e: MouseEvent<HTMLSpanElement>) => {
    const input = e.currentTarget.querySelector('input');
    if (input && e.target !== input) {
      e.preventDefault();
      input.focus();
    }
  },
} as const;

const BSSID_PATTERN = /^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$/;

export function AnchorsWifiPage({bundle, canEdit = true, onRefreshBundle}: AnchorsWifiPageProps) {
  const [floorFilter, setFloorFilter] = useState<string>('ALL');
  const [typeFilter, setTypeFilter] = useState<'ALL' | 'qr' | 'wifi'>('ALL');
  const [search, setSearch] = useState('');
  const [editingAnchorId, setEditingAnchorId] = useState<string | null>(null);
  const [newFloorId, setNewFloorId] = useState<string>(bundle.floors[bundle.floors.length - 1]?.id || bundle.floors[0]?.id || '');
  const [newType, setNewType] = useState<'qr' | 'wifi'>('qr');
  const [newCode, setNewCode] = useState('');
  const [newLabel, setNewLabel] = useState('');
  const [newBssid, setNewBssid] = useState('');
  const [newTxPower, setNewTxPower] = useState('-42');
  const [newX, setNewX] = useState('0.0');
  const [newY, setNewY] = useState('0.0');
  const [newHeading, setNewHeading] = useState('0');
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{intent: 'success' | 'error'; text: string} | null>(null);

  // Reset edit/filter state cleanly when active building or floor list changes
  useEffect(() => {
    setEditingAnchorId(null);
    setFloorFilter('ALL');
    setNewFloorId(bundle.floors[bundle.floors.length - 1]?.id || bundle.floors[0]?.id || '');
    setNotice(null);
  }, [bundle.building.id]);

  useEffect(() => {
    if (!bundle.floors.some((f) => f.id === newFloorId)) {
      setNewFloorId(bundle.floors[bundle.floors.length - 1]?.id || bundle.floors[0]?.id || '');
    }
    if (floorFilter !== 'ALL' && !bundle.floors.some((f) => f.levelCode === floorFilter)) {
      setFloorFilter('ALL');
    }
  }, [bundle.floors, newFloorId, floorFilter]);

  const floorById = useMemo(() => new Map(bundle.floors.map((f) => [f.id, f])), [bundle.floors]);

  const filteredAnchors = useMemo(() => {
    const q = search.trim().toLowerCase();
    return bundle.anchors.filter((a) => {
      const fl = floorById.get(a.floorId);
      if (floorFilter !== 'ALL' && fl?.levelCode !== floorFilter) return false;
      if (typeFilter !== 'ALL' && a.anchorType !== typeFilter) return false;
      if (q && !`${a.code} ${a.label} ${a.bssid}`.toLowerCase().includes(q)) return false;
      return true;
    });
  }, [bundle.anchors, floorById, floorFilter, typeFilter, search]);

  const qrCount = bundle.anchors.filter((a) => a.anchorType === 'qr').length;
  const wifiCount = bundle.anchors.filter((a) => a.anchorType === 'wifi').length;

  const startEdit = (a: Anchor) => {
    setEditingAnchorId(a.id);
    setNewFloorId(a.floorId);
    setNewType(a.anchorType);
    setNewCode(a.code);
    setNewLabel(a.label);
    setNewBssid(a.bssid || '');
    setNewTxPower(String(a.txPowerDbm || -42));
    setNewX(a.xM.toFixed(2));
    setNewY(a.yM.toFixed(2));
    setNewHeading(a.headingDeg.toFixed(1));
    setNotice(null);
  };

  const cancelEdit = () => {
    setEditingAnchorId(null);
    setNewCode('');
    setNewLabel('');
    setNewBssid('');
    setNewTxPower('-42');
    setNewX('0.0');
    setNewY('0.0');
    setNewHeading('0');
  };

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    const xM = Number.parseFloat(newX);
    const yM = Number.parseFloat(newY);
    const headingDeg = Number.parseFloat(newHeading);
    const txPowerDbm = Number.parseInt(newTxPower, 10);
    if (!Number.isFinite(xM) || !Number.isFinite(yM) || !Number.isFinite(headingDeg)) {
      setNotice({intent: 'error', text: 'Coordinates (X, Y) and Heading must be valid numbers.'});
      return;
    }
    if (newType === 'wifi') {
      if (!BSSID_PATTERN.test(newBssid.trim())) {
        setNotice({intent: 'error', text: 'Valid AP BSSID MAC address (XX:XX:XX:XX:XX:XX) is required.'});
        return;
      }
      if (!Number.isFinite(txPowerDbm) || txPowerDbm > 0 || txPowerDbm < -100) {
        setNotice({intent: 'error', text: 'Wi-Fi Tx Power at 1m must be between -100 and 0 dBm.'});
        return;
      }
    }

    setBusy(true);
    try {
      if (editingAnchorId) {
        if (!newCode.trim() || !newLabel.trim()) {
          setNotice({intent: 'error', text: 'Anchor code and label are required when updating.'});
          setBusy(false);
          return;
        }
        await ipsApi.updateAnchor(editingAnchorId, {
          code: newCode.trim(),
          label: newLabel.trim(),
          anchorType: newType,
          bssid: newType === 'wifi' ? newBssid.trim().toUpperCase() : '',
          txPowerDbm: newType === 'wifi' ? txPowerDbm : 0,
          xM,
          yM,
          headingDeg,
        });
        setNotice({intent: 'success', text: `Updated anchor ${newCode.trim()}.`});
        cancelEdit();
      } else {
        await ipsApi.createAnchor(newFloorId, {
          code: newCode.trim() || undefined,
          label: newLabel.trim() || (newType === 'qr' ? 'QR Corridor Anchor' : 'Wi-Fi AP Beacon'),
          anchorType: newType,
          bssid: newType === 'wifi' ? newBssid.trim().toUpperCase() : '',
          txPowerDbm: newType === 'wifi' ? txPowerDbm : 0,
          xM,
          yM,
          headingDeg,
        });
        setNewCode('');
        setNewLabel('');
        if (newType === 'wifi') setNewBssid('');
        setNotice({intent: 'success', text: 'Anchor provisioned and saved.'});
      }
      await onRefreshBundle();
    } catch (err) {
      setNotice({intent: 'error', text: err instanceof Error ? err.message : 'Failed to save anchor'});
    } finally {
      setBusy(false);
    }
  };

  const handleDelete = async (anchor: Anchor) => {
    setBusy(true);
    try {
      await ipsApi.deleteAnchor(anchor.id);
      if (editingAnchorId === anchor.id) cancelEdit();
      setNotice({intent: 'success', text: `Removed anchor ${anchor.code}`});
      await onRefreshBundle();
    } catch (err) {
      setNotice({intent: 'error', text: err instanceof Error ? err.message : 'Delete failed'});
    } finally {
      setBusy(false);
    }
  };

  const selectedFloorObj = floorById.get(newFloorId) || bundle.floors[0];

  return (
    <div className="flex flex-col flex-1 min-w-0 h-full overflow-hidden">
      <header
        className="flex items-center justify-between px-4 py-3 gap-3 shrink-0"
        style={FLUENT_SURFACES.acrylicHeader}
      >
        <div className="min-w-0">
          <h1 className="text-[15px] font-semibold truncate" style={{color: tokens.colorNeutralForeground1}}>
            Anchors &amp; Wi-Fi BSSID Fingerprints — {bundle.building.name}
          </h1>
          <p className="text-[12px] truncate" style={{color: tokens.colorNeutralForeground3}}>
            Zero-drift QR fiducial pose reset stations · 802.11 RSSI Wi-Fi access point coordinates
          </p>
        </div>
        <div className="flex items-center gap-3 shrink-0">
          <TabList
            size="small"
            selectedValue={floorFilter}
            onTabSelect={(_, d) => setFloorFilter(String(d.value))}
          >
            <Tab value="ALL">All Floors</Tab>
            {bundle.floors.map((fl) => (
              <Tab key={fl.id} value={fl.levelCode}>
                {fl.levelCode}
              </Tab>
            ))}
          </TabList>

          <TabList
            size="small"
            selectedValue={typeFilter}
            onTabSelect={(_, d) => setTypeFilter(d.value as 'ALL' | 'qr' | 'wifi')}
          >
            <Tab value="ALL">All Types</Tab>
            <Tab value="qr">{`QR (${qrCount})`}</Tab>
            <Tab value="wifi">{`Wi-Fi (${wifiCount})`}</Tab>
          </TabList>
        </div>
      </header>

      {!canEdit && (
        <div className="px-4 pt-3">
          <MessageBar intent="info" shape="rounded">
            <MessageBarBody>
              Read-only access: your role cannot provision or modify anchors. Switch to an Operator or Admin account to edit.
            </MessageBarBody>
          </MessageBar>
        </div>
      )}

      {notice && (
        <div className="px-4 pt-3">
          <MessageBar intent={notice.intent} shape="rounded">
            <MessageBarBody>{notice.text}</MessageBarBody>
            <MessageBarActions
              containerAction={
                <Button
                  appearance="transparent"
                  size="small"
                  icon={<Dismiss24Regular />}
                  aria-label="Dismiss message"
                  onClick={() => setNotice(null)}
                />
              }
            />
          </MessageBar>
        </div>
      )}

      <div className="grid grid-cols-12 gap-3.5 p-3.5 flex-1 min-h-0 overflow-hidden">
        <div className="col-span-8 flex flex-col min-h-0 overflow-hidden" style={FLUENT_SURFACES.elevatedCard}>
          <div
            className="flex items-center justify-between px-4 py-3"
            style={{borderBottom: `1px solid ${tokens.colorNeutralStroke2}`}}
          >
            <span className="text-[13px] font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
              Registered Spatial Anchors ({filteredAnchors.length})
            </span>
            <Input
              size="small"
              appearance="filled-lighter"
              contentBefore={<Search24Regular style={{width: 15, height: 15}} />}
              placeholder="Search code, label, or BSSID..."
              value={search}
              onChange={(_, d) => setSearch(d.value)}
              root={COMPACT_INPUT_ROOT_PROPS}
              style={{width: 240}}
            />
          </div>
          <div className="flex-1 overflow-y-auto">
            <Table size="small" aria-label="Registered Spatial Anchors">
              <TableHeader style={{position: 'sticky', top: 0, backgroundColor: tokens.colorNeutralBackground2, zIndex: 1}}>
                <TableRow>
                  <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Code</TableHeaderCell>
                  <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Type</TableHeaderCell>
                  <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Floor</TableHeaderCell>
                  <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Label / Placement</TableHeaderCell>
                  <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Coordinates (m)</TableHeaderCell>
                  <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>BSSID / Heading</TableHeaderCell>
                  <TableHeaderCell style={{fontWeight: 600, fontSize: 11, textAlign: 'right'}}>Action</TableHeaderCell>
                </TableRow>
              </TableHeader>
              <TableBody>
                {filteredAnchors.map((a) => {
                  const fl = floorById.get(a.floorId);
                  return (
                    <TableRow key={a.id}>
                      <TableCell className="font-semibold text-xs">{a.code}</TableCell>
                      <TableCell>
                        {a.anchorType === 'qr' ? (
                          <Badge appearance="tint" color="warning" shape="rounded" icon={<QrCode24Regular style={{width: 12, height: 12}} />}>
                            QR
                          </Badge>
                        ) : (
                          <Badge appearance="tint" color="brand" shape="rounded" icon={<Wifi124Regular style={{width: 12, height: 12}} />}>
                            Wi-Fi
                          </Badge>
                        )}
                      </TableCell>
                      <TableCell className="text-xs font-semibold" style={{color: tokens.colorNeutralForeground3}}>
                        {fl?.levelCode ?? '—'}
                      </TableCell>
                      <TableCell className="text-xs">{a.label}</TableCell>
                      <TableCell className="text-xs font-mono tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                        {a.xM.toFixed(2)}, {a.yM.toFixed(2)}
                      </TableCell>
                      <TableCell className="text-[11px] font-mono tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                        {a.anchorType === 'wifi' ? `${a.bssid} (${a.txPowerDbm} dBm)` : `${a.headingDeg.toFixed(0)}° yaw`}
                      </TableCell>
                      <TableCell style={{textAlign: 'right', whiteSpace: 'nowrap'}}>
                        <Button
                          size="small"
                          appearance="subtle"
                          icon={<Edit24Regular />}
                          disabled={busy || !canEdit}
                          onClick={() => startEdit(a)}
                          aria-label={`Edit ${a.code}`}
                        />
                        <Button
                          size="small"
                          appearance="subtle"
                          icon={<Delete24Regular />}
                          disabled={busy || !canEdit}
                          onClick={() => handleDelete(a)}
                          aria-label={`Delete ${a.code}`}
                        />
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          </div>
        </div>

        <div className="col-span-4 p-4 flex flex-col gap-3 overflow-y-auto" style={FLUENT_SURFACES.elevatedCard}>
          <div>
            <h2 className="text-[14px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
              {editingAnchorId ? `Edit Anchor (${newCode})` : 'Provision Anchor / BSSID'}
            </h2>
            <p className="text-[11px] mt-0.5" style={{color: tokens.colorNeutralForeground3}}>
              Immediately available to Particle Filter re-localization &amp; mobile bundle export
            </p>
          </div>

          <form onSubmit={handleSubmit} className="flex flex-col gap-3">
            <div className="flex flex-col gap-1">
              <Label size="small" style={{color: tokens.colorNeutralForeground2}}>Floor</Label>
              <Dropdown
                appearance="filled-lighter"
                disabled={Boolean(editingAnchorId)}
                value={selectedFloorObj ? `${selectedFloorObj.levelCode} — ${selectedFloorObj.name}` : '2F'}
                selectedOptions={[newFloorId]}
                onOptionSelect={(_, d) => d.optionValue && setNewFloorId(d.optionValue)}
                style={{width: '100%'}}
              >
                {bundle.floors.map((f) => (
                  <Option key={f.id} value={f.id} text={`${f.levelCode} — ${f.name}`}>
                    {`${f.levelCode} — ${f.name}`}
                  </Option>
                ))}
              </Dropdown>
            </div>

            <div className="flex flex-col gap-1">
              <Label size="small" style={{color: tokens.colorNeutralForeground2}}>Anchor Type</Label>
              <div className="grid grid-cols-2 gap-2">
                <Button
                  type="button"
                  shape="rounded"
                  appearance={newType === 'qr' ? 'primary' : 'outline'}
                  icon={<QrCode24Regular />}
                  onClick={() => setNewType('qr')}
                >
                  QR Marker
                </Button>
                <Button
                  type="button"
                  shape="rounded"
                  appearance={newType === 'wifi' ? 'primary' : 'outline'}
                  icon={<Wifi124Regular />}
                  onClick={() => setNewType('wifi')}
                >
                  Wi-Fi AP
                </Button>
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2">
              <div className="flex flex-col gap-1 min-w-0">
                <Label size="small" style={{color: tokens.colorNeutralForeground2}}>Code (optional)</Label>
                <Input
                  size="small"
                  appearance="filled-lighter"
                  placeholder="QR-2F-09"
                  value={newCode}
                  onChange={(_, d) => setNewCode(d.value)}
                  root={COMPACT_INPUT_ROOT_PROPS}
                  style={COMPACT_INPUT_STYLE}
                  input={COMPACT_NATIVE_INPUT_PROPS}
                />
              </div>
              <div className="flex flex-col gap-1 min-w-0">
                <Label size="small" style={{color: tokens.colorNeutralForeground2}}>Heading (°)</Label>
                <Input
                  size="small"
                  appearance="filled-lighter"
                  value={newHeading}
                  onChange={(_, d) => setNewHeading(d.value)}
                  root={COMPACT_INPUT_ROOT_PROPS}
                  style={COMPACT_INPUT_STYLE}
                  input={COMPACT_NATIVE_INPUT_PROPS}
                />
              </div>
            </div>

            <div className="flex flex-col gap-1">
              <Label size="small" style={{color: tokens.colorNeutralForeground2}}>Label</Label>
              <Input
                size="small"
                appearance="filled-lighter"
                placeholder={newType === 'qr' ? 'North Wing Elevator Lobby QR' : 'Inertia-HQ-2F-AP04'}
                value={newLabel}
                onChange={(_, d) => setNewLabel(d.value)}
                root={COMPACT_INPUT_ROOT_PROPS}
                style={COMPACT_INPUT_STYLE}
                input={COMPACT_NATIVE_INPUT_PROPS}
              />
            </div>

            {newType === 'wifi' && (
              <div className="grid grid-cols-3 gap-2">
                <div className="col-span-2 flex flex-col gap-1 min-w-0">
                  <Label size="small" style={{color: tokens.colorNeutralForeground2}}>AP BSSID (MAC)</Label>
                  <Input
                    size="small"
                    appearance="filled-lighter"
                    placeholder="AA:BB:CC:DD:EE:FF"
                    value={newBssid}
                    onChange={(_, d) => setNewBssid(d.value)}
                    root={COMPACT_INPUT_ROOT_PROPS}
                    style={COMPACT_INPUT_STYLE}
                    input={COMPACT_NATIVE_INPUT_PROPS}
                  />
                </div>
                <div className="flex flex-col gap-1 min-w-0">
                  <Label size="small" style={{color: tokens.colorNeutralForeground2}}>Tx (dBm)</Label>
                  <Input
                    size="small"
                    appearance="filled-lighter"
                    placeholder="-42"
                    value={newTxPower}
                    onChange={(_, d) => setNewTxPower(d.value)}
                    root={COMPACT_INPUT_ROOT_PROPS}
                    style={COMPACT_INPUT_STYLE}
                    input={COMPACT_NATIVE_INPUT_PROPS}
                  />
                </div>
              </div>
            )}

            <div className="grid grid-cols-2 gap-2">
              <div className="flex flex-col gap-1 min-w-0">
                <Label size="small" style={{color: tokens.colorNeutralForeground2}}>X (meters)</Label>
                <Input
                  size="small"
                  appearance="filled-lighter"
                  value={newX}
                  onChange={(_, d) => setNewX(d.value)}
                  root={COMPACT_INPUT_ROOT_PROPS}
                  style={COMPACT_INPUT_STYLE}
                  input={COMPACT_NATIVE_INPUT_PROPS}
                />
              </div>
              <div className="flex flex-col gap-1 min-w-0">
                <Label size="small" style={{color: tokens.colorNeutralForeground2}}>Y (meters)</Label>
                <Input
                  size="small"
                  appearance="filled-lighter"
                  value={newY}
                  onChange={(_, d) => setNewY(d.value)}
                  root={COMPACT_INPUT_ROOT_PROPS}
                  style={COMPACT_INPUT_STYLE}
                  input={COMPACT_NATIVE_INPUT_PROPS}
                />
              </div>
            </div>

            <div className="flex items-center gap-2">
              {editingAnchorId && (
                <Button type="button" appearance="outline" shape="rounded" onClick={cancelEdit} disabled={busy}>
                  Cancel Edit
                </Button>
              )}
              <Button
                type="submit"
                appearance="primary"
                shape="rounded"
                className="flex-1"
                icon={editingAnchorId ? <Edit24Regular /> : <Add24Regular />}
                disabled={busy || !canEdit || !newFloorId}
              >
                {editingAnchorId ? 'Save Changes' : 'Register Anchor'}
              </Button>
            </div>
          </form>
        </div>
      </div>
    </div>
  );
}
