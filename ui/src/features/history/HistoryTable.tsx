import { useId, type ReactElement } from 'react';
import type { OwnerCareer } from '@/shared/api/types';
import { COLUMN_HEADER_CLASS } from '@/shared/components/columnHeader';
import ListCard, { CARD_LIST_CLASS, CARD_ROW_CLASS } from '@/shared/components/ListCard';
import MoneyCell from '@/shared/components/MoneyCell';
import PositionCell from '@/shared/components/PositionCell';
import { formatDollarsAndCents, formatWholeDollars } from '@/shared/util/money';

/** An owner's row in the all-time table, or a team's in one season, whose `career` is null. */
export interface HistoryRow extends Pick<OwnerCareer, 'subtotal' | 'sideBets' | 'totalCash'> {
  readonly name: string;
  readonly career: Pick<OwnerCareer, 'seasonsPlayed' | 'titles'> | null;
}

interface HistoryTableProps {
  readonly title: string;
  readonly caption?: string;
  readonly rows: readonly HistoryRow[];
}

const HEADING_CLASS =
  'flex flex-wrap justify-between gap-x-3 px-3 py-2.5 rounded bg-header-band text-on-fill ' +
  'font-display text-sm uppercase tracking-wider';
const CELL_CLASS = `px-3 py-2 ${CARD_ROW_CLASS.plain.cell}`;
const FIGURE_CLASS = `${CELL_CLASS} text-right tabular-nums whitespace-nowrap`;

const counted = (count: number, noun: string): string => `${count} ${noun}${count === 1 ? '' : 's'}`;

// Every figure is whitespace-nowrap: a browser may wrap after a minus sign, which leaves a loss reading as a gain.
function CardDetail({ row }: { readonly row: HistoryRow }): ReactElement {
  return (
    <>
      {row.career ? (
        <div>
          {counted(row.career.seasonsPlayed, 'season')} · {counted(row.career.titles, 'title')}
        </div>
      ) : null}
      <span className="whitespace-nowrap">Weekly {formatDollarsAndCents(row.subtotal)} ·</span>{' '}
      <span className="whitespace-nowrap">Bets {formatDollarsAndCents(row.sideBets)}</span>
    </>
  );
}

function TableRow({ row, position }: { readonly row: HistoryRow; readonly position: number }): ReactElement {
  return (
    <tr className={CARD_ROW_CLASS.plain.row}>
      <PositionCell position={position} />
      <td className={`${CELL_CLASS} font-display font-bold text-lg uppercase text-ink`}>{row.name}</td>
      {row.career ? <td className={FIGURE_CLASS}>{row.career.seasonsPlayed}</td> : null}
      {row.career ? <td className={FIGURE_CLASS}>{row.career.titles}</td> : null}
      <td className={FIGURE_CLASS}>{formatDollarsAndCents(row.subtotal)}</td>
      <td className={FIGURE_CLASS}>{formatDollarsAndCents(row.sideBets)}</td>
      <MoneyCell display={formatWholeDollars(row.totalCash)} />
    </tr>
  );
}

export default function HistoryTable({ title, caption, rows }: HistoryTableProps): ReactElement {
  const titleId = useId();
  const isAllTime = rows.some((row) => row.career);
  const figureHeadings = [...(isAllTime ? ['Seasons', 'Titles'] : []), 'Weekly +/−', 'Late Row Bets', 'Total Cash'];
  return (
    <section aria-labelledby={titleId} className="space-y-1">
      <div className={HEADING_CLASS}>
        <h3 id={titleId} className="font-semibold">
          {title}
        </h3>
        {caption ? <p>{caption}</p> : null}
      </div>
      <ol aria-labelledby={titleId} className={`sm:hidden ${CARD_LIST_CLASS}`}>
        {rows.map((row, index) => (
          <ListCard
            key={row.name}
            position={index + 1}
            name={row.name}
            nameCase="team"
            detail={<CardDetail row={row} />}
            total={<MoneyCell display={formatWholeDollars(row.totalCash)} shape="card-end" />}
          />
        ))}
      </ol>
      <div className="hidden sm:block overflow-x-auto">
        <table className="min-w-full text-sm border-separate border-spacing-y-1">
          <thead className={COLUMN_HEADER_CLASS}>
            <tr>
              <th className="px-3 py-2 w-14">#</th>
              <th className="px-3 py-2 text-left">{isAllTime ? 'Owner' : 'Team'}</th>
              {figureHeadings.map((heading) => (
                <th key={heading} className="px-3 py-2 w-36 text-right">
                  {heading}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((row, index) => (
              <TableRow key={row.name} row={row} position={index + 1} />
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
