import { useCallback, useEffect, useMemo, useState } from 'react';
import { describeError, listAccounts, readBalance, reconcile, type AccountSummary, type Reconciliation } from './api';
import { ownerNamesOf } from './format';
import { AccountsPage } from './pages/AccountsPage';
import { TransferPage } from './pages/TransferPage';
import { TransfersPage } from './pages/TransfersPage';

type Route = 'accounts' | 'transfer' | 'transfers';

const NAV: { id: Route; label: string }[] = [
  { id: 'accounts', label: 'Accounts' },
  { id: 'transfer', label: 'Transfer' },
  { id: 'transfers', label: 'Transfers' },
];

function routeFromHash(): Route {
  const hash = window.location.hash.replace(/^#\/?/, '');
  return NAV.some((item) => item.id === hash) ? (hash as Route) : 'accounts';
}

const CALLER_STORAGE_KEY = 'ledgerline.caller';

export default function App() {
  const [route, setRoute] = useState<Route>(routeFromHash);
  const [directory, setDirectory] = useState<AccountSummary[] | null>(null);
  const [balances, setBalances] = useState<Record<string, number | 'error'>>({});
  const [reconciliation, setReconciliation] = useState<Reconciliation | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [caller, setCaller] = useState(() => window.localStorage.getItem(CALLER_STORAGE_KEY) ?? '');

  useEffect(() => {
    function onHashChange() {
      setRoute(routeFromHash());
    }
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  const refresh = useCallback(async () => {
    try {
      setDirectory(await listAccounts());
      setLoadError(null);
    } catch (error) {
      setDirectory([]);
      setLoadError(describeError(error));
    }
    try {
      setReconciliation(await reconcile());
    } catch {
      setReconciliation(null);
    }
  }, []);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const owners = useMemo(() => ownerNamesOf(directory ?? []), [directory]);

  useEffect(() => {
    if (owners.length === 0) {
      return;
    }
    if (!owners.includes(caller)) {
      setCaller(owners[0]);
    }
  }, [owners, caller]);

  useEffect(() => {
    if (caller) {
      window.localStorage.setItem(CALLER_STORAGE_KEY, caller);
    }
  }, [caller]);

  useEffect(() => {
    if (!directory) {
      return;
    }
    let cancelled = false;
    const owned = directory.filter((account) => account.ownerName === caller);
    Promise.all(
      owned.map(async (account) => {
        try {
          const balance = await readBalance(account.id, caller);
          return [account.id, balance.balanceMinor] as const;
        } catch {
          return [account.id, 'error'] as const;
        }
      }),
    ).then((entries) => {
      if (!cancelled) {
        setBalances(Object.fromEntries(entries));
      }
    });
    return () => {
      cancelled = true;
    };
  }, [directory, caller]);

  const drifted = reconciliation ? reconciliation.drifts.length : 0;

  return (
    <div className="app">
      <header className="topbar">
        <a className="brand" href="#/accounts">
          <BrandMark />
          <span className="brand-name">ledgerline</span>
          <span className="brand-tag">console</span>
        </a>

        <div className="topbar-right">
          {reconciliation ? (
            <span className={`status-chip ${drifted === 0 ? 'ok' : 'bad'}`}>
              <span className="status-dot" />
              {drifted === 0
                ? `${reconciliation.accountsChecked} accounts balanced`
                : `${drifted} drifted`}
            </span>
          ) : null}

          <div className="caller">
            <label htmlFor="caller">Acting as</label>
            <select
              id="caller"
              value={caller}
              onChange={(event) => setCaller(event.target.value)}
              disabled={owners.length === 0}
            >
              {owners.length === 0 ? <option value="">no accounts</option> : null}
              {owners.map((owner) => (
                <option key={owner} value={owner}>
                  {owner}
                </option>
              ))}
            </select>
          </div>
        </div>
      </header>

      <div className="body">
        <nav className="rail">
          {NAV.map((item) => (
            <a
              key={item.id}
              className={`nav-item ${route === item.id ? 'active' : ''}`}
              href={`#/${item.id}`}
            >
              {item.label}
            </a>
          ))}
          <div className="rail-foot">
            <p className="rail-foot-title">API</p>
            <p className="rail-foot-value mono">{import.meta.env.VITE_API_BASE ?? 'http://localhost:8080'}</p>
            <p className="rail-foot-note">
              Reads and writes go straight to the Spring Boot service. No fixtures, no mock layer.
            </p>
          </div>
        </nav>

        <main className="main">
          {loadError ? (
            <div className="banner">
              <span>{loadError}</span>
              <button type="button" className="btn btn-sm" onClick={() => void refresh()}>
                Retry
              </button>
            </div>
          ) : null}

          {directory === null ? (
            <div className="page">
              <p className="loading">Loading the ledger…</p>
            </div>
          ) : route === 'accounts' ? (
            <AccountsPage
              caller={caller}
              directory={directory}
              balances={balances}
              reconciliation={reconciliation}
              onLedgerChanged={refresh}
            />
          ) : route === 'transfer' ? (
            <TransferPage
              caller={caller}
              directory={directory}
              balances={balances}
              onLedgerChanged={refresh}
            />
          ) : (
            <TransfersPage caller={caller} directory={directory} onLedgerChanged={refresh} />
          )}
        </main>
      </div>
    </div>
  );
}

function BrandMark() {
  return (
    <svg width="22" height="22" viewBox="0 0 22 22" aria-hidden="true" className="brand-mark">
      <rect x="0.5" y="0.5" width="21" height="21" rx="6" fill="#14181d" stroke="#2b3138" />
      <path d="M6 7.5h10M6 11h7M6 14.5h4" stroke="#6fe3a1" strokeWidth="1.4" strokeLinecap="round" />
    </svg>
  );
}
