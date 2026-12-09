import { useId, type ReactNode } from 'react';
import { FileText } from 'lucide-react';
import { Button } from '../../components/ui/Button';
import { EvidenceLinks } from './common';

export interface SummaryPoint {
  text: ReactNode;
  evidenceIds?: number[];
}

export function SummarizeButton({ open, onClick, disabled }: { open: boolean; onClick: () => void; disabled?: boolean }) {
  return <Button size="sm" variant="secondary" icon={<FileText className="h-4 w-4" aria-hidden />}
    disabled={disabled} aria-expanded={open} onClick={onClick}>{open ? 'Hide summary' : 'Summarize'}</Button>;
}

export function ModuleSummary({ title, points, onOpenEvidence, children }: {
  title: string;
  points: SummaryPoint[];
  onOpenEvidence: (id: number) => void;
  children?: ReactNode;
}) {
  const heading = useId();
  return <section aria-labelledby={heading} className="border-t border-slate-200 bg-slate-50 px-4 py-3 sm:px-5">
    <h3 id={heading} className="text-sm font-semibold text-slate-900">{title}</h3>
    <ul className="mt-2 max-w-3xl list-disc space-y-2 pl-4 text-sm leading-relaxed text-slate-800">
      {points.map((point, index) => <li key={index} className="break-words">
        {point.text}
        {point.evidenceIds && <EvidenceLinks ids={point.evidenceIds} onOpen={onOpenEvidence} />}
      </li>)}
    </ul>
    {children && <div className="mt-3 max-w-3xl">{children}</div>}
  </section>;
}
