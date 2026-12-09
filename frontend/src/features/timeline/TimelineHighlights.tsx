import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { ArrowUpRight, ChevronLeft, ChevronRight } from 'lucide-react';
import { Card, CardHeader } from '../../components/ui/Card';
import { IconButton } from '../../components/ui/Button';
import { humanize, TIMESTAMP_LABELS } from '../../lib/format';
import type { TimelineHighlight } from '../../types/api';

const reasons: Record<TimelineHighlight['reason'], string> = {
  FIRST_RECORD: 'First dated record',
  LAST_RECORD: 'Most recent record',
  CORROBORATED: 'Cross-device match',
  TIMESTAMP_WARNING: 'Timestamp warning',
  MEDIA: 'Media exhibit',
  LOCATION: 'Location observation',
  COMMUNICATION: 'Communication',
  RECORDED_EVENT: 'Recorded activity'
};

const zones = { IST: 'Asia/Kolkata', UTC: 'UTC' };
type TimeZone = keyof typeof zones;

function dateLabel(timestamp: Date, zone: TimeZone) {
  return timestamp.toLocaleDateString('en-GB', {
    day: '2-digit', month: 'short', year: 'numeric', timeZone: zones[zone]
  });
}

export function TimelineHighlights({ highlights, onOpen }: {
  highlights: TimelineHighlight[];
  onOpen: (evidenceId: number) => void;
}) {
  const [zone, setZone] = useState<TimeZone>('IST');
  const [edges, setEdges] = useState({ start: true, end: true });
  const viewport = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const element = viewport.current;
    if (!element) return;
    const measure = () => {
      const start = element.scrollLeft < 2;
      const end = element.scrollLeft + element.clientWidth >= element.scrollWidth - 2;
      setEdges((current) => current.start === start && current.end === end ? current : { start, end });
    };
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure);
    observer?.observe(element);
    element.addEventListener('scroll', measure, { passive: true });
    measure();
    return () => {
      observer?.disconnect();
      element.removeEventListener('scroll', measure);
    };
  }, [highlights.length]);

  function step(direction: -1 | 1) {
    const element = viewport.current;
    if (!element) return;
    const first = element.querySelector('li');
    const second = first?.nextElementSibling;
    const stepWidth = first && second
      ? second.getBoundingClientRect().left - first.getBoundingClientRect().left : element.clientWidth;
    element.scrollBy({ left: direction * stepWidth });
  }

  function handleKeys(event: KeyboardEvent<HTMLDivElement>) {
    if (event.target !== event.currentTarget) return;
    if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
      event.preventDefault();
      step(event.key === 'ArrowLeft' ? -1 : 1);
    }
    if (event.key === 'Home' || event.key === 'End') {
      event.preventDefault();
      event.currentTarget.scrollTo({ left: event.key === 'Home' ? 0 : event.currentTarget.scrollWidth });
    }
  }

  if (highlights.length === 0) return null;

  return (
    <Card>
      <CardHeader title="Key events" description="Earlier → later. Select an event to open its evidence."
        actions={<>
          <label className="flex items-center gap-2 text-xs font-medium text-slate-700">
            Time zone
            <select className="input h-8 w-[4.8rem] py-0 text-xs" value={zone}
              onChange={(event) => setZone(event.target.value as TimeZone)}>
              <option value="IST">IST</option><option value="UTC">UTC</option>
            </select>
          </label>
          <IconButton label="Earlier highlights" disabled={edges.start} onClick={() => step(-1)}
            className="border border-slate-200"><ChevronLeft className="h-4 w-4" aria-hidden /></IconButton>
          <IconButton label="Later highlights" disabled={edges.end} onClick={() => step(1)}
            className="border border-slate-200"><ChevronRight className="h-4 w-4" aria-hidden /></IconButton>
        </>} />
      <div ref={viewport} className="timeline-highlight-scroll" role="region"
        aria-label="Horizontal evidence timeline" tabIndex={0} onKeyDown={handleKeys}>
        <ol className="timeline-highlight-track">
          {highlights.map(({ event, reason }) => {
            if (!event.eventTime) return null;
            const time = new Date(event.eventTime);
            const dateOnly = event.timestampStatus === 'DATE_ONLY';
            const warning = event.flags.some((flag) => flag.severity === 'WARNING');
            return (
              <li key={event.evidenceId} className="timeline-highlight" data-warning={warning}>
                <time dateTime={dateOnly ? event.eventTime.slice(0, 10) : event.eventTime}
                  className="timeline-highlight-time tabular-nums">
                  <span className="text-xs font-medium text-slate-600">{dateLabel(time, dateOnly ? 'UTC' : zone)}</span>
                  <strong className="text-sm text-slate-950">{dateOnly ? 'Time not recorded' : `${time.toLocaleTimeString('en-GB', {
                    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23', timeZone: zones[zone]
                  })} ${zone}`}</strong>
                </time>
                <span className="timeline-highlight-dot" aria-hidden />
                <button type="button" onClick={() => onOpen(event.evidenceId)}
                  className="timeline-highlight-event w-full text-left">
                  <span className="flex items-start justify-between gap-2 text-xs font-medium text-slate-600">
                    {reasons[reason]}<ArrowUpRight className="h-4 w-4 shrink-0" aria-hidden />
                  </span>
                  <span className="mt-1.5 block break-words text-sm font-semibold text-slate-950">
                    {event.title || humanize(event.artifactType || event.category)}
                  </span>
                  {(event.summary || event.location) && <span className="mt-1 block break-words text-xs leading-relaxed text-slate-700">
                    {event.summary || event.location}
                  </span>}
                  <span className="mt-2 block break-words text-xs text-slate-600">
                    {[event.deviceName, `#${event.evidenceId}`].filter(Boolean).join(' · ')}
                  </span>
                  {(warning || event.timestampStatus !== 'EXACT') && <span className="mt-1 block text-xs font-medium text-amber-800">
                    {warning ? 'Check timestamp' : TIMESTAMP_LABELS[event.timestampStatus]}
                  </span>}
                </button>
              </li>
            );
          })}
        </ol>
      </div>
    </Card>
  );
}
