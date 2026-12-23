import { Fragment, useCallback, useEffect, useState } from 'react';
import {
  describeError,
  listTransfers,
  postTransfer,
  type AccountSummary,
  type TransferAttempt,
  type TransferEntry,
} from '../api';
import { formatMinor, formatStamp, shortId } from '../format';
import { CopyButton, EmptyState, Pill } from '../ui';

/** Rows asked for per page. The API caps a page at 500. */
const PAGE_SIZE = 100;

type Props = {
  caller: string;
  directory: AccountSummary[];
  onLedgerChanged: () => Promise<void> | void;
};

export function TransfersPage({ caller, directory, onLedgerChanged }: Props) {
  const [transfers, setTransfers] = useState<TransferEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [replaying, setReplaying] = useState<string | null>(null);
  const [results, setResults] = useState<Record<string, TransferAttempt>>({});
  const [more, setMore] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);

  const load = useCallback(async () => {
    try {
      const page = await listTransfers(caller);
      setTransfers(page);
      setMore(page.length === PAGE_SIZE);
      setError(null);
    } catch (failure) {
      setTransfers([]);
      setMore(false);
      setError(describeError(failure));
    }
  }, [caller]);

  const loadMore = useCallback(async () => {
    if (!transfers || transfers.length === 0) {
      return;
    }

    const last = transfers[transfers.length - 1];
    setLoadingMore(true);
    try {
      const page = await listTransfers(caller, { before: last.createdAt, beforeId: last.id });
      setTransfers((current) => [...(current ?? []), ...page]);
      setMore(page.length === PAGE_SIZE);
      setError(null);
    } catch (failure) {
      setError(describeError(failure));
    } finally {
      setLoadingMore(false);
    }
  }, [caller, transfers]);

  useEffect(() => {
    void load();
  }, [load]);

  function ownerOf(accountId: string): string {
    return directory.find((account) => account.id === accountId)?.ownerName ?? 'unknown';
  }

  async function replay(entry: TransferEntry) {
    setReplaying(entry.id);
    try {
      const result = await postTransfer(
        {
          fromAccountId: entry.fromAccountId,
          toAccountId: entry.toAccountId,
          amountMinor: entry.amountMinor,
          currency: entry.currency,
          reference: entry.reference,
        },
        entry.idempotencyKey,
        caller,
      );
      setResults((current) => ({ ...current, [entry.id]: result }));
      if (result.ok) {
        await onLedgerChanged();
        await load();
      }
    } catch (failure) {
      setResults((current) => ({
        ...current,
        [entry.id]: {
          ok: false,
          httpStatus: 0,
          code: 'network_error',
          message: describeError(failure),
        },
      }));
    } finally {
      setReplaying(null);
    }
  }

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>Transfers</h1>
          <p className="sub">
            Transfers {caller || 'this caller'} sent, newest first. Replaying one resends the stored
            key and body, which is exactly what a client retry does.
          </p>
        </div>
        <button type="button" className="btn" onClick={() => void load()}>
          Refresh
        </button>
      </header>

      {error ? <p className="banner">{error}</p> : null}

      {transfers === null ? (
        <div className="card table-card skeleton-block" aria-busy="true" />
      ) : transfers.length === 0 ? (
        <EmptyState
          title="No transfers yet"
          body="Post one from the Transfer screen, then come back here to replay it."
        />
      ) : (
        <div className="card table-card">
          <table className="table">
            <thead>
              <tr>
                <th>Sent</th>
                <th>From → To</th>
                <th className="right">Amount</th>
                <th>Status</th>
                <th>Idempotency key</th>
                <th className="right">Replay</th>
              </tr>
            </thead>
            <tbody>
              {transfers.map((entry) => {
                const result = results[entry.id];
                return (
                  <Fragment key={entry.id}>
                    <tr>
                      <td className="mono dim nowrap">{formatStamp(entry.createdAt)}</td>
                      <td>
                        <div className="route">
                          <span>{ownerOf(entry.fromAccountId)}</span>
                          <span className="route-arrow">→</span>
                          <span>{ownerOf(entry.toAccountId)}</span>
                        </div>
                        <div className="route-ids mono">
                          {shortId(entry.fromAccountId)} → {shortId(entry.toAccountId)}
                          {entry.reference ? <span className="route-ref"> · {entry.reference}</span> : null}
                        </div>
                      </td>
                      <td className="right mono amount">
                        {formatMinor(entry.amountMinor, entry.currency)}
                      </td>
                      <td>
                        <Pill tone={entry.status === 'COMPLETED' ? 'mint' : 'slate'}>
                          {entry.status.toLowerCase()}
                        </Pill>
                      </td>
                      <td>
                        <div className="key-cell">
                          <span className="mono dim" title={entry.idempotencyKey}>
                            {entry.idempotencyKey}
                          </span>
                          <CopyButton value={entry.idempotencyKey} />
                        </div>
                      </td>
                      <td className="right">
                        <button
                          type="button"
                          className="btn btn-sm"
                          onClick={() => void replay(entry)}
                          disabled={replaying === entry.id}
                        >
                          {replaying === entry.id ? 'Sending…' : 'Replay'}
                        </button>
                      </td>
                    </tr>
                    {result ? (
                      <tr className="replay-row">
                        <td colSpan={6}>
                          {result.ok ? (
                            <span className="replay-line ok">
                              <Pill tone="amber">HTTP {result.httpStatus}</Pill>
                              replayed · same transfer{' '}
                              <span className="mono">{shortId(result.transfer.id)}</span> · no new
                              entries written
                            </span>
                          ) : (
                            <span className="replay-line bad">
                              <Pill tone="rose">HTTP {result.httpStatus}</Pill>
                              <span className="mono">{result.code}</span> · {result.message}
                            </span>
                          )}
                        </td>
                      </tr>
                    ) : null}
                  </Fragment>
                );
              })}
            </tbody>
          </table>
          {more ? (
            <div className="table-more">
              <button type="button" className="btn" onClick={() => void loadMore()} disabled={loadingMore}>
                {loadingMore ? 'Loading…' : 'Load older transfers'}
              </button>
            </div>
          ) : null}
        </div>
      )}
    </div>
  );
}
