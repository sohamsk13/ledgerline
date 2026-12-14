import { useState } from 'react';
import {
  createAccount,
  describeError,
  type AccountSummary,
  type Reconciliation,
} from '../api';
import { formatMinor, parseAmountToMinor, shortId } from '../format';
import { CopyButton, EmptyState, Field, Pill, SectionTitle } from '../ui';

type Props = {
  caller: string;
  directory: AccountSummary[];
  balances: Record<string, number | 'error'>;
  reconciliation: Reconciliation | null;
  onLedgerChanged: () => Promise<void> | void;
};

export function AccountsPage({ caller, directory, balances, reconciliation, onLedgerChanged }: Props) {
  const owned = directory.filter((account) => account.ownerName === caller);

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>Accounts</h1>
          <p className="sub">
            Balances are the cached figure on each account; the ledger entries behind them are what
            reconciliation checks. You can only read a balance on an account you own.
          </p>
        </div>
      </header>

      <section className="section">
        <SectionTitle aside={<span className="count">{owned.length}</span>}>
          {caller ? `Accounts owned by ${caller}` : 'Your accounts'}
        </SectionTitle>
        {owned.length === 0 ? (
          <EmptyState
            title="No accounts for this caller"
            body="Open one below, then switch the caller in the header to act as its owner."
          />
        ) : (
          <div className="acct-grid">
            {owned.map((account) => {
              const balance = balances[account.id];
              return (
                <article className="card acct" key={account.id}>
                  <div className="acct-top">
                    <span className="acct-owner">{account.ownerName}</span>
                    <span className="chip">{account.currency}</span>
                  </div>
                  <p className="acct-label">Balance</p>
                  <p className="acct-balance">
                    {typeof balance === 'number' ? (
                      formatMinor(balance, account.currency)
                    ) : balance === 'error' ? (
                      <span className="acct-unavailable">unreadable</span>
                    ) : (
                      <span className="acct-skeleton" />
                    )}
                  </p>
                  <div className="acct-foot">
                    <span className="mono acct-id" title={account.id}>
                      {shortId(account.id)}
                    </span>
                    <CopyButton value={account.id} label="Copy id" />
                  </div>
                </article>
              );
            })}
          </div>
        )}
      </section>

      <section className="section">
        <SectionTitle aside={<span className="count">{directory.length}</span>}>
          Account directory
        </SectionTitle>
        <div className="card table-card">
          <table className="table">
            <thead>
              <tr>
                <th>Owner</th>
                <th>Account</th>
                <th>Currency</th>
                <th className="right">Balance</th>
              </tr>
            </thead>
            <tbody>
              {directory.map((account) => {
                const balance = balances[account.id];
                const isOwned = account.ownerName === caller;
                return (
                  <tr key={account.id}>
                    <td>
                      {account.ownerName}
                      {isOwned ? <span className="you">you</span> : null}
                    </td>
                    <td className="mono dim">{account.id}</td>
                    <td>
                      <span className="chip">{account.currency}</span>
                    </td>
                    <td className="right mono">
                      {isOwned && typeof balance === 'number' ? (
                        formatMinor(balance, account.currency)
                      ) : (
                        <span className="restricted" title="GET /accounts/{id} returns 403 for a caller who does not own the account">
                          owner only
                        </span>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </section>

      <section className="section">
        <SectionTitle>Open an account</SectionTitle>
        <NewAccountForm onCreated={onLedgerChanged} />
      </section>

      <LedgerCheck reconciliation={reconciliation} />
    </div>
  );
}

function NewAccountForm({ onCreated }: { onCreated: () => Promise<void> | void }) {
  const [ownerName, setOwnerName] = useState('');
  const [currency, setCurrency] = useState('INR');
  const [opening, setOpening] = useState('0');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ tone: 'mint' | 'rose'; text: string } | null>(null);

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    const openingBalanceMinor = opening.trim() === '' ? 0 : parseAmountToMinor(opening, currency);
    if (openingBalanceMinor === null) {
      setMessage({ tone: 'rose', text: 'Opening balance must be a positive amount.' });
      return;
    }
    setBusy(true);
    setMessage(null);
    try {
      const created = await createAccount({
        ownerName: ownerName.trim(),
        currency: currency.trim().toUpperCase(),
        openingBalanceMinor,
      });
      setMessage({
        tone: 'mint',
        text: `Created ${created.ownerName}'s account ${shortId(created.id)} with ${formatMinor(created.balanceMinor, created.currency)}.`,
      });
      setOwnerName('');
      setOpening('0');
      await onCreated();
    } catch (error) {
      setMessage({ tone: 'rose', text: describeError(error) });
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="card card-pad" onSubmit={submit}>
      <div className="inline-form">
        <Field label="Owner name" htmlFor="owner">
          <input
            id="owner"
            value={ownerName}
            onChange={(event) => setOwnerName(event.target.value)}
            placeholder="Carol"
            maxLength={120}
            required
          />
        </Field>
        <Field label="Currency" htmlFor="currency">
          <input
            id="currency"
            value={currency}
            onChange={(event) => setCurrency(event.target.value.toUpperCase())}
            maxLength={3}
            className="mono"
            required
          />
        </Field>
        <Field label="Opening balance" htmlFor="opening">
          <input
            id="opening"
            value={opening}
            onChange={(event) => setOpening(event.target.value)}
            inputMode="decimal"
            className="mono"
            required
          />
        </Field>
        <button type="submit" className="btn" disabled={busy}>
          {busy ? 'Opening…' : 'Open account'}
        </button>
      </div>
      {message ? (
        <p className={`form-note ${message.tone === 'mint' ? 'ok' : 'bad'}`}>{message.text}</p>
      ) : (
        <p className="form-note">The opening balance is stored on the account so reconciliation can tell it apart from drift.</p>
      )}
    </form>
  );
}

function LedgerCheck({ reconciliation }: { reconciliation: Reconciliation | null }) {
  if (!reconciliation) {
    return (
      <div className="ledger-check">
        <Pill tone="slate">no check yet</Pill>
        <span className="ledger-check-text">Reconciliation has not answered.</span>
      </div>
    );
  }

  const drifted = reconciliation.drifts.length;
  return (
    <div className="ledger-check">
      <Pill tone={drifted === 0 ? 'mint' : 'rose'}>
        {drifted === 0 ? 'ledger balanced' : `${drifted} drifted`}
      </Pill>
      <span className="ledger-check-text">
        {reconciliation.accountsChecked} accounts rebuilt from their entries,{' '}
        {drifted === 0 ? 'every stored balance matches the ledger.' : 'with a delta reported for each drifted account.'}
      </span>
      <span className="ledger-check-time mono">{new Date(reconciliation.runAt).toLocaleTimeString('en-GB')}</span>
    </div>
  );
}
