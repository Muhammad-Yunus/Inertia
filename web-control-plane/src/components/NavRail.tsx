import {
  ArrowExportLtr24Regular,
  CompassNorthwest24Filled,
  CubeMultiple24Filled,
  CubeMultiple24Regular,
  Map24Filled,
  Map24Regular,
  Phone24Regular,
  Settings24Regular,
  Wifi124Filled,
  Wifi124Regular,
} from '@fluentui/react-icons';
import {Avatar, Button, Tooltip, tokens} from '@fluentui/react-components';
import type {User} from '../types/ips';
import {FLUENT_SURFACES, IPS_TOKENS} from '../theme/fluentPurpleTheme';

export type NavTab = 'map-studio' | 'live-fleet' | 'anchors' | 'bundle';

interface NavRailProps {
  activeTab: NavTab;
  onSelectTab: (tab: NavTab) => void;
  user: User | null;
  onOpenAuth: () => void;
  onOpenMobilePreview: () => void;
  onOpenSystemStatus: () => void;
}

const NAV_ITEMS: {id: NavTab; label: string}[] = [
  {id: 'map-studio', label: 'Map Studio'},
  {id: 'live-fleet', label: 'Live Fleet'},
  {id: 'anchors', label: 'Anchors & Wi-Fi'},
  {id: 'bundle', label: 'Bundle Export'},
];

export function NavRail({activeTab, onSelectTab, user, onOpenAuth, onOpenMobilePreview, onOpenSystemStatus}: NavRailProps) {
  const renderIcon = (id: NavTab, active: boolean) => {
    const color = active ? IPS_TOKENS.brandPrimary : tokens.colorNeutralForeground2;
    switch (id) {
      case 'map-studio':
        return active ? <Map24Filled primaryFill={color} /> : <Map24Regular primaryFill={color} />;
      case 'live-fleet':
        return active ? <CubeMultiple24Filled primaryFill={color} /> : <CubeMultiple24Regular primaryFill={color} />;
      case 'anchors':
        return active ? <Wifi124Filled primaryFill={color} /> : <Wifi124Regular primaryFill={color} />;
      case 'bundle':
        return <ArrowExportLtr24Regular primaryFill={color} />;
    }
  };

  return (
    <aside
      className="flex flex-col items-center justify-between shrink-0 select-none py-3.5"
      style={{
        width: 64,
        ...FLUENT_SURFACES.micaRail,
      }}
      aria-label="Primary Control Plane Navigation"
    >
      <div className="flex flex-col items-center w-full gap-2.5">
        <Tooltip content="Inertia IPS" relationship="label" positioning="after">
          <button
            type="button"
            className="flex items-center justify-center w-11 h-11 rounded-xl mb-1 cursor-pointer transition-all hover:bg-[#ECE9FA] focus-visible:outline-2 focus-visible:outline-[#6B2D9E]"
            style={{
              backgroundColor: '#FFFFFF',
              boxShadow: '0 2px 6px rgba(20, 18, 48, 0.06)',
              border: '1px solid rgba(24, 22, 48, 0.06)',
            }}
            onClick={() => onSelectTab('map-studio')}
            aria-label="Inertia IPS Home"
          >
            <CompassNorthwest24Filled primaryFill={IPS_TOKENS.brandPrimary} style={{width: 24, height: 24}} />
          </button>
        </Tooltip>

        <nav className="flex flex-col items-center w-full gap-1.5 px-1.5">
          {NAV_ITEMS.map((item) => {
            const active = activeTab === item.id;
            return (
              <Tooltip key={item.id} content={item.label} relationship="label" positioning="after">
                <button
                  type="button"
                  onClick={() => onSelectTab(item.id)}
                  className="relative flex items-center justify-center w-11 h-11 rounded-xl transition-all cursor-pointer group focus-visible:outline-2 focus-visible:outline-[#6B2D9E]"
                  style={{
                    backgroundColor: active ? '#FFFFFF' : 'transparent',
                    boxShadow: active ? '0 2px 8px rgba(20, 18, 48, 0.06)' : 'none',
                  }}
                  aria-label={item.label}
                  aria-current={active ? 'page' : undefined}
                >
                  {active && (
                    <span
                      className="absolute left-0.5 top-2.5 bottom-2.5 w-[3px] rounded-full"
                      style={{backgroundColor: IPS_TOKENS.brandPrimary}}
                    />
                  )}
                  <span
                    className="flex items-center justify-center w-9 h-9 rounded-lg transition-colors group-hover:bg-[#ECE9FA]/70"
                    style={{backgroundColor: active ? IPS_TOKENS.lavenderSoft : undefined}}
                  >
                    {renderIcon(item.id, active)}
                  </span>
                </button>
              </Tooltip>
            );
          })}
        </nav>
      </div>

      <div className="flex flex-col items-center gap-2 w-full px-1.5">
        <Tooltip content={user ? `${user.fullName} (${user.role}) — Switch or register account` : 'Sign In / Register'} relationship="label" positioning="after">
          <button
            type="button"
            onClick={onOpenAuth}
            className="flex items-center justify-center w-11 h-11 rounded-xl cursor-pointer hover:bg-white/80 transition-colors focus-visible:outline-2 focus-visible:outline-[#6B2D9E]"
            aria-label={user ? `Account: ${user.fullName}` : 'Sign In or Register'}
          >
            <Avatar
              name={user?.fullName || 'Guest User'}
              color="grape"
              size={32}
              badge={user ? {status: 'available'} : undefined}
            />
          </button>
        </Tooltip>

        <Tooltip content="Android Mobile Companion Simulator (AR & Sensor Fusion)" relationship="label" positioning="after">
          <Button
            appearance="subtle"
            size="medium"
            icon={<Phone24Regular />}
            onClick={onOpenMobilePreview}
            aria-label="Open Android Mobile Simulator"
          />
        </Tooltip>

        <Tooltip content="Infrastructure, DB & Telemetry Diagnostics" relationship="label" positioning="after">
          <Button
            appearance="subtle"
            size="medium"
            icon={<Settings24Regular />}
            onClick={onOpenSystemStatus}
            aria-label="System Diagnostics"
          />
        </Tooltip>
      </div>
    </aside>
  );
}
