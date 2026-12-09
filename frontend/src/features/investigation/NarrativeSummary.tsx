import { EvidenceLinks } from './common';
import type { InvestigationNarrative } from '../../types/api';

export function NarrativeSummary({ narrative, onOpenEvidence }: {
  narrative: InvestigationNarrative | undefined;
  onOpenEvidence: (id: number) => void;
}) {
  if (narrative?.status === 'LIMITED') {
    return <p role="status" className="text-xs text-slate-600">Gemini reached its usage limit. Local analysis is shown.</p>;
  }
  if (narrative?.status !== 'GEMINI' || narrative.points.length === 0) return null;
  return (
    <section aria-label="Gemini summary" className="rounded-lg border border-slate-200 bg-slate-50 px-4 py-3">
      <h3 className="text-sm font-semibold text-slate-900">Gemini summary</h3>
      <p className="mt-1 text-xs text-slate-600">AI interpretation of structured evidence facts. Verify it against the cited records.</p>
      <ul className="mt-2 divide-y divide-slate-200">
        {narrative.points.map((point, index) => <li key={index} className="py-2">
          <p className="break-words text-sm text-slate-800">{point.text}</p>
          <EvidenceLinks ids={point.evidenceIds} onOpen={onOpenEvidence} />
        </li>)}
      </ul>
    </section>
  );
}
