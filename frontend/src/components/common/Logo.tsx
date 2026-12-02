import { Fingerprint } from 'lucide-react';

export function Logo({ compact = false, showTagline = true }: { compact?: boolean; showTagline?: boolean }) {
  return (
    <div className="flex items-center gap-1.5 sm:gap-2.5">
      <div className="flex h-8 w-8 items-center justify-center rounded-md bg-brand-700 text-white">
        <Fingerprint className="h-4 w-4" aria-hidden />
      </div>
      {!compact && (
        <div className="leading-tight">
          <div className="text-sm font-semibold text-slate-900">Forensight</div>
          {showTagline && <div className="text-[11px] text-slate-500">Evidence intelligence</div>}
        </div>
      )}
    </div>
  );
}
